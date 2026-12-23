package com.rique.zombieapocalypse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.electronwill.nightconfig.toml.TomlParser;

class ZombieBlockBreakerTest {

    @Test
    void existingWorldsKeepInstantBreakingAndNoAdditionalFilter() {
        var defaults = Config.defaultValues();
        assertEquals("", defaults.get(java.util.List.of("blockbreaking", "zombieBlockBreakingAllowedBlocks")));
        assertEquals("", defaults.get(java.util.List.of("blockbreaking", "zombieBlockBreakingProfiles")));
        assertEquals(0, defaults.get(java.util.List.of("blockbreaking", "zombieBlockBreakingDuration")));
        var duration = Config.COMMON.zombieBlockBreakingDuration.getPath();
        assertTrue(Config.isAllowed(duration, 0));
        assertTrue(Config.isAllowed(duration, 1));
        assertTrue(Config.isAllowed(duration, 72000));
        assertFalse(Config.isAllowed(duration, -1));
        assertFalse(Config.isAllowed(duration, 72001));
    }

    @Test
    void profilesMatchOnlyExactEntityIdsAndKeepUnlistedDurations() {
        var profiles = BreakingProfiles.parse(" minecraft:zombie = 1000, example:large/zombie=0, minecraft:husk=72000 ");
        assertEquals(1000, profiles.duration("minecraft:zombie", 20));
        assertEquals(0, profiles.duration("example:large/zombie", 20));
        assertEquals(72000, profiles.duration("minecraft:husk", 20));
        assertEquals(20, profiles.duration("example:zombie", 20));
        assertEquals(20, profiles.duration(null, 20));
        assertEquals(20, BreakingProfiles.parse("").duration("minecraft:zombie", 20));
    }

    @Test
    void invalidProfilesNeverReplaceValidDurationsOrGetSilentlyDeleted() {
        var profiles = BreakingProfiles.parse("a:b=7,a:b=50,a:b=-1,a:c=72001,bad,a:d=999999999999,a:e=,A:f=1");
        assertEquals(java.util.Set.of("a:b"), profiles.ids());
        assertEquals(50, profiles.duration("a:b", 99));
        assertEquals(99, profiles.duration("a:c", 99));
        assertTrue(profiles.describe().contains("invalid"));
        assertThrows(IllegalArgumentException.class, () -> profiles.edit("a:b", 1));
    }

    @Test
    void profileCommandsCanOverrideAndRemoveWhileRetainingUnknownIds() {
        var profiles = BreakingProfiles.parse("absent:large=40,minecraft:zombie=10");
        assertEquals("absent:large=40,minecraft:zombie=0", profiles.edit("minecraft:zombie", 0));
        assertEquals("absent:large=40", profiles.edit("minecraft:zombie", null));
        assertEquals("", BreakingProfiles.parse("a:b=10").edit("a:b", null));
        assertThrows(IllegalArgumentException.class, () -> profiles.edit("a:b", null));
        assertThrows(IllegalArgumentException.class, () -> profiles.edit("a:b", -1));
        assertThrows(IllegalArgumentException.class, () -> profiles.edit("a:b", 72001));
        assertThrows(IllegalArgumentException.class, () -> profiles.edit("a:b,c:d", 20));
    }

