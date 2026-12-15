package net.ironhorizon.titi.client;

import java.util.ArrayList;
import java.util.List;
import net.ironhorizon.titi.admin.TitiAdminPolicy.Change;
import net.ironhorizon.titi.admin.TitiAdminPolicy.EmptyTeam;
import net.ironhorizon.titi.admin.TitiAdminPolicy.PlayerLabel;
import net.ironhorizon.titi.admin.TitiAdminPolicy.Preview;
import net.ironhorizon.titi.network.TitiAdminReplyPayload;
import net.ironhorizon.titi.network.TitiAdminRequestPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.lwjgl.glfw.GLFW;

/** Separate operator workflow. This screen has no chat, command, or model input. */
final class TitiAdminScreen extends Screen {
    private static final String LANG = "screen.ironhorizon_titi.admin.";
    private static final int LIGHT = 0xFFEAF1FF;
    private static final int MUTED = 0xFFBBC7D9;
    private static final int AMBER = 0xFFFCE1AC;
    private static final int MINT = 0xFF8CF5D5;
    private static final int LINE = 11;
    private static int requestCounter;

    private enum Form { TEAM, LABEL }

    private final TitiPanelScreen parent;
    private final ClientPacketListener openedWith;
    private final TitiAdminViewState view = new TitiAdminViewState();
    private Form form;
    private boolean started;
    private Button team, label, roster, select, preview, confirm, reject, close;
    private EditBox player, slug;
    private int left, top, panelWidth, panelHeight, pad, detailY, detailEnd;
    private Preview lastPreview;
    private Change lastApplied;
    private List<Component> details = List.of();
    private List<FormattedCharSequence> detailLines = List.of();
    private int firstLine;
    private boolean reachedEnd;

    private TitiAdminScreen(TitiPanelScreen parent, ClientPacketListener listener) {
        super(text("title"));
        this.parent = parent;
        this.openedWith = listener;
    }

    static boolean canOpen(TitiPanelScreen parent) {
        Minecraft client = Minecraft.getInstance();
        return client.screen == parent && provisional(client) && channels(client.getConnection())
                && requestCounter < Integer.MAX_VALUE;
    }

    static void open(TitiPanelScreen parent) {
        Minecraft client = Minecraft.getInstance();
        if (canOpen(parent)) {
            client.setScreen(new TitiAdminScreen(parent, client.getConnection()));
        }
    }

    static void receive(TitiAdminReplyPayload reply, IPayloadContext context) {
        Minecraft client = Minecraft.getInstance();
        if (client.screen instanceof TitiAdminScreen screen
                && screen.openedWith == context.listener() && screen.available(client)
                && screen.view.accept(reply, System.nanoTime())) {
            screen.updateWidgets();
        }
    }

    private boolean available(Minecraft client) {
        return client.screen == this && client.getConnection() == openedWith
                && provisional(client) && channels(openedWith);
    }

    private static boolean provisional(Minecraft client) {
        return client.level != null && client.player != null && client.player.isAlive()
                && !client.player.isSpectator() && client.player.hasPermissions(2);
    }

    private static boolean channels(ClientPacketListener listener) {
        return listener != null && listener.isAcceptingMessages()
                && listener.hasChannel(TitiAdminRequestPayload.TYPE) && listener.hasChannel(TitiAdminReplyPayload.TYPE);
    }

    private static int requestId() {
        return requestCounter >= Integer.MAX_VALUE ? 0 : ++requestCounter;
    }

    private static Component text(String key, Object... args) {
        return Component.translatable(LANG + key, args);
    }

