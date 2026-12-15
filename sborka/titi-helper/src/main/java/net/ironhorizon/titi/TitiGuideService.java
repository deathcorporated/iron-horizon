package net.ironhorizon.titi;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.ironhorizon.titi.ai.HintAdvisor;
import net.ironhorizon.titi.ai.LiveHintAdvisor;
import net.ironhorizon.titi.network.TitiGuideNetwork;
import net.ironhorizon.titi.network.TitiGuideReplyPayload;
import net.ironhorizon.titi.network.TitiGuideReplyPayload.Mode;
import net.ironhorizon.titi.network.TitiGuideRequestPayload;
import net.ironhorizon.titi.network.TitiGuideTopic;
import net.ironhorizon.titi.network.TitiPanelPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

/** Same private helper for the companion and the quest book. All game reads stay here. */
public final class TitiGuideService {
    private static final Map<MinecraftServer, Guide> SERVERS = new IdentityHashMap<>();
    private static final String ROUTE_REFERENCE = "Справка по маршруту; готовность этапа не проверена.\n";
    private static final String IN_INVENTORY = "\nПредмет уже есть в основном инвентаре.";

    private record Answer(String title, String note, String book, String liveTopic,
                          List<String> choices, String milestoneItem) {}

    private static final class Guide {
        final Optional<TitiStageIndex> index = TitiStageIndex.bundled();
        final Optional<TitiFtbProgress> ftb = TitiFtbProgress.create();
        final Map<UUID, Slot> sessions = new HashMap<>();
        final HintAdvisor cache;
        final LiveHintAdvisor live;

        Guide(Path config) {
            TitiGuide.choices("general"); // Preload only bounded packaged text at server start.
            cache = HintAdvisor.load(config);
            live = LiveHintAdvisor.load(config);
        }
    }

    private static final class Slot {
        final TitiGuideSession session;
        CompletableFuture<HintAdvisor.Selection> pending;

        Slot(ServerPlayer owner) { session = new TitiGuideSession(owner); }

        void cancelPending() {
            var old = pending;
            pending = null;
            if (old != null) old.cancel(true);
        }

        void invalidate() {
            session.invalidate();
            cancelPending();
        }
    }

    private TitiGuideService() {}

    static void start(MinecraftServer server, Path config) {
        stop(server);
        SERVERS.put(server, new Guide(config));
    }

    static void stop(MinecraftServer server) {
        var guide = SERVERS.remove(server);
        if (guide == null) return;
        guide.sessions.values().forEach(Slot::invalidate);
        guide.sessions.clear();
        guide.live.close();
    }

    static void logout(ServerPlayer owner) {
        var guide = SERVERS.get(owner.serverLevel().getServer());
        if (guide == null) return;
        var slot = guide.sessions.get(owner.getUUID());
        if (slot != null && slot.session.ownedBy(owner)) {
            guide.sessions.remove(owner.getUUID());
            slot.invalidate();
        }
    }

    static void invalidate(ServerPlayer owner) {
        var guide = SERVERS.get(owner.serverLevel().getServer());
        if (guide == null) return;
        var slot = guide.sessions.get(owner.getUUID());
        if (slot != null && slot.session.ownedBy(owner)) slot.invalidate();
    }

    static TitiGuide.Hint initialForCat(ServerPlayer owner, int index) {
        var guide = SERVERS.get(owner.serverLevel().getServer());
        String topic = context(owner);
        var hint = TitiGuide.topic(topic, index);
        var selection = (guide == null ? HintAdvisor.disabled() : guide.cache)
                .select(topic, TitiGuide.choices(topic));
        String source = selection.preferred() ? "Из кэша" : "Из книги";
        String title = source + " · " + hint.title();
        return new TitiGuide.Hint(title.length() <= TitiPanelPayload.TITLE_LIMIT ? title : source,
                selection.preferred() ? selection.text() : hint.body());
    }

    /** Called with the actual connected server player, never a UUID or a target from the packet. */
    public static void request(ServerPlayer sender, TitiGuideRequestPayload request) {
        var level = sender.serverLevel();
        var server = level.getServer();
        if (!server.isSameThread() || server.isStopped() || !TitiSummoner.eligible(sender, server)) return;
        var guide = SERVERS.get(server);
        if (guide == null) return;
        var slot = guide.sessions.compute(sender.getUUID(), (id, current) -> {
            if (current != null && current.session.ownedBy(sender)) return current;
            if (current != null) current.invalidate();
            return new Slot(sender);
        });
        var ticket = slot.session.replace(sender, level, request.topic(), request.generation());
        if (ticket == null) return;
        slot.cancelPending();
        int now = server.getTickCount();
        if (!slot.session.takeBook(ticket, now)) return;

        Answer answer = answer(guide, sender, request.topic());
        if (!reply(sender, request, Mode.BOOK, answer.title(), forPlayer(sender, answer, answer.book()))
                || !request.live()) return;
        if (!liveOwner(guide, sender, server) || answer.liveTopic() == null
                || !slot.session.takeLive(ticket, now) || answer.choices().size() < 2) {
            reply(sender, request, Mode.UNAVAILABLE, "", "");
            return;
        }

        // UUID is a local pairing gate only. No player coordinates, inventory, FTB flags, names,
        // entity IDs or chat are sent: the bridge communicates curated topic/hint IDs only.
        var future = guide.live.select(sender.getUUID(), answer.liveTopic(), answer.choices(), answer.book());
        slot.pending = future;
        future.whenComplete((selection, failure) -> {
            if (future.isCancelled()) return;
            server.execute(() -> {
                if (server.isStopped() || SERVERS.get(server) != guide
                        || guide.sessions.get(sender.getUUID()) != slot || slot.pending != future
                        || !slot.session.current(sender, sender.serverLevel(), ticket)
                        || !TitiSummoner.eligible(sender, server)) return;
                slot.pending = null;
                if (failure == null && selection != null && selection.preferred()
                        && answer.choices().contains(selection.text()) && liveOwner(guide, sender, server)) {
                    reply(sender, request, Mode.LIVE, answer.title(), forPlayer(sender, answer, selection.text()));
                } else {
                    reply(sender, request, Mode.UNAVAILABLE, "", "");
                }
            });
        });
    }

