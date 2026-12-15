package net.ironhorizon.titi.client;

import java.lang.reflect.Method;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.lwjgl.glfw.GLFW;

/** Optional FTB Quests entry point. Opening it never sends a summon packet. */
@EventBusSubscriber(modid = "ironhorizon_titi", value = Dist.CLIENT)
public final class TitiQuestButton {
    private static final String WRAPPER = "dev.ftb.mods.ftblibrary.ui.ScreenWrapper";
    private static final String QUEST = "dev.ftb.mods.ftbquests.client.gui.quests.QuestScreen";
    private static final int WIDTH = 88;
    private static final int HEIGHT = 24;
    private static final int RIGHT = 24; // Keep FTB Quests' own 20 px toolbar clear.
    private static final int BOTTOM = 6;
    private static final ClassValue<Optional<Method>> GET_GUI = new ClassValue<>() {
        @Override
        protected Optional<Method> computeValue(Class<?> type) {
            if (!namedInHierarchy(type, WRAPPER)) return Optional.empty();
            try {
                return Optional.of(type.getMethod("getGui"));
            } catch (NoSuchMethodException | SecurityException ignored) {
                return Optional.empty();
            }
        }
    };

    private TitiQuestButton() {}

    @SubscribeEvent
    public static void render(ScreenEvent.Render.Post event) {
        Screen screen = event.getScreen();
        if (!isQuestScreen(screen)) return;
        Bounds box = bounds(screen);
        if (box == null) return;
        var minecraft = Minecraft.getInstance();
        var graphics = event.getGuiGraphics();
        boolean hover = box.contains(event.getMouseX(), event.getMouseY());
        int outline = hover ? 0xFFE0BFFF : 0xFF8757B7;
        paint(graphics, box, outline, hover);
        var name = Component.translatable("ironhorizon_titi.quests.button");
        graphics.drawString(minecraft.font, name, box.x + 26, box.y + 8, 0xF5E9FF);
        if (hover) {
            graphics.renderTooltip(minecraft.font,
                    Component.translatable("ironhorizon_titi.quests.tooltip"),
                    event.getMouseX(), event.getMouseY());
        }
    }

    @SubscribeEvent
    public static void press(ScreenEvent.MouseButtonPressed.Pre event) {
        Screen screen = event.getScreen();
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || Minecraft.getInstance().player == null
                || !isQuestScreen(screen)) return;
        Bounds box = bounds(screen);
        if (box != null && box.contains(event.getMouseX(), event.getMouseY())) {
            event.setCanceled(true);
            TitiPanelScreen.openFromQuests(screen);
        }
    }

    private static void paint(GuiGraphics g, Bounds b, int outline, boolean hover) {
        int x = b.x, y = b.y, w = b.width, h = b.height;
        g.fill(x + 2, y + 3, x + w + 2, y + h + 2, 0x70070510);
        g.fill(x, y + 2, x + w, y + h - 2, outline);
        g.fill(x + 2, y, x + w - 2, y + h, outline);
        g.fill(x + 1, y + 3, x + w - 1, y + h - 3, hover ? 0xEF3E2358 : 0xE6261739);
        g.fill(x + 3, y + 1, x + w - 3, y + 3, 0xD7482F65);
        g.fill(x + 3, y + h - 3, x + w - 3, y + h - 1, 0xDF1D102F);
        g.fill(x + 5, y + 5, x + 23, y + 20, 0xAA131020);
        g.fill(x + 8, y + 9, x + 20, y + 17, 0xFF8F56BC);
        g.fill(x + 8, y + 6, x + 11, y + 11, 0xFF9C69CC);
        g.fill(x + 17, y + 6, x + 20, y + 11, 0xFF9C69CC);
        g.fill(x + 9, y + 10, x + 12, y + 12, 0xFFB3F9ED);
        g.fill(x + 16, y + 10, x + 19, y + 12, 0xFFB3F9ED);
        g.fill(x + 10, y + 14, x + 18, y + 15, 0xFFF9E8FF);
        g.fill(x + 11, y + 15, x + 17, y + 16, 0xFFF9E8FF);
    }

    private static boolean isQuestScreen(Screen screen) {
        if (namedInHierarchy(screen.getClass(), QUEST)) return true;
        var getter = GET_GUI.get(screen.getClass());
        if (getter.isEmpty()) return false;
        try {
            Object wrapped = getter.orElseThrow().invoke(screen);
            return wrapped != null && namedInHierarchy(wrapped.getClass(), QUEST);
        } catch (ReflectiveOperationException | SecurityException ignored) {
            return false; // Optional third-party panel, never break screen rendering.
        }
    }

    private static boolean namedInHierarchy(Class<?> type, String name) {
        for (Class<?> entry = type; entry != null; entry = entry.getSuperclass()) {
            if (entry.getName().equals(name)) return true;
        }
        return false;
    }

    private static Bounds bounds(Screen screen) {
        if (screen.width < WIDTH + RIGHT + 12 || screen.height < HEIGHT + BOTTOM + 12) return null;
        return new Bounds(screen.width - RIGHT - WIDTH, screen.height - BOTTOM - HEIGHT, WIDTH, HEIGHT);
    }

    private record Bounds(int x, int y, int width, int height) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + width && my >= y && my < y + height;
        }
    }
}