    @Override
    protected void init() {
        String keptPlayer = player == null ? "" : player.getValue();
        String keptSlug = slug == null ? "" : slug.getValue();
        panelWidth = Math.max(1, Math.min(410, width - 12));
        panelHeight = Math.max(1, Math.min(214, height - 12));
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        pad = panelWidth < 220 ? 7 : 13;
        int x = left + pad;
        int inner = Math.max(1, panelWidth - 2 * pad);
        int half = Math.max(1, (inner - 5) / 2);
        int y = top + (panelHeight < 130 ? 34 : 50);
        int formY = y + 23;
        int footer = top + panelHeight - 23;
        int actionWidth = Math.max(1, Math.min(91, inner / 2));
        int rosterWidth = 19;
        int textWidth = Math.max(1, inner - actionWidth - rosterWidth - 8);
        detailY = top + 39;
        detailEnd = footer - 5;

        team = button("team", x, y, half, () -> choose(Form.TEAM));
        label = button("label", x + half + 5, y, half, () -> choose(Form.LABEL));

        player = addRenderableWidget(new EditBox(font, x, formY, textWidth, 18, text("player_name")));
        player.setMaxLength(16);
        player.setFilter(v -> v.isEmpty() || TitiAdminViewState.validName(v));
        player.setHint(text("player_name"));
        player.setValue(keptPlayer);
        roster = button("roster", x + textWidth + 4, formY, rosterWidth, this::cycleRoster);
        roster.setTooltip(Tooltip.create(text("roster_tip")));
        select = button("select", x + inner - actionWidth, formY, actionWidth, this::selectPlayer);

        slug = addRenderableWidget(new EditBox(font, x, formY, Math.max(1, inner - actionWidth - 4),
                18, text("slug")));
        slug.setMaxLength(16);
        slug.setFilter(v -> v.isEmpty() || TitiAdminViewState.validSlug(v));
        slug.setHint(text("slug"));
        slug.setValue(keptSlug);
        preview = button("preview", x + inner - actionWidth, formY, actionWidth, this::preview);
        confirm = button("confirm", x, footer, half, this::confirm);
        reject = button("reject", x + half + 5, footer, half, this::onClose);
        close = button("back", x + half + 5, footer, half, this::onClose);
        player.setResponder(value -> updateWidgets());
        slug.setResponder(value -> updateWidgets());

        lastPreview = null; // Reflow exact preview lines at the current GUI scale.
        lastApplied = null;
        details = List.of();
        detailLines = List.of();
        firstLine = 0;
        reachedEnd = false;
        if (!started) {
            started = true;
            if (available(Minecraft.getInstance())) {
                send(view.open(requestId(), System.nanoTime()));
            } else {
                view.connectionUnavailable();
            }
        }
        updateWidgets();
    }

    private Button button(String key, int x, int y, int buttonWidth, Runnable action) {
        return addRenderableWidget(Button.builder(text(key), ignored -> action.run())
                .bounds(x, y, buttonWidth, 18).build());
    }

    private boolean editable() {
        return available(Minecraft.getInstance()) && view.canEdit() && requestCounter < Integer.MAX_VALUE;
    }

    private void choose(Form next) {
        if (editable()) {
            view.resetSelection();
            form = next;
            slug.setValue("");
            updateWidgets();
        }
    }

    private List<String> rosterNames() {
        return openedWith.getListedOnlinePlayers().stream()
                .map(item -> item.getProfile().getName()).filter(TitiAdminViewState::validName)
                .distinct().sorted().toList();
    }

    private void cycleRoster() {
        if (editable() && form == Form.LABEL && view.selection() == null) {
            var names = rosterNames(); // Already in the vanilla Tab list; nothing is requested or sent.
            if (!names.isEmpty()) {
                int next = (names.indexOf(player.getValue()) + 1) % names.size();
                player.setValue(names.get(next));
            }
        }
    }

    private void selectPlayer() {
        if (editable() && form == Form.LABEL && view.selection() == null
                && TitiAdminViewState.validName(player.getValue())) {
            send(view.selectPlayer(requestId(), player.getValue(), System.nanoTime()));
        }
    }

    private void preview() {
        if (editable() && form != null && TitiAdminViewState.validSlug(slug.getValue())
                && (form == Form.TEAM || view.selection() != null)) {
            send(view.preview(requestId(), form == Form.LABEL, slug.getValue(), System.nanoTime()));
        }
    }

