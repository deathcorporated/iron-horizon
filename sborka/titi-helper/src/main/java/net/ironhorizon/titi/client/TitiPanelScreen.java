package net.ironhorizon.titi.client;

import java.util.List;
import net.ironhorizon.titi.TitiGuide;
import net.ironhorizon.titi.TitiMod;
import net.ironhorizon.titi.network.TitiAdminNetwork;
import net.ironhorizon.titi.network.TitiGuideClosePayload;
import net.ironhorizon.titi.network.TitiGuideNetwork;
import net.ironhorizon.titi.network.TitiGuideReplyPayload;
import net.ironhorizon.titi.network.TitiGuideRequestPayload;
import net.ironhorizon.titi.network.TitiGuideTopic;
import net.ironhorizon.titi.network.TitiPanelNetwork;
import net.ironhorizon.titi.network.TitiPanelPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = TitiMod.MOD_ID, value = Dist.CLIENT)
public final class TitiPanelScreen extends Screen {
    private static final ResourceLocation PORTRAIT = ResourceLocation.fromNamespaceAndPath(
            TitiMod.MOD_ID, "textures/gui/chepukha_avatar.png");
    private static final int LIGHT = 0xFFEAF1FF;
    private static final int MINT = 0xFF8CF5D5;
    private static final int LILAC = 0xFFBCA1F5;
    private static final int MUTED = 0xFFB7C7DA;

    private static final int LIVE_WAIT_TICKS = 240;
    private static final int ASK_DELAY_AFTER_BOOK_TICKS = 4;
    private static int generationCounter;

    private final Screen returnTo;
    private final TitiPanelPayload serverHint;
    private final ClientPacketListener openedWith;
    private final int[] variants = new int[TitiGuideTopic.values().length];
    private final TitiGuideViewState display = new TitiGuideViewState();
    private TitiGuideTopic currentTopic = TitiGuideTopic.NEXT;
    private Button askAi, admin;
    private boolean started;
    private int liveWait;
    private int askDelay;
    private String hintTitle = "";
    private String hintBody = "";
    private List<FormattedCharSequence> lines = List.of();
    private int firstLine;
    private int left, top, panelWidth, panelHeight, pad, portrait, tabsY, tabWidth, bubbleY, bubbleEnd;
    private static final int TAB_HEIGHT = 18;
    private boolean compact;

    private TitiPanelScreen(Screen returnTo, TitiPanelPayload serverHint) {
        super(Component.translatable("entity.ironhorizon_titi.titi"));
        this.returnTo = returnTo;
        this.serverHint = serverHint;
        this.openedWith = Minecraft.getInstance().getConnection();
        display.select(currentTopic, instantBook());
    }

