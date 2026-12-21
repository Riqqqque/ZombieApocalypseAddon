package com.rique.zombieapocalypse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;

class StatisticsManagerTest {

    @Test
    void readsLegacyUuidIntArraysAndLongCooldowns() {
        UUID player = UUID.fromString("11223344-5566-7788-99aa-bbccddeeff00");
        CompoundTag entry = new CompoundTag();
        entry.putIntArray("uuid", new int[] {0x11223344, 0x55667788, 0x99aabbcc, 0xddeeff00});
        entry.putInt("count", 35);
        entry.putLong("endGameTime", 5_000_000_000L);
        ListTag entries = new ListTag();
        entries.add(entry);
        CompoundTag old = new CompoundTag();
        for (String key : List.of("kills", "milestoneKills", "cooldowns", "pendingAdvancementResets")) {
            old.put(key, entries);
        }
        StatisticsManager manager = StatisticsManager.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow();
        assertEquals(35, manager.getKills(player));
        assertEquals(35, manager.getMilestoneKills(player));
        assertTrue(manager.consumePendingAdvancementReset(player));
        assertEquals(0, manager.pruneExpiredCooldowns(4_999_999_999L));
        assertEquals(1, manager.pruneExpiredCooldowns(5_000_000_000L));
    }

    @Test
    void recordZombieClassKillKeepsMilestoneProgressWhenStatsAreDisabled() {
        StatisticsManager manager = new StatisticsManager();
        UUID playerUuid = UUID.randomUUID();

        StatisticsManager.KillUpdate killUpdate = manager.recordZombieClassKill(playerUuid, false);

        assertEquals(0, killUpdate.statisticsKills());
        assertEquals(1, killUpdate.milestoneKills());
        assertEquals(0, manager.getKills(playerUuid));
        assertEquals(1, manager.getMilestoneKills(playerUuid));
    }

    @Test
    void recordZombieClassKillUpdatesBothCountersWhenStatsAreEnabled() {
        StatisticsManager manager = new StatisticsManager();
        UUID playerUuid = UUID.randomUUID();

        StatisticsManager.KillUpdate killUpdate = manager.recordZombieClassKill(playerUuid, true);

        assertEquals(1, killUpdate.statisticsKills());
        assertEquals(1, killUpdate.milestoneKills());
        assertEquals(1, manager.getKills(playerUuid));
        assertEquals(1, manager.getMilestoneKills(playerUuid));
    }

    @Test
    void queuedAdvancementResetCanBeConsumed() {
        StatisticsManager manager = new StatisticsManager();
        UUID playerUuid = UUID.randomUUID();

        manager.queueAdvancementResets(List.of(playerUuid));

        assertTrue(manager.consumePendingAdvancementReset(playerUuid));
        assertFalse(manager.consumePendingAdvancementReset(playerUuid));
    }

    @Test
    void clearAllKeepsQueuedAdvancementResetsForOfflineSync() {
        StatisticsManager manager = new StatisticsManager();
        UUID playerUuid = UUID.randomUUID();

        manager.recordZombieClassKill(playerUuid, true);
        manager.queueAdvancementResets(List.of(playerUuid));
        manager.clearAll();

        assertEquals(0, manager.getKills(playerUuid));
        assertEquals(0, manager.getMilestoneKills(playerUuid));
        assertTrue(manager.consumePendingAdvancementReset(playerUuid));
    }

    @Test
    void killCountersSaturateInsteadOfWrappingNegative() {
        assertEquals(1, StatisticsManager.incrementKillCount(-10));
        assertEquals(42, StatisticsManager.incrementKillCount(41));
        assertEquals(Integer.MAX_VALUE, StatisticsManager.incrementKillCount(Integer.MAX_VALUE));
    }