    private void confirm() {
        if (available(Minecraft.getInstance()) && reachedEnd && view.preview() != null) {
            // The only confirm call. No response, timeout, or text input can activate this.
            send(view.confirm(requestId(), System.nanoTime()));
        }
    }

    private void send(TitiAdminRequestPayload payload) {
        if (payload != null) {
            if (available(Minecraft.getInstance())) {
                try {
                    openedWith.send(payload);
                } catch (IllegalStateException | UnsupportedOperationException lostChannel) {
                    view.connectionUnavailable();
                }
            } else {
                view.connectionUnavailable();
            }
        }
        updateWidgets();
    }

    private void updateWidgets() {
        var current = view.preview();
        var applied = view.applied();
        if (lastPreview != current || lastApplied != applied) {
            lastPreview = current;
            lastApplied = applied;
            details = exactLines(current != null ? current.change() : applied);
            var wrapped = new ArrayList<FormattedCharSequence>();
            for (var line : details) {
                wrapped.addAll(font.split(line, Math.max(1, panelWidth - 2 * pad - 14)));
            }
            detailLines = List.copyOf(wrapped);
            firstLine = 0;
            reachedEnd = maxScroll() == 0;
        }
        boolean edit = editable();
        boolean pick = edit && form == Form.LABEL && view.selection() == null;
        boolean name = edit && (form == Form.TEAM || view.selection() != null);
        team.visible = label.visible = edit;
        team.active = edit && form != Form.TEAM;
        label.active = edit && (form != Form.LABEL || view.selection() != null);
        editVisible(player, pick);
        editVisible(slug, name);
        roster.visible = select.visible = pick;
        roster.active = pick && !openedWith.getListedOnlinePlayers().isEmpty();
        select.active = pick && TitiAdminViewState.validName(player.getValue());
        preview.visible = name;
        preview.active = name && TitiAdminViewState.validSlug(slug.getValue());
        confirm.visible = reject.visible = current != null;
        confirm.active = current != null && reachedEnd && requestCounter < Integer.MAX_VALUE
                && view.secondsLeft(System.nanoTime()) > 0 && available(Minecraft.getInstance());
        close.visible = current == null;
    }

    private static void editVisible(EditBox field, boolean visible) {
        if (field.visible && !visible) {
            field.setFocused(false);
        }
        field.setEditable(visible);
        field.visible = visible;
    }

    private static List<Component> exactLines(Change change) {
        return switch (change) {
            case EmptyTeam team -> List.of(text("exact_team", team.namespacedId()), text("exact_empty"),
                    text("exact_scope"));
            case PlayerLabel label -> List.of(text("exact_player", label.name()),
                    Component.literal(label.targetId().toString()),
                    text("exact_before", label.previousLabel() == null ? text("none") : label.previousLabel()),
                    text("exact_after", label.newLabel()), text("exact_scope"));
            case null -> List.of();
        };
    }

    private Component status() {
        if (view.preview() != null) {
            return text("review_time", view.secondsLeft(System.nanoTime()));
        }
        String key = view.notice();
        if (view.selection() != null && ("selected".equals(key) || "ready".equals(key))) {
            return text("selected", view.selection().name());
        }
        return text(key);
    }

    private Component formHelp() {
        if (form == null) {
            return text("scope");
        }
        if (form == Form.LABEL && view.selection() == null) {
            return text("player_help");
        }
        return text("slug_help");
    }

