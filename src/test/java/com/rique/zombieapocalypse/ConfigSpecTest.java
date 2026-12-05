package com.rique.zombieapocalypse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.neoforged.neoforge.common.ModConfigSpec;

class ConfigSpecTest {

    @Test
    void resetSectionsMatchTheNamesFeatureCommandsPointTo() {
        assertTrue(Config.sections().containsAll(java.util.List.of(
                "dayspawning", "horde", "bloodmoon", "scaling", "attributes", "compatibility",
                "blockbreaking", "blockplacing", "towering")));
        assertFalse(Config.sections().contains("all"));
    }

    @Test
    void defaultValuesCoverEverySettingWithItsDefault() {
        var defaults = Config.defaultValues();
        assertEquals(0.5, defaults.get(java.util.List.of("dayspawning", "daySpawnChance")));
        assertEquals(false, defaults.get(java.util.List.of("blockbreaking", "enableZombieBlockBreaking")));
        assertTrue(defaults.containsKey(java.util.List.of("attributes", "variants", "husk", "healthMultiplier")));
        assertTrue(defaults.size() > 150);
    }

    @Test
    void toweringDefaultsAreBalancedAndReviewedRangesAreAccepted() {
        assertEquals(0, defaultValue(Config.COMMON.zombieToweringMaxStackSize));
        assertEquals(3, defaultValue(Config.COMMON.zombieToweringMaxTowersPerPlayer));
        assertEquals(true, defaultValue(Config.COMMON.zombieToweringDynamicHeightEnabled));
        assertEquals(1, defaultValue(Config.COMMON.zombieToweringTargetHeightOffset));
        assertEquals(true, defaultValue(Config.COMMON.zombieToweringSmartDismountEnabled));
        assertEquals(false, defaultValue(Config.COMMON.zombieToweringJumpingEnabled));
        assertEquals(10, defaultValue(Config.COMMON.zombieToweringJumpCooldownTicks));

        assertAccepts(Config.COMMON.zombieToweringMaxStackSize, 0);
        assertAccepts(Config.COMMON.zombieToweringMaxStackSize, ConfigLimits.MAX_TOWER_STACK_SIZE);
        assertRejects(Config.COMMON.zombieToweringMaxStackSize, ConfigLimits.MAX_TOWER_STACK_SIZE + 1);
        assertAccepts(Config.COMMON.zombieToweringMaxTowersPerPlayer, 0);
        assertAccepts(Config.COMMON.zombieToweringMaxTowersPerPlayer, ConfigLimits.MAX_TOWERS_PER_PLAYER);
        assertRejects(Config.COMMON.zombieToweringMaxTowersPerPlayer, ConfigLimits.MAX_TOWERS_PER_PLAYER + 1);
        assertAccepts(Config.COMMON.zombieToweringTargetHeightOffset, ConfigLimits.MAX_TOWER_HEIGHT_OFFSET);
        assertRejects(Config.COMMON.zombieToweringTargetHeightOffset, ConfigLimits.MAX_TOWER_HEIGHT_OFFSET + 1);
        assertAccepts(Config.COMMON.zombieToweringMaxHeightAboveTarget, 0);
        assertAccepts(Config.COMMON.zombieToweringMaxHeightAboveTarget, ConfigLimits.MAX_TOWER_HEIGHT_LIMIT);
        assertRejects(Config.COMMON.zombieToweringMaxHeightAboveTarget, ConfigLimits.MAX_TOWER_HEIGHT_LIMIT + 1);
        assertAccepts(Config.COMMON.zombieToweringInterval, 1);
    }

    @Test
    void everyDayGateUsesTheSharedLongWorldRange() {
        assertAccepts(Config.COMMON.daylightSpawnStartDay, ConfigLimits.MAX_APOCALYPSE_DAY);
        assertAccepts(Config.COMMON.zombieBlockBreakingStartDay, ConfigLimits.MAX_APOCALYPSE_DAY);
        assertAccepts(Config.COMMON.zombieBlockPlacingStartDay, ConfigLimits.MAX_APOCALYPSE_DAY);
        assertAccepts(Config.COMMON.zombieToweringStartDay, ConfigLimits.MAX_APOCALYPSE_DAY);
        assertAccepts(Config.COMMON.scalingStartDay, ConfigLimits.MAX_APOCALYPSE_DAY);
        assertAccepts(Config.COMMON.maxScalingDay, ConfigLimits.MAX_APOCALYPSE_DAY);
        assertAccepts(Config.COMMON.scalingStepDays, ConfigLimits.MAX_APOCALYPSE_DAY);
        assertAccepts(Config.COMMON.huntStartDay, ConfigLimits.MAX_APOCALYPSE_DAY);
    }