    @Test
    void correctingAnOldConfigAddsOnlySafeDefaultsAndKeepsCustomValues() {
        var file = new TomlParser().parse("""
                [blockbreaking]
                enableZombieBlockBreaking = true
                zombieBlockBreakingInterval = 173
                zombieBlockBreakingMaxHardness = 2.25
                [dayspawning]
                daySpawnChance = 0.37
                """);
        Config.COMMON_SPEC.correct(file);
        assertEquals(Boolean.TRUE, file.get("blockbreaking.enableZombieBlockBreaking"));
        assertEquals(173, file.<Integer>get("blockbreaking.zombieBlockBreakingInterval").intValue());
        assertEquals(2.25, file.<Double>get("blockbreaking.zombieBlockBreakingMaxHardness").doubleValue());
        assertEquals(0.37, file.<Double>get("dayspawning.daySpawnChance").doubleValue());
        assertEquals("", file.get("blockbreaking.zombieBlockBreakingAllowedBlocks"));
        assertEquals("", file.get("blockbreaking.zombieBlockBreakingProfiles"));
        assertEquals(0, file.<Integer>get("blockbreaking.zombieBlockBreakingDuration").intValue());

        file.set("blockbreaking.zombieBlockBreakingAllowedBlocks", "minecraft:glass,pack:planks");
        file.set("blockbreaking.zombieBlockBreakingDuration", 61);
        Config.COMMON_SPEC.correct(file);
        assertEquals("minecraft:glass,pack:planks", file.get("blockbreaking.zombieBlockBreakingAllowedBlocks"));
        assertEquals(61, file.<Integer>get("blockbreaking.zombieBlockBreakingDuration").intValue());
    }

    @Test
    void onlyEmptyFiltersAllowAllAndMatchingUsesTheFullRegistryName() {
        assertTrue(BreakingBlocks.parse("").allows("minecraft:dirt"));
        for (String invalid : new String[] {", ,", "bad id", "missing:glass", "glass", "#minecraft:planks"}) {
            assertFalse(BreakingBlocks.parse(invalid).allows("minecraft:glass"));
        }
        var filter = BreakingBlocks.parse(" minecraft:glass, minecraft:oak_planks , minecraft:glass,pack:glass ");
        assertEquals(3, filter.ids().size());
        assertTrue(filter.allows("minecraft:glass"));
        assertTrue(filter.allows("minecraft:oak_planks"));
        assertTrue(filter.allows("pack:glass"));
        assertFalse(filter.allows("other:glass"));
        assertFalse(filter.allows("minecraft:glass_pane"));
        assertFalse(filter.allows("minecraft:dirt"));
    }

    @Test
    void editsPreserveOtherEntriesAndRemovingTheLastRestoresDefaults() {
        var filter = BreakingBlocks.parse("pack:missing");
        String added = filter.edit("minecraft:glass", true);
        assertEquals("pack:missing,minecraft:glass", added);
        assertEquals("pack:missing", BreakingBlocks.parse(added).edit("minecraft:glass", false));
        assertEquals("", filter.edit("pack:missing", false));
        assertThrows(IllegalArgumentException.class, () -> filter.edit("pack:missing", true));
        assertThrows(IllegalArgumentException.class, () -> filter.edit("minecraft:dirt", false));
    }

    @Test
    void durationCountsWholeTicksFromTheSuccessfulAttempt() {
        long start = 3_000_000_000L;
        assertTrue(ZombieBlockBreaker.durationReached(start, start, 0));
        for (int ticks : new int[] {1, 19, 20, 61, 72000}) {
            assertFalse(ZombieBlockBreaker.durationReached(start, start + ticks - 1, ticks));
            assertTrue(ZombieBlockBreaker.durationReached(start, start + ticks, ticks));
        }
    }

    @Test
    void progressCannotTransferAcrossGapsTargetsConfigChangesOrReplacements() {
        assertTrue(ZombieBlockBreaker.canContinue(40, 41, 7, 7, true, true));
        assertTrue(ZombieBlockBreaker.canContinue(40, 41, -1, -1, true, true));
        assertFalse(ZombieBlockBreaker.canContinue(40, 42, 7, 7, true, true));
        assertFalse(ZombieBlockBreaker.canContinue(40, 41, 7, 8, true, true));
        assertFalse(ZombieBlockBreaker.canContinue(40, 41, 7, -1, true, true));
        assertFalse(ZombieBlockBreaker.canContinue(40, 41, 7, 7, false, true));
        assertFalse(ZombieBlockBreaker.canContinue(40, 41, 7, 7, true, false));
    }

