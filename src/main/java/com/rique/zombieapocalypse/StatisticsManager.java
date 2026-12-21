package com.rique.zombieapocalypse;

import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

import com.mojang.serialization.Codec;

import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Persistent per-server player statistics and post-death spawn cooldown state.
 */
public class StatisticsManager extends SavedData {

    static final Codec<StatisticsManager> CODEC = CompoundTag.CODEC.xmap(StatisticsManager::load, StatisticsManager::save);
    private static final SavedDataType<StatisticsManager> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath(ZombieApocalypseAddon.MODID, "statistics"), StatisticsManager::new, CODEC);

    private static final String KILLS_KEY = "kills";
    private static final String MILESTONE_KILLS_KEY = "milestoneKills";
    private static final String COOLDOWNS_KEY = "cooldowns";
    private static final String PENDING_ADVANCEMENT_RESETS_KEY = "pendingAdvancementResets";

    private final Map<UUID, Integer> playerKills = new HashMap<>();
    private final Map<UUID, Integer> milestoneKills = new HashMap<>();
    private final Map<UUID, Long> deathCooldowns = new HashMap<>();
    private final Set<UUID> pendingAdvancementResets = new HashSet<>();

    public static StatisticsManager load(CompoundTag tag) {
        StatisticsManager manager = new StatisticsManager();

        readEntries(tag, KILLS_KEY, (uuid, entry) ->
                manager.playerKills.put(uuid, Math.max(0, entry.getIntOr("count", 0))));
        readEntries(tag, MILESTONE_KILLS_KEY, (uuid, entry) ->
                manager.milestoneKills.put(uuid, Math.max(0, entry.getIntOr("count", 0))));
        readEntries(tag, COOLDOWNS_KEY, (uuid, entry) ->
                manager.deathCooldowns.put(uuid, entry.getLongOr("endGameTime", 0L)));
        readEntries(tag, PENDING_ADVANCEMENT_RESETS_KEY, (uuid, entry) ->
                manager.pendingAdvancementResets.add(uuid));
        return manager;
    }

    private static void readEntries(CompoundTag tag, String key, BiConsumer<UUID, CompoundTag> accept) {
        for (Tag element : tag.getListOrEmpty(key)) {
            if (element instanceof CompoundTag entry) {
                entry.getIntArray("uuid").filter(parts -> parts.length == 4)
                        .map(UUIDUtil::uuidFromIntArray).ifPresent(uuid -> accept.accept(uuid, entry));
            }
        }
    }

    private CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        ListTag killsList = new ListTag();
        for (Map.Entry<UUID, Integer> entry : playerKills.entrySet()) {
            CompoundTag killEntry = new CompoundTag();
            killEntry.store("uuid", UUIDUtil.CODEC, entry.getKey());
            killEntry.putInt("count", entry.getValue());
            killsList.add(killEntry);
        }
        tag.put(KILLS_KEY, killsList);

        ListTag milestoneList = new ListTag();
        for (Map.Entry<UUID, Integer> entry : milestoneKills.entrySet()) {
            CompoundTag milestoneEntry = new CompoundTag();
            milestoneEntry.store("uuid", UUIDUtil.CODEC, entry.getKey());
            milestoneEntry.putInt("count", entry.getValue());
            milestoneList.add(milestoneEntry);
        }
        tag.put(MILESTONE_KILLS_KEY, milestoneList);

        ListTag cooldownList = new ListTag();
        for (Map.Entry<UUID, Long> entry : deathCooldowns.entrySet()) {
            CompoundTag cooldownEntry = new CompoundTag();
            cooldownEntry.store("uuid", UUIDUtil.CODEC, entry.getKey());
            cooldownEntry.putLong("endGameTime", entry.getValue());
            cooldownList.add(cooldownEntry);
        }
        tag.put(COOLDOWNS_KEY, cooldownList);

        ListTag pendingList = new ListTag();
        for (UUID uuid : pendingAdvancementResets) {
            CompoundTag pendingEntry = new CompoundTag();
            pendingEntry.store("uuid", UUIDUtil.CODEC, uuid);
            pendingList.add(pendingEntry);
        }
        tag.put(PENDING_ADVANCEMENT_RESETS_KEY, pendingList);

        return tag;
    }

    public static StatisticsManager get(ServerLevel level) {
        return ApocalypseWorldData.getGlobal(level.getServer(), TYPE, StatisticsManager::load);
    }

    public record KillUpdate(int statisticsKills, int milestoneKills) {
    }

    public KillUpdate recordZombieClassKill(UUID playerUuid) {
        return recordZombieClassKill(playerUuid, Config.COMMON.enableStatistics.get());
    }

    KillUpdate recordZombieClassKill(UUID playerUuid, boolean trackStatistics) {
        int statsKills = playerKills.getOrDefault(playerUuid, 0);
        if (trackStatistics) {
            statsKills = playerKills.compute(
                    playerUuid,
                    (uuid, current) -> incrementKillCount(current == null ? 0 : current));
        }

        int totalMilestoneKills = milestoneKills.compute(
                playerUuid,
                (uuid, current) -> incrementKillCount(current == null ? 0 : current));
        setDirty();
        return new KillUpdate(statsKills, totalMilestoneKills);
    }

    static int incrementKillCount(int current) {
        if (current < 0) {
            return 1;
        }
        return current == Integer.MAX_VALUE ? Integer.MAX_VALUE : current + 1;
    }

    public int getKills(UUID playerUuid) {
        return playerKills.getOrDefault(playerUuid, 0);
    }

    int getMilestoneKills(UUID playerUuid) {
        return milestoneKills.getOrDefault(playerUuid, 0);
    }

    public Map<UUID, Integer> getAllKills() {
        return new HashMap<>(playerKills);
    }

    public Set<UUID> getPlayersWithTrackedProgress() {
        Set<UUID> trackedPlayers = new HashSet<>(playerKills.keySet());
        trackedPlayers.addAll(milestoneKills.keySet());
        return trackedPlayers;
    }

    public long getTotalKills() {
        return playerKills.values().stream().mapToLong(Integer::longValue).sum();
    }

    public void queueAdvancementResets(Iterable<UUID> playerUuids) {
        boolean changed = false;
        for (UUID playerUuid : playerUuids) {
            if (pendingAdvancementResets.add(playerUuid)) {
                changed = true;
            }
        }

        if (changed) {
            setDirty();
        }
    }

    public boolean consumePendingAdvancementReset(UUID playerUuid) {
        if (!pendingAdvancementResets.remove(playerUuid)) {
            return false;
        }

        setDirty();
        return true;
    }

    public void startDeathCooldown(UUID playerUuid, long gameTime) {
        if (!Config.COMMON.enableDeathCooldown.get()) {
            return;
        }

        startDeathCooldown(playerUuid, gameTime, Config.COMMON.deathCooldownSeconds.get());
    }

    void startDeathCooldown(UUID playerUuid, long gameTime, int cooldownSeconds) {
        cooldownSeconds = Math.max(0, cooldownSeconds);
        long cooldownEndTime = gameTime + (cooldownSeconds * 20L);
        deathCooldowns.put(playerUuid, cooldownEndTime);
        setDirty();
    }

    public boolean isInCooldown(UUID playerUuid, long gameTime) {
        if (!Config.COMMON.enableDeathCooldown.get()) {
            return false;
        }

        Long endTime = deathCooldowns.get(playerUuid);
        if (endTime == null) {
            return false;
        }

        if (gameTime >= endTime) {
            deathCooldowns.remove(playerUuid);
            setDirty();
            return false;
        }

        return true;
    }

    public int getRemainingCooldown(UUID playerUuid, long gameTime) {
        if (!isInCooldown(playerUuid, gameTime)) {
            return 0;
        }

        Long endTime = deathCooldowns.get(playerUuid);
        if (endTime == null) {
            return 0;
        }

        return remainingCooldownSeconds(endTime, gameTime);
    }

    static int remainingCooldownSeconds(long endGameTime, long gameTime) {
        long remainingTicks = endGameTime - gameTime;
        if (remainingTicks <= 0L) {
            return 0;
        }

        long seconds = ((remainingTicks - 1L) / 20L) + 1L;
        return (int) Math.min(Integer.MAX_VALUE, seconds);
    }

    public int pruneExpiredCooldowns(long gameTime) {
        int previousSize = deathCooldowns.size();
        deathCooldowns.entrySet().removeIf(entry -> gameTime >= entry.getValue());
        int removed = previousSize - deathCooldowns.size();
        if (removed > 0) {
            setDirty();
        }
        return removed;
    }

    public double getSpawnFactor(UUID playerUuid, long gameTime) {
        if (!isInCooldown(playerUuid, gameTime)) {
            return 1.0;
        }

        return 1.0 - SpawnMath.clampProbability(Config.COMMON.cooldownSpawnReduction.get());
    }

    public void clearAll() {
        playerKills.clear();
        milestoneKills.clear();
        deathCooldowns.clear();
        setDirty();
    }
}