    @Test
    void animalHuntingIsOffByDefaultWithBalancedRanges() {
        assertEquals(false, defaultValue(Config.COMMON.enableAnimalHunting));
        assertEquals(false, defaultValue(Config.COMMON.huntBabies));
        assertEquals(false, defaultValue(Config.COMMON.alwaysHunting));
        assertEquals(false, defaultValue(Config.COMMON.berserkerHunting));
        assertEquals(0, defaultValue(Config.COMMON.huntStartDay));
        assertEquals(1200, defaultValue(Config.COMMON.huntCooldownTicks));
        assertEquals(10, defaultValue(Config.COMMON.huntCapPerZombiePerDay));
        assertEquals(20, defaultValue(Config.COMMON.huntCapPerLevelPerDay));
        assertEquals(1.0, defaultValue(Config.COMMON.huntFollowDistanceFactor));
        assertEquals(true, defaultValue(Config.COMMON.eatDroppedFood));
        assertEquals(40, defaultValue(Config.COMMON.eatCooldownTicks));
        assertEquals(1, defaultValue(Config.COMMON.healthPerNutrition));
        assertEquals(20, defaultValue(Config.COMMON.feedingMaxHealthBoost));
        assertEquals(20, defaultValue(Config.COMMON.feedingMaxHealthBoostHardBonus));
        assertEquals(true, defaultValue(Config.COMMON.rottenFleshGivesResistance));
        assertEquals(100, defaultValue(Config.COMMON.foodCombatLockTicks));
        assertEquals(8.0, defaultValue(Config.COMMON.foodCombatLockDistance));
        assertEquals(false, defaultValue(Config.COMMON.persistentAfterEating));
        assertEquals(false, defaultValue(Config.COMMON.fedZombiesDropExtraLoot));
        assertEquals(1.0, defaultValue(Config.COMMON.extraLootHealthRatio));
        assertEquals(true, defaultValue(Config.COMMON.fedZombiesBecomeLeaders));
        assertEquals(false, defaultValue(Config.COMMON.zombifyHorses));
        assertEquals(false, defaultValue(Config.COMMON.zombifyTamedHorses));
        assertEquals(false, defaultValue(Config.COMMON.rideZombieHorses));
        assertEquals(true, defaultValue(Config.COMMON.neverHuntZombieHorses));
        assertEquals("", defaultValue(Config.COMMON.additionalHuntTargets));
        assertEquals("", defaultValue(Config.COMMON.excludedHuntTargets));

        assertAccepts(Config.COMMON.huntCooldownTicks, 0);
        assertAccepts(Config.COMMON.huntCooldownTicks, 72000);
        assertRejects(Config.COMMON.huntCooldownTicks, -1);
        assertRejects(Config.COMMON.huntCooldownTicks, 72001);
        assertAccepts(Config.COMMON.huntCapPerZombiePerDay, 0);
        assertRejects(Config.COMMON.huntCapPerZombiePerDay, -1);
        assertAccepts(Config.COMMON.huntCapPerLevelPerDay, 0);
        assertRejects(Config.COMMON.huntCapPerLevelPerDay, -1);
        assertAccepts(Config.COMMON.huntFollowDistanceFactor, 0.0);
        assertAccepts(Config.COMMON.huntFollowDistanceFactor, 64.0);
        assertRejects(Config.COMMON.huntFollowDistanceFactor, 64.1);
        assertAccepts(Config.COMMON.eatCooldownTicks, 0);
        assertRejects(Config.COMMON.eatCooldownTicks, -1);
        assertAccepts(Config.COMMON.healthPerNutrition, 0);
        assertAccepts(Config.COMMON.healthPerNutrition, 40);
        assertRejects(Config.COMMON.healthPerNutrition, 41);
        assertAccepts(Config.COMMON.feedingMaxHealthBoost, 0);
        assertAccepts(Config.COMMON.feedingMaxHealthBoost, 1024);
        assertRejects(Config.COMMON.feedingMaxHealthBoost, 1025);
        assertAccepts(Config.COMMON.feedingMaxHealthBoostHardBonus, 0);
        assertRejects(Config.COMMON.feedingMaxHealthBoostHardBonus, 1025);
        assertAccepts(Config.COMMON.foodCombatLockTicks, 0);
        assertRejects(Config.COMMON.foodCombatLockTicks, -1);
        assertAccepts(Config.COMMON.foodCombatLockDistance, 0.0);
        assertAccepts(Config.COMMON.foodCombatLockDistance, 64.0);
        assertRejects(Config.COMMON.foodCombatLockDistance, 64.1);
        assertAccepts(Config.COMMON.extraLootHealthRatio, 0.1);
        assertRejects(Config.COMMON.extraLootHealthRatio, 0.05);
        assertRejects(Config.COMMON.extraLootHealthRatio, 64.1);
    }

    @Test
    void gearDefaultsKeepVanillaProgressionAndDropRate() {
        assertEquals(0.085, defaultValue(Config.COMMON.gearDropChance));
        assertEquals(ZombieGear.DEFAULT_TIER_1, defaultValue(Config.COMMON.tier1Gear));
        assertEquals(ZombieGear.DEFAULT_TIER_2, defaultValue(Config.COMMON.tier2Gear));
        assertEquals(ZombieGear.DEFAULT_TIER_3, defaultValue(Config.COMMON.tier3Gear));
        assertEquals(ZombieGear.DEFAULT_TIER_4, defaultValue(Config.COMMON.tier4Gear));

        assertAccepts(Config.COMMON.gearDropChance, 0.0);
        assertAccepts(Config.COMMON.gearDropChance, 1.0);
        assertRejects(Config.COMMON.gearDropChance, -0.1);
        assertRejects(Config.COMMON.gearDropChance, 1.1);
        assertAccepts(Config.COMMON.tier1Gear, "");
        assertAccepts(Config.COMMON.tier4Gear, "example:knight_helmet, example:knight_helmet");
    }

