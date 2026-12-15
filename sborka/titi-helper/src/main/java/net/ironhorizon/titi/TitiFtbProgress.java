package net.ironhorizon.titi;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;

/** Optional pinned FTB adapters. Lookup existing in-memory data only, never getOrCreate, load, or edit. */
final class TitiFtbProgress {
    private static final String QUEST = "dev.ftb.mods.ftbquests.quest.";
    private static final String TEAMS = "dev.ftb.mods.ftbteams.api.";

    private final Method fileInstance, teamsApi, teamManager, teamManagerServer, getPlayerTeam, getTeamId, getExistingData;
    private final Field fileServer;
    private final Method getQuest, getTasks, getItemStack, getMaxProgress, isCompleted, dependencies, getId;
    private final Class<?> itemTaskType;

    private TitiFtbProgress() throws ReflectiveOperationException {
        var file = load(QUEST + "ServerQuestFile");
        var quest = load(QUEST + "Quest");
        var questObject = load(QUEST + "QuestObject");
        var teamData = load(QUEST + "TeamData");
        itemTaskType = load(QUEST + "task.ItemTask");
        fileInstance = file.getMethod("getInstance");
        fileServer = file.getField("server");
        teamsApi = load(TEAMS + "FTBTeamsAPI").getMethod("api");
        teamManager = load(TEAMS + "FTBTeamsAPI$API").getMethod("getManager");
        var manager = load(TEAMS + "TeamManager");
        teamManagerServer = manager.getMethod("getServer");
        getPlayerTeam = manager.getMethod("getTeamForPlayerID", UUID.class);
        getTeamId = load(TEAMS + "Team").getMethod("getId");
        // BaseQuestFile.getTeamData(Player) can create absent progression, so do not call it.
        getExistingData = file.getMethod("getNullableTeamData", UUID.class);
        getQuest = file.getMethod("getQuest", long.class);
        getTasks = quest.getMethod("getTasks");
        getItemStack = itemTaskType.getMethod("getItemStack");
        getMaxProgress = itemTaskType.getMethod("getMaxProgress");
        isCompleted = teamData.getMethod("isCompleted", questObject);
        dependencies = quest.getMethod("streamDependencies");
        getId = questObject.getMethod("getId");
    }

    static Optional<TitiFtbProgress> create() {
        try {
            if (!pinned("ftbquests", "2101.1.41") || !pinned("ftbteams", "2101.1.12")) return Optional.empty();
            return Optional.of(new TitiFtbProgress());
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    TitiStageIndex.Progress read(ServerPlayer sender, TitiStageIndex index) {
        try {
            var server = sender.serverLevel().getServer();
            if (!server.isSameThread() || !TitiSummoner.eligible(sender, server)) {
                return TitiStageIndex.Progress.UNAVAILABLE;
            }
            var file = ((Optional<?>) fileInstance.invoke(null)).orElse(null);
            if (file == null || fileServer.get(file) != server) return TitiStageIndex.Progress.UNAVAILABLE;
            var api = teamsApi.invoke(null);
            var manager = teamManager.invoke(api);
            if (manager == null || teamManagerServer.invoke(manager) != server) {
                return TitiStageIndex.Progress.UNAVAILABLE;
            }
            var team = ((Optional<?>) getPlayerTeam.invoke(manager, sender.getUUID())).orElse(null);
            if (team == null) return TitiStageIndex.Progress.UNAVAILABLE;
            var data = getExistingData.invoke(file, getTeamId.invoke(team));
            if (data == null) return TitiStageIndex.Progress.UNAVAILABLE;

            var completed = new HashMap<Long, Boolean>();
            var matched = new HashSet<Long>();
            var omitted = new HashSet<Long>();
            var current = new HashMap<Long, Object>();
            var known = new HashSet<Long>();
            for (var stage : index.stages()) {
                known.add(stage.questId());
                var quest = getQuest.invoke(file, stage.questId());
                if (quest == null || !expectedItem(quest, stage.item())
                        || !expectedConnections(quest, stage.questRequires())) continue;
                current.put(stage.questId(), quest);
                matched.add(stage.questId());
                omitted.addAll(stage.questRequires());
            }
            // Never replace a mismatched/missing curated node with a bare completion flag.
            omitted.removeAll(known);
            for (var dependency : omitted) {
                var quest = getQuest.invoke(file, dependency);
                if (quest != null) current.put(dependency, quest);
            }
            for (var entry : current.entrySet()) {
                var done = isCompleted.invoke(data, entry.getValue());
                if (done instanceof Boolean value) completed.put(entry.getKey(), value);
            }
            return new TitiStageIndex.Progress(completed, matched);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return TitiStageIndex.Progress.UNAVAILABLE;
        }
    }

    private boolean expectedConnections(Object quest, Set<Long> expected) throws ReflectiveOperationException {
        var actual = new HashSet<Long>();
        try (var stream = (Stream<?>) dependencies.invoke(quest)) {
            var iterator = stream.iterator();
            while (iterator.hasNext()) {
                var id = (Long) getId.invoke(iterator.next());
                if (!expected.contains(id) || !actual.add(id)) return false;
            }
        }
        return actual.equals(expected);
    }

    private boolean expectedItem(Object quest, String expected) throws ReflectiveOperationException {
        var tasks = (Collection<?>) getTasks.invoke(quest);
        if (tasks.size() != 1) return false;
        var task = tasks.iterator().next();
        return itemTaskType.isInstance(task) && Long.valueOf(1).equals(getMaxProgress.invoke(task))
                && getItemStack.invoke(task) instanceof ItemStack stack && matchesItem(stack, expected);
    }

    static boolean matchesItem(ItemStack stack, String expected) {
        var key = stack.isEmpty() ? null : BuiltInRegistries.ITEM.getKey(stack.getItem());
        return key != null && expected.equals(key.toString()); // No tags, NBT, components, or stack serialization.
    }

    private static boolean pinned(String id, String expected) {
        return ModList.get().getModContainerById(id)
                .map(mod -> expected.equals(mod.getModInfo().getVersion().toString())).orElse(false);
    }

    private static Class<?> load(String name) throws ClassNotFoundException {
        return Class.forName(name, false, TitiFtbProgress.class.getClassLoader());
    }
}