    @Override
    public void tick() {
        if (!available(Minecraft.getInstance())) {
            view.connectionUnavailable();
        }
        view.tick(System.nanoTime());
        updateWidgets();
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, width, height, 0xB0101625, 0xDC09141E);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int right = left + panelWidth;
        int bottom = top + panelHeight;
        graphics.fill(left + 3, top + 5, right + 3, bottom + 5, 0x99070A10);
        graphics.fillGradient(left, top, right, bottom, 0xFF656074, 0xFF2C5156);
        graphics.fillGradient(left + 1, top + 1, right - 1, bottom - 1, 0xFF161D31, 0xFF213943);
        graphics.fill(left + pad, top + 1, right - pad, top + 2, AMBER);
        graphics.drawString(font, fit(getTitle()), left + pad, top + 7, LIGHT, true);
        int statusColor = view.applied() != null || view.preview() != null ? MINT : AMBER;
        if (!editable() && details.isEmpty()) {
            int y = top + 23;
            for (var line : font.split(status(), Math.max(1, panelWidth - 2 * pad))) {
                if (y + LINE > detailEnd) break;
                graphics.drawString(font, line, left + pad, y, statusColor, false);
                y += LINE;
            }
        } else {
            graphics.drawString(font, fit(status()), left + pad, top + 21, statusColor, false);
        }

        if (!details.isEmpty() && detailEnd > detailY) {
            graphics.fillGradient(left + pad, detailY, right - pad, detailEnd, 0xFF25334B, 0xFF1F3345);
            graphics.fill(left + pad, detailY, left + pad + 2, detailEnd, AMBER);
            for (int i = 0; i < visibleLines() && firstLine + i < detailLines.size(); i++) {
                graphics.drawString(font, detailLines.get(firstLine + i),
                        left + pad + 6, detailY + 4 + i * LINE, LIGHT, false);
            }
            if (maxScroll() > 0) {
                int track = Math.max(1, detailEnd - detailY - 5);
                int thumb = Math.min(8, track);
                int at = detailY + 2 + (track - thumb) * firstLine / maxScroll();
                graphics.fill(right - pad - 4, detailY + 2, right - pad - 2, detailY + 2 + track, 0xFF435673);
                graphics.fill(right - pad - 4, at, right - pad - 2, at + thumb, AMBER);
            }
        } else if (editable() && panelHeight >= 147) {
            int y = top + 98;
            for (var line : font.split(formHelp(), Math.max(1, panelWidth - 2 * pad))) {
                if (y + LINE > detailEnd) break;
                graphics.drawString(font, line, left + pad, y, MUTED, false);
                y += LINE;
            }
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private String fit(Component message) {
        var value = message.getString();
        int remaining = Math.max(0, panelWidth - 2 * pad);
        if (font.width(value) <= remaining) {
            return value;
        }
        return remaining < font.width("…") ? "" : font.plainSubstrByWidth(value, remaining - font.width("…")) + "…";
    }

    private int visibleLines() {
        return Math.max(0, (detailEnd - detailY - 5) / LINE);
    }

    private int maxScroll() {
        return Math.max(0, detailLines.size() - visibleLines());
    }

    private boolean scroll(int amount) {
        if (visibleLines() == 0 || maxScroll() == 0) {
            return false;
        }
        firstLine = Math.clamp(firstLine + amount, 0, maxScroll());
        reachedEnd |= firstLine == maxScroll();
        updateWidgets();
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        return (vertical != 0 && mouseX >= left && mouseX < left + panelWidth
                && mouseY >= detailY && mouseY < detailEnd && scroll(vertical > 0 ? -2 : 2))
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
        var out = Component.empty().append(getTitle()).append(". ").append(status()).append(". ");
        for (var detail : details) {
            out.append(detail).append(". ");
        }
        return details.isEmpty() && editable() ? out.append(formHelp()) : out;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void removed() {
        var client = Minecraft.getInstance();
        var payload = view.close(requestId());
        if (payload != null && client.getConnection() == openedWith && openedWith.isAcceptingMessages()
                && openedWith.hasChannel(TitiAdminRequestPayload.TYPE)) {
            try {
                openedWith.send(payload);
            } catch (IllegalStateException | UnsupportedOperationException lostChannel) {
                // Expiry and connection binding still prevent reuse.
            }
        }
        super.removed();
    }

    @Override
    public void onClose() {
        if (minecraft != null) {
            minecraft.setScreen(minecraft.level != null && minecraft.getConnection() == openedWith ? parent : null);
        }
    }
}