    @Test
    void cooldownDisplayRoundsUpAndExpiredEntriesArePruned() {
        StatisticsManager manager = new StatisticsManager();
        UUID playerUuid = UUID.randomUUID();

        manager.startDeathCooldown(playerUuid, 100L, 5);

        assertEquals(5, StatisticsManager.remainingCooldownSeconds(200L, 100L));
        assertEquals(1, StatisticsManager.remainingCooldownSeconds(200L, 199L));
        assertEquals(1, manager.pruneExpiredCooldowns(200L));
        assertEquals(0, manager.pruneExpiredCooldowns(200L));
    }

    @Test
    void saveLoadRoundTripPreservesTrackedState() {
        StatisticsManager original = new StatisticsManager();
        UUID playerUuid = UUID.randomUUID();
        UUID offlineUuid = UUID.randomUUID();

        original.recordZombieClassKill(playerUuid, true);
        original.recordZombieClassKill(playerUuid, false);
        original.startDeathCooldown(playerUuid, 1000L, 5);
        original.queueAdvancementResets(List.of(playerUuid, offlineUuid));

        StatisticsManager loaded = StatisticsManager.CODEC.parse(NbtOps.INSTANCE,
                StatisticsManager.CODEC.encodeStart(NbtOps.INSTANCE, original).getOrThrow()).getOrThrow();

        assertEquals(1, loaded.getKills(playerUuid));
        assertEquals(2, loaded.getMilestoneKills(playerUuid));
        assertEquals(0, loaded.pruneExpiredCooldowns(1099L));
        assertEquals(1, loaded.pruneExpiredCooldowns(1100L));
        assertTrue(loaded.consumePendingAdvancementReset(offlineUuid));
        assertTrue(loaded.consumePendingAdvancementReset(playerUuid));
    }

    @Test
    void loadSkipsMalformedListEntries() {
        UUID goodUuid = UUID.randomUUID();
        UUID clampedUuid = UUID.randomUUID();

        ListTag kills = new ListTag();
        CompoundTag good = new CompoundTag();
        good.store("uuid", UUIDUtil.CODEC, goodUuid);
        good.putInt("count", 5);
        CompoundTag missingUuid = new CompoundTag();
        missingUuid.putInt("count", 9);
        CompoundTag badUuidType = new CompoundTag();
        badUuidType.putString("uuid", "not-a-uuid");
        badUuidType.putInt("count", 7);
        CompoundTag negative = new CompoundTag();
        negative.store("uuid", UUIDUtil.CODEC, clampedUuid);
        negative.putInt("count", -3);
        kills.add(good);
        kills.add(missingUuid);
        kills.add(badUuidType);
        kills.add(negative);

        CompoundTag tag = new CompoundTag();
        tag.put("kills", kills);

        StatisticsManager loaded = StatisticsManager.load(tag);

        assertEquals(5, loaded.getKills(goodUuid));
        assertEquals(0, loaded.getKills(clampedUuid));
        assertEquals(2, loaded.getAllKills().size());
    }

    @Test
    void loadIgnoresNonListAndWrongElementTypeData() {
        CompoundTag wrongType = new CompoundTag();
        wrongType.putInt("kills", 42);
        assertEquals(0, StatisticsManager.load(wrongType).getAllKills().size());

        ListTag ints = new ListTag();
        ints.add(IntTag.valueOf(3));
        CompoundTag wrongElements = new CompoundTag();
        wrongElements.put("kills", ints);
        wrongElements.put("pendingAdvancementResets", ints);

        StatisticsManager loaded = StatisticsManager.load(wrongElements);

        assertEquals(0, loaded.getAllKills().size());
        assertFalse(loaded.consumePendingAdvancementReset(UUID.randomUUID()));
    }

    @Test
    void loadHandlesEmptyAndLegacySaves() {
        StatisticsManager loaded = StatisticsManager.load(new CompoundTag());

        assertEquals(0, loaded.getAllKills().size());
        assertEquals(0, loaded.getTotalKills());
        assertFalse(loaded.consumePendingAdvancementReset(UUID.randomUUID()));
        assertEquals(0, loaded.pruneExpiredCooldowns(0L));
    }
}