    public static void close(ServerPlayer sender, int generation) {
        var server = sender.serverLevel().getServer();
        if (!server.isSameThread() || !TitiSummoner.eligible(sender, server)) return;
        var guide = SERVERS.get(server);
        if (guide == null) return;
        var slot = guide.sessions.get(sender.getUUID());
        if (slot != null && slot.session.close(sender, generation)) slot.cancelPending();
    }

    private static boolean liveOwner(Guide guide, ServerPlayer sender, MinecraftServer server) {
        if (!guide.live.allows(sender.getUUID())) return false;
        // Never allow proxy/offline identity assertions or a guest on an integrated LAN server.
        return server.isDedicatedServer() ? server.usesAuthentication()
                : !server.isPublished() && server.isSingleplayerOwner(sender.getGameProfile());
    }

    private static boolean reply(ServerPlayer sender, TitiGuideRequestPayload request, Mode mode,
                                 String title, String body) {
        return TitiGuideNetwork.replyTo(sender,
                new TitiGuideReplyPayload(request.generation(), request.topic(), mode, title, body));
    }

    private static Answer answer(Guide guide, ServerPlayer sender, TitiGuideTopic topic) {
        String fallback = switch (topic) {
            case NEXT -> context(sender);
            case FACTORY -> "early_progression";
            case SPACE -> "first_rocket";
        };
        // Immediate situation takes priority over an abstract quest in the automatic/context tab.
        boolean immediate = topic == TitiGuideTopic.NEXT
                && !fallback.equals("general") && !fallback.equals("early_progression");
        if (!immediate && guide.index.isPresent()) {
            var index = guide.index.orElseThrow();
            var progress = guide.ftb.map(reader -> reader.read(sender, index))
                    .orElse(TitiStageIndex.Progress.UNAVAILABLE);
            var choice = index.recommend(topic == TitiGuideTopic.NEXT ? null : topic.key(), progress);
            if (choice.isPresent()) {
                var rec = choice.orElseThrow();
                var stage = rec.stage();
                String note;
                if (!rec.verified()) note = ROUTE_REFERENCE;
                else if (rec.prerequisite()) note = "Сначала этот этап на пути к выбранной ветке.\n";
                else if (stage.questRequires().isEmpty()) note = "Начальный этап на карте FTB Quests.\n";
                else note = "Предыдущие задания этого этапа выполнены по данным FTB Quests.\n";
                return new Answer(stage.title(), note, stage.hints().getFirst(),
                        "rag_" + stage.id(), stage.hints(), stage.item());
            }
        }
        var hint = TitiGuide.topic(fallback);
        var choices = TitiGuide.choices(fallback);
        var cached = guide.cache.select(fallback, choices);
        return new Answer(hint.title(), topic == TitiGuideTopic.NEXT ? "" : ROUTE_REFERENCE,
                cached.preferred() ? cached.text() : hint.body(), immediate ? null : fallback, choices, null);
    }

    private static String forPlayer(ServerPlayer player, Answer answer, String hint) {
        String body = answer.note() + hint;
        if (answer.milestoneItem() == null || body.length() + IN_INVENTORY.length() > TitiPanelPayload.BODY_LIMIT) {
            return body;
        }
        var inventory = player.getInventory();
        for (int i = 0, end = Math.min(36, inventory.getContainerSize()); i < end; i++) {
            if (TitiFtbProgress.matchesItem(inventory.getItem(i), answer.milestoneItem())) {
                return body + IN_INVENTORY;
            }
        }
        return body;
    }

    private static String context(ServerPlayer sender) {
        var level = sender.serverLevel();
        boolean overworld = level.dimension() == Level.OVERWORLD;
        return TitiPolicy.topic(sender.getHealth() <= sender.getMaxHealth() * 0.45F,
                level.dimension() == Level.NETHER,
                overworld && sender.getBlockY() < level.getSeaLevel() - 10
                        && !level.canSeeSky(sender.blockPosition()),
                overworld && level.isNight(), sender.experienceLevel < 5);
    }
}