    /** Call on the client thread from a quest-screen widget; no summon or automatic AI request. */
    public static void openFromQuests(Screen parent) {
        Minecraft client = Minecraft.getInstance();
        if (parent != null && client.screen == parent && ready(client)) {
            client.setScreen(new TitiPanelScreen(parent, null));
        }
    }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        TitiPanelNetwork.bindClient(TitiPanelScreen::receive);
        TitiGuideNetwork.bindClient(TitiPanelScreen::receiveGuide);
        TitiAdminNetwork.bindClient(TitiAdminScreen::receive);
    }

    private static void receive(TitiPanelPayload data, IPayloadContext context) {
        Minecraft client = Minecraft.getInstance();
        if (ready(client) && client.getConnection() != null
                && client.getConnection() == context.listener() && client.screen == null) {
            client.setScreen(new TitiPanelScreen(null, data));
        }
    }

    private static void receiveGuide(TitiGuideReplyPayload reply, IPayloadContext context) {
        Minecraft client = Minecraft.getInstance();
        if (ready(client) && client.screen instanceof TitiPanelScreen panel
                && panel.currentListener() != null && panel.openedWith == context.listener()
                && panel.display.accept(reply)) {
            if (panel.display.source() != TitiGuideViewState.Source.PENDING) {
                panel.liveWait = 0;
            }
            panel.updateHint();
            panel.updateAskButton();
        }
    }

    private static boolean ready(Minecraft client) {
        return client.level != null && client.player != null && client.player.isAlive()
                && !client.player.isSpectator();
    }

    @Override
    protected void init() {
        panelWidth = Math.max(1, Math.min(382, width - 12));
        panelHeight = Math.max(1, Math.min(228, height - 12));
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        compact = panelWidth < 212 || panelHeight < 169;
        pad = compact ? 6 : 14;
        portrait = panelHeight < 124 ? 18 : compact ? 27 : 42;
        tabsY = top + pad + portrait + (compact ? 3 : 10);
        tabWidth = Math.max(1, (panelWidth - 2 * pad - 8) / 3);
        bubbleY = tabsY + TAB_HEIGHT + (compact ? 5 : 8);
        bubbleEnd = top + panelHeight - (compact ? 28 : 33);

        var topics = TitiGuideTopic.values();
        for (int i = 0; i < topics.length; i++) {
            TitiGuideTopic topic = topics[i];
            addRenderableWidget(Button.builder(
                    Component.translatable("screen.ironhorizon_titi.topic." + topic.key()),
                    button -> choose(topic)).bounds(tabX(i), tabsY, tabWidth, TAB_HEIGHT).build());
        }

        int footerWidth = Math.max(1, Math.min(109, (panelWidth - 2 * pad - 6) / 2));
        int footerLeft = left + (panelWidth - 2 * footerWidth - 6) / 2;
        int footerY = top + panelHeight - 24;
        askAi = addRenderableWidget(Button.builder(Component.translatable("screen.ironhorizon_titi.ask_ai"),
                button -> requestGuide(true)).bounds(footerLeft, footerY, footerWidth, TAB_HEIGHT).build());
        addRenderableWidget(Button.builder(Component.translatable("screen.ironhorizon_titi.close"),
                button -> onClose()).bounds(footerLeft + footerWidth + 6, footerY, footerWidth, TAB_HEIGHT).build());
        var adminText = Component.translatable("screen.ironhorizon_titi.admin.open");
        int adminWidth = font.width(adminText.getString()) + 12;
        admin = addRenderableWidget(Button.builder(adminText, button -> TitiAdminScreen.open(this))
                .bounds(left + panelWidth - pad - adminWidth, top + pad + 1, adminWidth, 16).build());
        updateHint();
        if (!started) {
            started = true;
            requestGuide(false);
        }
        updateAskButton();
    }

    private int tabX(int i) {
        return left + pad + i * (tabWidth + 4);
    }

    private void choose(TitiGuideTopic topic) {
        if (currentTopic == topic) {
            variants[topic.ordinal()]++;
        }
        currentTopic = topic;
        display.select(topic, instantBook());
        liveWait = 0;
        updateHint();
        requestGuide(false);
        updateAskButton();
    }

    private TitiGuide.Hint instantBook() {
        if (currentTopic == TitiGuideTopic.NEXT && serverHint != null && !serverHint.body().isEmpty()) {
            return new TitiGuide.Hint(serverHint.title(), serverHint.body());
        }
        String id = switch (currentTopic) {
            case NEXT -> "general";
            case FACTORY -> "early_progression";
            case SPACE -> "first_rocket";
        };
        return TitiGuide.topic(id, variants[currentTopic.ordinal()]);
    }

    private ClientPacketListener currentListener() {
        Minecraft client = Minecraft.getInstance();
        return openedWith != null && openedWith == client.getConnection() && openedWith.isAcceptingMessages()
                ? openedWith : null;
    }

    private boolean canRequest() {
        Minecraft client = Minecraft.getInstance();
        var listener = currentListener();
        return client.screen == this && ready(client) && listener != null
                && listener.hasChannel(TitiGuideRequestPayload.TYPE) && listener.hasChannel(TitiGuideReplyPayload.TYPE)
                && generationCounter < Integer.MAX_VALUE;
    }

    private void requestGuide(boolean askLive) {
        if (!canRequest() || (askLive && (askDelay != 0
                || display.source() == TitiGuideViewState.Source.PENDING))) {
            return;
        }
        int generation = ++generationCounter;
        display.begin(generation, askLive);
        liveWait = askLive ? LIVE_WAIT_TICKS : 0;
        if (!askLive) {
            // Leave room for the server's inexpensive book-request rate limit.
            askDelay = ASK_DELAY_AFTER_BOOK_TICKS;
        }
        updateHint();
        updateAskButton();
        try {
            // Local topic selection and an explicit live flag only; never raw text.
            openedWith.send(new TitiGuideRequestPayload(generation, currentTopic, askLive));
        } catch (IllegalStateException | UnsupportedOperationException lostChannel) {
            liveWait = 0;
            display.timeout();
            updateAskButton();
        }
    }

    private void updateAskButton() {
        if (admin != null) {
            admin.active = admin.visible = TitiAdminScreen.canOpen(this);
        }
        if (askAi != null) {
            askAi.active = canRequest() && askDelay == 0
                    && display.source() != TitiGuideViewState.Source.PENDING;
        }
    }

    private void updateHint() {
        var hint = display.displayed();
        boolean changed = !hintTitle.equals(hint.title()) || !hintBody.equals(hint.body());
        hintTitle = hint.title();
        hintBody = hint.body();
        lines = font.split(Component.literal(hintBody), Math.max(1, panelWidth - 2 * pad - 26));
        firstLine = changed ? 0 : Math.clamp(firstLine, 0, maxScroll());
    }

    private Component sourceLabel() {
        return Component.translatable("screen.ironhorizon_titi.source." + display.source().key);
    }

    @Override
    public void tick() {
        if (askDelay > 0) {
            --askDelay;
        }
        if (liveWait > 0 && --liveWait == 0) {
            display.timeout();
        }
        updateAskButton();
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, width, height, 0xAE101625, 0xD5081220);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int right = left + panelWidth;
        int bottom = top + panelHeight;
        graphics.fill(left + 3, top + 5, right + 3, bottom + 5, 0x99070A10);
        graphics.fillGradient(left, top, right, bottom, 0xFF363B56, 0xFF1E3942);
        graphics.fillGradient(left + 1, top + 1, right - 1, bottom - 1, 0xFF161D31, 0xFF1B3643);
        graphics.fill(left + pad, top + 1, right - pad, top + 2, 0x8ABCA1F5);

        int avatarLeft = left + pad;
        int avatarTop = top + pad;
        graphics.fill(avatarLeft - 1, avatarTop - 1, avatarLeft + portrait + 1, avatarTop + portrait + 1, LILAC);
        graphics.blit(PORTRAIT, avatarLeft, avatarTop, portrait, portrait, 0f, 0f, 64, 64, 64, 64);
        int headingLeft = avatarLeft + portrait + 10;
        int headingWidth = Math.max(0, right - pad - headingLeft
                - (admin.visible ? admin.getWidth() + 4 : 0));
        graphics.drawString(font, fit(getTitle().getString(), headingWidth),
                headingLeft, avatarTop + 3, LIGHT, true);
        int sourceColor = display.source() == TitiGuideViewState.Source.LIVE ? MINT : LILAC;
        graphics.drawString(font, fit(sourceLabel().getString(), headingWidth),
                headingLeft, avatarTop + (portrait >= 27 ? 16 : 12), sourceColor, false);

        if (tabWidth >= 6) {
            int activeX = tabX(currentTopic.ordinal());
            graphics.fill(activeX + 2, tabsY + TAB_HEIGHT + 1, activeX + tabWidth - 2, tabsY + TAB_HEIGHT + 2, MINT);
        }
        renderBubble(graphics, right);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void renderBubble(GuiGraphics graphics, int right) {
        if (bubbleY + 10 >= bubbleEnd) {
            return;
        }
        int bubbleLeft = left + pad;
        int bubbleRight = right - pad;
        graphics.fillGradient(bubbleLeft, bubbleY, bubbleRight, bubbleEnd, 0xFF2C3B54, 0xFF203449);
        graphics.fill(bubbleLeft, bubbleY, bubbleLeft + 2, bubbleEnd, LILAC);
        graphics.fill(bubbleLeft - 3, bubbleY + 7, bubbleLeft, bubbleY + 9, LILAC);
        graphics.drawString(font, fit(hintTitle, bubbleRight - bubbleLeft - 20),
                bubbleLeft + 9, bubbleY + (compact ? 4 : 7), LIGHT, false);

        int visible = visibleLines();
        for (int i = 0; i < visible && firstLine + i < lines.size(); i++) {
            graphics.drawString(font, lines.get(firstLine + i),
                    bubbleLeft + 9, bodyStart() + i * lineHeight(), MUTED, false);
        }
        if (visible > 0 && maxScroll() > 0) {
            int trackStart = bodyStart() - 1;
            int trackEnd = bubbleEnd - 4;
            int thumbHeight = Math.min(10, trackEnd - trackStart);
            int thumbStart = trackStart + (trackEnd - trackStart - thumbHeight) * firstLine / maxScroll();
            graphics.fill(bubbleRight - 5, trackStart, bubbleRight - 3, trackEnd, 0xFF435673);
            graphics.fill(bubbleRight - 5, thumbStart, bubbleRight - 3, thumbStart + thumbHeight, MINT);
        }
    }

    private String fit(String text, int allowed) {
        if (font.width(text) <= allowed) {
            return text;
        }
        String ellipsis = "…";
        return allowed < font.width(ellipsis) ? ""
                : font.plainSubstrByWidth(text, allowed - font.width(ellipsis)) + ellipsis;
    }

    private int bodyStart() {
        return bubbleY + (compact ? 16 : 22);
    }

    private int lineHeight() {
        return compact ? 10 : 12;
    }

    private int visibleLines() {
        return Math.max(0, (bubbleEnd - bodyStart() - 2) / lineHeight());
    }

    private int maxScroll() {
        return Math.max(0, lines.size() - visibleLines());
    }

    private boolean scroll(int amount) {
        if (maxScroll() == 0) {
            return false;
        }
        firstLine = Math.clamp(firstLine + amount, 0, maxScroll());
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        return (vertical != 0 && mouseX >= left && mouseX < left + panelWidth
                && mouseY >= bubbleY && mouseY < bubbleEnd && scroll(vertical > 0 ? -2 : 2))
                || super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return (keyCode == GLFW.GLFW_KEY_PAGE_UP && scroll(-Math.max(1, visibleLines())))
                || (keyCode == GLFW.GLFW_KEY_PAGE_DOWN && scroll(Math.max(1, visibleLines())))
                || super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public Component getNarrationMessage() {
        return Component.empty().append(getTitle()).append(". ").append(sourceLabel()).append(". ")
                .append(hintTitle).append(". ").append(hintBody);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void removed() {
        int generation = display.close();
        liveWait = 0;
        var listener = currentListener();
        if (generation > 0 && listener != null && listener.hasChannel(TitiGuideClosePayload.TYPE)) {
            try {
                listener.send(new TitiGuideClosePayload(generation));
            } catch (IllegalStateException | UnsupportedOperationException lostChannel) {
                // A disconnection already invalidates the response.
            }
        }
        super.removed();
    }

    @Override
    public void onClose() {
        if (minecraft != null) {
            minecraft.setScreen(minecraft.level != null ? returnTo : null);
        }
    }
}