    @Test
    void siegeProgressionDefaultsKeepExistingBehavior() {
        assertEquals(false, defaultValue(Config.COMMON.zombieBlockBreakingDuringEvents));
        assertEquals(false, defaultValue(Config.COMMON.zombieBlockPlacingDuringEvents));
        assertEquals(false, defaultValue(Config.COMMON.zombieToweringDuringEvents));
        assertEquals(false, defaultValue(Config.COMMON.zombieToweringStanding));
        assertEquals(0, defaultValue(Config.COMMON.maxNightZombiesPerPlayer));
        assertEquals(0, defaultValue(Config.COMMON.maxBloodMoonZombiesPerPlayer));
        assertEquals(0, defaultValue(Config.COMMON.bloodMoonStartDay));
        assertEquals(0, defaultValue(Config.COMMON.scalingStepDays));
        assertEquals(0.0, defaultValue(Config.COMMON.endlessScalingPercentPerDay));
        assertEquals(0, defaultValue(Config.COMMON.maxExtraZombiesPerWave));

        assertAccepts(Config.COMMON.scalingStepDays, 0);
        assertRejects(Config.COMMON.scalingStepDays, -1);
        assertAccepts(Config.COMMON.endlessScalingPercentPerDay, 0.0);
        assertAccepts(Config.COMMON.endlessScalingPercentPerDay, 100.0);
        assertRejects(Config.COMMON.endlessScalingPercentPerDay, 100.5);
        assertRejects(Config.COMMON.endlessScalingPercentPerDay, -0.5);
        assertAccepts(Config.COMMON.maxExtraZombiesPerWave, 50);
        assertRejects(Config.COMMON.maxExtraZombiesPerWave, 51);
        assertRejects(Config.COMMON.maxExtraZombiesPerWave, -1);
        assertAccepts(Config.COMMON.maxNightZombiesPerPlayer, 0);
        assertAccepts(Config.COMMON.maxNightZombiesPerPlayer, 500);
        assertRejects(Config.COMMON.maxNightZombiesPerPlayer, 501);
        assertRejects(Config.COMMON.maxNightZombiesPerPlayer, -1);
        assertAccepts(Config.COMMON.maxBloodMoonZombiesPerPlayer, 0);
        assertAccepts(Config.COMMON.maxBloodMoonZombiesPerPlayer, 500);
        assertRejects(Config.COMMON.maxBloodMoonZombiesPerPlayer, 501);
        assertRejects(Config.COMMON.maxBloodMoonZombiesPerPlayer, -1);
        assertAccepts(Config.COMMON.bloodMoonStartDay, 0);
        assertRejects(Config.COMMON.bloodMoonStartDay, -1);
    }

    @Test
    void quotedSwitchesAreReadAsRealBooleansAndWrongTypesAreRefused() {
        var enabled = Config.COMMON.enableZombieBlockPlacing.getPath();
        var block = Config.COMMON.zombieBlockPlacingBlock.getPath();
        var distance = Config.COMMON.zombieBlockPlacingMaxTargetDistance.getPath();

        assertEquals(Boolean.TRUE, Config.normalize(enabled, "true"));
        assertEquals(Boolean.FALSE, Config.normalize(enabled, " FALSE "));
        assertEquals("yes", Config.normalize(enabled, "yes"));
        assertEquals("true", Config.normalize(block, "true"));
        assertEquals(64, Config.normalize(distance, 64));

        assertTrue(Config.isAllowed(enabled, true));
        assertFalse(Config.isAllowed(enabled, "true"));
        assertTrue(Config.isAllowed(distance, 64));
        assertFalse(Config.isAllowed(distance, 200));
        assertFalse(Config.isAllowed(distance, "64"));
        assertTrue(Config.isAllowed(Config.COMMON.zombieBlockBreakingMaxHardness.getPath(), 45));
        assertTrue(Config.isAllowed(block, "minecraft:cobblestone"));
    }

    private static void assertAccepts(ModConfigSpec.ConfigValue<?> setting, Object value) {
        assertTrue(valueSpec(setting).test(value), setting.getPath().toString());
    }

    private static void assertRejects(ModConfigSpec.ConfigValue<?> setting, Object value) {
        assertFalse(valueSpec(setting).test(value), setting.getPath().toString());
    }

    private static Object defaultValue(ModConfigSpec.ConfigValue<?> setting) {
        return valueSpec(setting).getDefault();
    }

    private static ModConfigSpec.ValueSpec valueSpec(ModConfigSpec.ConfigValue<?> setting) {
        ModConfigSpec.ValueSpec spec = Config.COMMON_SPEC.getSpec().get(setting.getPath());
        assertNotNull(spec, setting.getPath().toString());
        return spec;
    }
}