    @Test
    void blockBreakingStartsOnlyWhenEnabledAndDayReached() {
        assertFalse(ZombieBlockBreaker.isBlockBreakingActive(false, 20, 10));
        assertFalse(ZombieBlockBreaker.isBlockBreakingActive(true, 9, 10));
        assertTrue(ZombieBlockBreaker.isBlockBreakingActive(true, 10, 10));
        assertTrue(ZombieBlockBreaker.isBlockBreakingActive(true, 0, -5));
    }

    @Test
    void scheduledTickSpreadsChecksByEntityId() {
        assertTrue(ZombieBlockBreaker.isScheduledTick(100, 0, 100));
        assertFalse(ZombieBlockBreaker.isScheduledTick(100, 1, 100));
        assertTrue(ZombieBlockBreaker.isScheduledTick(99, 1, 100));
        assertTrue(ZombieBlockBreaker.isScheduledTick(42, 0, 0));
    }

    @Test
    void obstacleRequirementAllowsBlockedOrCoveredTargetsOnly() {
        assertTrue(ZombieBlockBreaker.isObstacleCheckSatisfied(false, false, false, false));
        assertTrue(ZombieBlockBreaker.isObstacleCheckSatisfied(true, true, false, false));
        assertTrue(ZombieBlockBreaker.isObstacleCheckSatisfied(true, false, true, false));
        assertFalse(ZombieBlockBreaker.isObstacleCheckSatisfied(true, false, true, true));
        assertFalse(ZombieBlockBreaker.isObstacleCheckSatisfied(true, false, false, false));
    }

    @Test
    void hardnessLimitRejectsUnbreakableAndTooHardBlocks() {
        assertFalse(ZombieBlockBreaker.isHardnessAllowed(-1.0F, 50.0));
        assertTrue(ZombieBlockBreaker.isHardnessAllowed(0.0F, 0.0));
        assertTrue(ZombieBlockBreaker.isHardnessAllowed(2.0F, 2.0));
        assertFalse(ZombieBlockBreaker.isHardnessAllowed(2.1F, 2.0));
        assertFalse(ZombieBlockBreaker.isHardnessAllowed(0.1F, -1.0));
    }

    @Test
    void configProtectionCanBlockContainersToolBlocksAndLights() {
        assertTrue(ZombieBlockBreaker.isProtectedByConfig(true, false, false, false, 0, false));
        assertFalse(ZombieBlockBreaker.isProtectedByConfig(true, true, false, false, 0, false));

        assertTrue(ZombieBlockBreaker.isProtectedByConfig(false, false, true, false, 0, false));
        assertFalse(ZombieBlockBreaker.isProtectedByConfig(false, false, true, true, 0, false));

        assertTrue(ZombieBlockBreaker.isProtectedByConfig(false, false, false, false, 15, false));
        assertFalse(ZombieBlockBreaker.isProtectedByConfig(false, false, false, false, 15, true));
    }

    @Test
    void directionalSearchOnlyPassesThroughAirAndNonCollidingFluids() {
        assertTrue(ZombieBlockBreaker.isSearchPassThrough(true, false, false));
        assertTrue(ZombieBlockBreaker.isSearchPassThrough(false, true, true));
        assertFalse(ZombieBlockBreaker.isSearchPassThrough(false, false, true));
        assertFalse(ZombieBlockBreaker.isSearchPassThrough(false, true, false));
    }

    @Test
    void doorProtectionHonorsTheZombiesDoorBreakingAbility() {
        assertTrue(ZombieBlockBreaker.isDoorProtected(true, true, false));
        assertFalse(ZombieBlockBreaker.isDoorProtected(true, true, true));
        assertFalse(ZombieBlockBreaker.isDoorProtected(true, false, false));
        assertFalse(ZombieBlockBreaker.isDoorProtected(false, true, false));
    }
}
