#!/usr/bin/env python3
"""Exercise the actual optional FTB overlay with small, inert Java API fixtures."""
from pathlib import Path
import subprocess
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "src/main/java/net/ironhorizon/titi/client/TitiQuestButton.java"
SOURCES = {
    "net.minecraft.client.gui.screens.Screen": """public class Screen {
        public int width = 320, height = 180;
    }""",
    "net.minecraft.network.chat.Component": """public class Component {
        public static Component translatable(String key) { return new Component(); }
    }""",
    "net.minecraft.client.Minecraft": """public class Minecraft {
        public final Object font = new Object(); public Object player = new Object();
        private static final Minecraft GAME = new Minecraft();
        public static Minecraft getInstance() { return GAME; }
    }""",
    "net.minecraft.client.gui.GuiGraphics": """public class GuiGraphics {
        public int fills, tips;
        public void fill(int x, int y, int w, int h, int color) { ++fills; }
        public void drawString(Object font, net.minecraft.network.chat.Component c, int x, int y, int color) {}
        public void renderTooltip(Object font, net.minecraft.network.chat.Component c, int x, int y) { ++tips; }
    }""",
    "net.neoforged.api.distmarker.Dist": "public enum Dist { CLIENT }",
    "net.neoforged.bus.api.SubscribeEvent": "public @interface SubscribeEvent {}",
    "net.neoforged.fml.common.EventBusSubscriber": """public @interface EventBusSubscriber {
        String modid(); net.neoforged.api.distmarker.Dist[] value();
    }""",
    "org.lwjgl.glfw.GLFW": "public class GLFW { public static final int GLFW_MOUSE_BUTTON_LEFT = 0; }",
    "net.ironhorizon.titi.client.TitiPanelScreen": """public class TitiPanelScreen {
        public static net.minecraft.client.gui.screens.Screen opened;
        public static void openFromQuests(net.minecraft.client.gui.screens.Screen parent) { opened = parent; }
    }""",
    "dev.ftb.mods.ftblibrary.ui.ScreenWrapper": """public class ScreenWrapper extends net.minecraft.client.gui.screens.Screen {
        private final Object gui;
        public ScreenWrapper(Object gui) { this.gui = gui; }
        public Object getGui() { return gui; }
    }""",
    "dev.ftb.mods.ftbquests.client.gui.quests.QuestScreen": "public class QuestScreen {}",
    "net.neoforged.neoforge.client.event.ScreenEvent": """
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.screens.Screen;
        public class ScreenEvent {
            public static class Render {
                public record Post(Screen getScreen, GuiGraphics getGuiGraphics, int getMouseX, int getMouseY) {}
            }
            public static class MouseButtonPressed {
                public static class Pre {
                    final Screen s; final int button, x, y; public boolean canceled;
                    public Pre(Screen s, int button, int x, int y) { this.s=s; this.button=button; this.x=x; this.y=y; }
                    public Screen getScreen() { return s; }
                    public int getButton() { return button; }
                    public double getMouseX() { return x; }
                    public double getMouseY() { return y; }
                    public void setCanceled(boolean c) { canceled=c; }
                }
            }
        }
    """,
}

ENTRY = """
import dev.ftb.mods.ftblibrary.ui.ScreenWrapper;
import dev.ftb.mods.ftbquests.client.gui.quests.QuestScreen;
import net.ironhorizon.titi.client.TitiQuestButton;
import net.ironhorizon.titi.client.TitiPanelScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.neoforge.client.event.ScreenEvent;

public final class OverlayTest {
    static void require(boolean passed) { if (!passed) throw new AssertionError(); }
    public static void main(String[] args) {
        ScreenWrapper quests = new ScreenWrapper(new QuestScreen());
        ScreenWrapper unrelated = new ScreenWrapper(new Object());
        GuiGraphics real = new GuiGraphics(), other = new GuiGraphics();
        TitiQuestButton.render(new ScreenEvent.Render.Post(quests, real, 212, 151));
        TitiQuestButton.render(new ScreenEvent.Render.Post(unrelated, other, 212, 151));
        require(real.fills > 0 && real.tips == 1 && other.fills == 0);
        var outside = new ScreenEvent.MouseButtonPressed.Pre(quests, 0, 296, 150);
        var right = new ScreenEvent.MouseButtonPressed.Pre(quests, 1, 212, 151);
        TitiQuestButton.press(outside);
        TitiQuestButton.press(right);
        require(!outside.canceled && !right.canceled && TitiPanelScreen.opened == null);
        var valid = new ScreenEvent.MouseButtonPressed.Pre(quests, 0, 212, 151);
        TitiQuestButton.press(valid);
        require(valid.canceled && TitiPanelScreen.opened == quests);
        Minecraft.getInstance().player = null;
        var disconnected = new ScreenEvent.MouseButtonPressed.Pre(quests, 0, 212, 151);
        TitiQuestButton.press(disconnected);
        require(!disconnected.canceled);
        quests.width = 100;
        GuiGraphics tiny = new GuiGraphics();
        TitiQuestButton.render(new ScreenEvent.Render.Post(quests, tiny, 10, 10));
        require(tiny.fills == 0);
    }
}
"""

COMPILER = """
import java.util.ArrayList;
import java.util.Arrays;
import javax.tools.ToolProvider;
public class CompileFixture {
    public static void main(String[] args) {
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalStateException("JDK compiler module missing");
        var flags = new ArrayList<>(Arrays.asList("-encoding", "UTF-8", "-d", args[0]));
        flags.addAll(Arrays.asList(args).subList(1, args.length));
        if (compiler.run(null, null, null, flags.toArray(String[]::new)) != 0) System.exit(1);
    }
}
"""


class QuestButtonTest(unittest.TestCase):
    def test_named_wrapper_and_safe_click(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            sources = [SOURCE]
            for qualified, code in SOURCES.items():
                package, simple = qualified.rsplit(".", 1)
                path = root / package.replace(".", "/") / (simple + ".java")
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(f"package {package};\n{code}\n", encoding="utf-8")
                sources.append(path)
            run = root / "OverlayTest.java"
            run.write_text(ENTRY, encoding="utf-8")
            compiler = root / "CompileFixture.java"
            compiler.write_text(COMPILER, encoding="utf-8")
            subprocess.run(
                ["java", "-XX:ActiveProcessorCount=1", "-Xmx192m", str(compiler),
                 str(root / "out"), str(run), *map(str, sources)], check=True, timeout=30
            )
            subprocess.run(["java", "-XX:ActiveProcessorCount=1", "-Xmx64m",
                            "-cp", str(root / "out"), "OverlayTest"], check=True, timeout=10)


if __name__ == "__main__":
    unittest.main()
