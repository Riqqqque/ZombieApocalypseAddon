package com.rique.zombieapocalypse;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

/**
 * Applies day-based scaling and configurable attribute profiles to spawned
 * zombie-class mobs.
 */
public final class DifficultyManager {

    private static final String SCALING_APPLIED_TAG = ZombieApocalypseAddon.MODID + "_scaled";

    private enum AttributeKey {
        HEALTH,
        ATTACK,
        SPEED,
        ARMOR,
        FOLLOW_RANGE,
        KNOCKBACK_RESISTANCE
    }

    private enum SpawnVariant {
        ZOMBIE,
        HUSK,
        DROWNED,
        ZOMBIE_VILLAGER
    }

    private record SpawnContext(
            boolean desertBiome,
            boolean waterBiome,
            boolean mushroomBiome,
            boolean netherDimension,
            boolean endDimension) {
    }

    private static final SpawnContext NO_CONTEXT = new SpawnContext(false, false, false, false, false);

    private DifficultyManager() {
    }

    public static long getCurrentDay(ServerLevel level) {
        return level.getServer().overworld().getOverworldClockTime() / 24000L;
    }

    /** Scaling progress from 0 to 1. Gear chances and tiers use this, so they stop at full strength. */
    public static double getScalingFactor(ServerLevel level) {
        return Math.min(1.0, getStrengthFactor(level));
    }

    /**
     * Scaling strength: 0 to 1 up to maxScalingDay, then above 1 when endless scaling is on.
     * Attribute bonuses and extra wave zombies use this.
     */
    public static double getStrengthFactor(ServerLevel level) {
        if (!Config.COMMON.enableDifficultyScaling.get()) {
            return 0.0;
        }

        long scalingDay = SpawnMath.steppedScalingDay(getCurrentDay(level), Config.COMMON.scalingStepDays.get());
        int startDay = Config.COMMON.scalingStartDay.get();
        int maxDay = Config.COMMON.maxScalingDay.get();
        return SpawnMath.computeLinearScale(scalingDay, startDay, maxDay)
                + SpawnMath.endlessScale(scalingDay, Math.max(startDay, maxDay),
                        Config.COMMON.endlessScalingPercentPerDay.get());
    }

    public static void applyScaling(Mob zombie, ServerLevel level) {
        applyScaling(zombie, level, zombie.blockPosition());
    }

    public static void applyScaling(Mob zombie, ServerLevel level, BlockPos spawnPos) {
        if (!shouldApplyScaling(zombie)) {
            return;
        }

        zombie.addTag(SCALING_APPLIED_TAG);

        double strength = getStrengthFactor(level);
        double factor = Math.min(1.0, strength);
        applyConfiguredAttributes(zombie, level, spawnPos, strength);

        if (!Config.COMMON.enableDifficultyScaling.get() || factor <= 0.0) {
            return;
        }

        RandomSource random = level.getRandom();
        if (random.nextDouble() < Config.COMMON.maxArmorChance.get() * factor) {
            ZombieGear.applyArmor(zombie, random, factor);
        }

        if (random.nextDouble() < Config.COMMON.maxWeaponChance.get() * factor) {
            ZombieGear.applyWeapon(zombie, random, factor);
        }
    }

    static boolean shouldApplyScaling(Mob zombie) {
        return shouldApplyScaling(
                zombie.entityTags().contains(SCALING_APPLIED_TAG),
                Config.COMMON.enableAttributeModifiers.get(),
                Config.COMMON.enableDifficultyScaling.get());
    }

    static boolean shouldApplyScaling(
            boolean alreadyApplied,
            boolean attributeModifiersEnabled,
            boolean difficultyScalingEnabled) {
        return !alreadyApplied && (attributeModifiersEnabled || difficultyScalingEnabled);
    }

    private static void applyConfiguredAttributes(Mob zombie, ServerLevel level, BlockPos spawnPos, double difficultyFactor) {
        boolean customEnabled = Config.COMMON.enableAttributeModifiers.get();
        double legacyFactor = Config.COMMON.enableDifficultyScaling.get() ? difficultyFactor : 0.0;
        if (!customEnabled && legacyFactor <= 0.0) {
            return;
        }

        if (!customEnabled) {
            applyAttribute(
                    zombie,
                    Attributes.MAX_HEALTH,
                    AttributeKey.HEALTH,
                    SpawnVariant.ZOMBIE,
                    NO_CONTEXT,
                    false,
                    false,
                    false,
                    0.0,
                    legacyFactor,
                    0.0,
                    Config.COMMON.maxHealthBoost.get(),
                    1.0,
                    Double.MAX_VALUE);

            applyAttribute(
                    zombie,
                    Attributes.MOVEMENT_SPEED,
                    AttributeKey.SPEED,
                    SpawnVariant.ZOMBIE,
                    NO_CONTEXT,
                    false,
                    false,
                    false,
                    0.0,
                    legacyFactor,
                    Config.COMMON.maxSpeedBoost.get(),
                    0.0,
                    0.01,
                    Double.MAX_VALUE);

            zombie.setHealth(zombie.getMaxHealth());
            return;
        }

        boolean variantProfilesEnabled = Config.COMMON.enableVariantAttributeProfiles.get();
        boolean contextMultipliersEnabled = Config.COMMON.enableBiomeDimensionAttributeMultipliers.get();

        double attributeScaleFactor = Config.COMMON.enableDifficultyScaling.get() && Config.COMMON.scaleAttributesWithDifficulty.get()
                ? difficultyFactor
                : 0.0;

        SpawnVariant variant = resolveVariant(zombie);
        SpawnContext context = resolveSpawnContext(level, spawnPos);

        applyAttribute(
                zombie,
                Attributes.MAX_HEALTH,
                AttributeKey.HEALTH,
                variant,
                context,
                customEnabled,
                variantProfilesEnabled,
                contextMultipliersEnabled,
                attributeScaleFactor,
                legacyFactor,
                0.0,
                Config.COMMON.maxHealthBoost.get(),
                1.0,
                Double.MAX_VALUE);

        applyAttribute(
                zombie,
                Attributes.ATTACK_DAMAGE,
                AttributeKey.ATTACK,
                variant,
                context,
                customEnabled,
                variantProfilesEnabled,
                contextMultipliersEnabled,
                attributeScaleFactor,
                legacyFactor,
                0.0,
                0.0,
                0.0,
                Double.MAX_VALUE);

        applyAttribute(
                zombie,
                Attributes.MOVEMENT_SPEED,
                AttributeKey.SPEED,
                variant,
                context,
                customEnabled,
                variantProfilesEnabled,
                contextMultipliersEnabled,
                attributeScaleFactor,
                legacyFactor,
                Config.COMMON.maxSpeedBoost.get(),
                0.0,
                0.01,
                Double.MAX_VALUE);

        applyAttribute(
                zombie,
                Attributes.ARMOR,
                AttributeKey.ARMOR,
                variant,
                context,
                customEnabled,
                variantProfilesEnabled,
                contextMultipliersEnabled,
                attributeScaleFactor,
                legacyFactor,
                0.0,
                0.0,
                0.0,
                Double.MAX_VALUE);

        applyAttribute(
                zombie,
                Attributes.FOLLOW_RANGE,
                AttributeKey.FOLLOW_RANGE,
                variant,
                context,
                customEnabled,
                variantProfilesEnabled,
                contextMultipliersEnabled,
                attributeScaleFactor,
                legacyFactor,
                0.0,
                0.0,
                1.0,
                Double.MAX_VALUE);

        applyAttribute(
                zombie,
                Attributes.KNOCKBACK_RESISTANCE,
                AttributeKey.KNOCKBACK_RESISTANCE,
                variant,
                context,
                customEnabled,
                variantProfilesEnabled,
                contextMultipliersEnabled,
                attributeScaleFactor,
                legacyFactor,
                0.0,
                0.0,
                0.0,
                1.0);

        zombie.setHealth(zombie.getMaxHealth());
    }

    private static void applyAttribute(
            Mob zombie,
            Holder<Attribute> attribute,
            AttributeKey key,
            SpawnVariant variant,
            SpawnContext context,
            boolean customEnabled,
            boolean variantProfilesEnabled,
            boolean contextMultipliersEnabled,
            double attributeScaleFactor,
            double legacyFactor,
            double legacyScaleMultiplier,
            double legacyScaleBonus,
            double minValue,
            double maxValue) {
        AttributeInstance instance = zombie.getAttribute(attribute);
        if (instance == null) {
            return;
        }

        double value = instance.getBaseValue();
        double scaleFactor = safeFactor(attributeScaleFactor);
        double legacyScaleFactor = safeFactor(legacyFactor);

        if (customEnabled) {
            value = applyModifier(value, getBaseMultiplier(key), getBaseBonus(key));

            if (variantProfilesEnabled) {
                value = applyModifier(value, getVariantMultiplier(variant, key), getVariantBonus(variant, key));
            }

            if (contextMultipliersEnabled) {
                value *= safeMultiplier(getContextMultiplier(context, key));
            }

            value *= 1.0 + (safeValue(getScaleMultiplier(key)) * scaleFactor);
            value += safeValue(getScaleBonus(key)) * scaleFactor;
        }

        value *= 1.0 + (safeValue(legacyScaleMultiplier) * legacyScaleFactor);
        value += safeValue(legacyScaleBonus) * legacyScaleFactor;

        if (!Double.isFinite(value)) {
            return;
        }

        value = Math.max(minValue, Math.min(maxValue, value));
        value = attribute.value().sanitizeValue(value);
        instance.setBaseValue(value);
    }

    private static double applyModifier(double value, double multiplier, double bonus) {
        return (value * safeMultiplier(multiplier)) + safeValue(bonus);
    }

    private static SpawnVariant resolveVariant(Mob zombie) {
        EntityType<?> type = zombie.getType();
        if (type == EntityTypes.HUSK) {
            return SpawnVariant.HUSK;
        }
        if (type == EntityTypes.DROWNED) {
            return SpawnVariant.DROWNED;
        }
        if (type == EntityTypes.ZOMBIE_VILLAGER) {
            return SpawnVariant.ZOMBIE_VILLAGER;
        }
        return SpawnVariant.ZOMBIE;
    }

    private static SpawnContext resolveSpawnContext(ServerLevel level, BlockPos pos) {
        Holder<Biome> biome = level.getBiome(pos);

        boolean desertBiome = ConfigValidator.isDesertStyleBiome(biome);
        boolean waterBiome = ConfigValidator.isWaterStyleBiome(biome);
        boolean mushroomBiome = biome.is(Biomes.MUSHROOM_FIELDS);
        boolean netherDimension = level.dimension() == Level.NETHER;
        boolean endDimension = level.dimension() == Level.END;

        return new SpawnContext(desertBiome, waterBiome, mushroomBiome, netherDimension, endDimension);
    }

    private static double getBaseMultiplier(AttributeKey key) {
        return switch (key) {
            case HEALTH -> Config.COMMON.baseHealthMultiplier.get();
            case ATTACK -> Config.COMMON.baseAttackMultiplier.get();
            case SPEED -> Config.COMMON.baseSpeedMultiplier.get();
            case ARMOR -> Config.COMMON.baseArmorMultiplier.get();
            case FOLLOW_RANGE -> Config.COMMON.baseFollowRangeMultiplier.get();
            case KNOCKBACK_RESISTANCE -> Config.COMMON.baseKnockbackResistanceMultiplier.get();
        };
    }

    private static double getBaseBonus(AttributeKey key) {
        return switch (key) {
            case HEALTH -> Config.COMMON.baseHealthBonus.get();
            case ATTACK -> Config.COMMON.baseAttackBonus.get();
            case SPEED -> Config.COMMON.baseSpeedBonus.get();
            case ARMOR -> Config.COMMON.baseArmorBonus.get();
            case FOLLOW_RANGE -> Config.COMMON.baseFollowRangeBonus.get();
            case KNOCKBACK_RESISTANCE -> Config.COMMON.baseKnockbackResistanceBonus.get();
        };
    }

    private static double getScaleMultiplier(AttributeKey key) {
        return switch (key) {
            case HEALTH -> Config.COMMON.maxHealthScaleMultiplier.get();
            case ATTACK -> Config.COMMON.maxAttackScaleMultiplier.get();
            case SPEED -> Config.COMMON.maxSpeedScaleMultiplier.get();
            case ARMOR -> Config.COMMON.maxArmorScaleMultiplier.get();
            case FOLLOW_RANGE -> Config.COMMON.maxFollowRangeScaleMultiplier.get();
            case KNOCKBACK_RESISTANCE -> Config.COMMON.maxKnockbackResistanceScaleMultiplier.get();
        };
    }

    private static double getScaleBonus(AttributeKey key) {
        return switch (key) {
            case HEALTH -> Config.COMMON.maxHealthScaleBonus.get();
            case ATTACK -> Config.COMMON.maxAttackScaleBonus.get();
            case SPEED -> Config.COMMON.maxSpeedScaleBonus.get();
            case ARMOR -> Config.COMMON.maxArmorScaleBonus.get();
            case FOLLOW_RANGE -> Config.COMMON.maxFollowRangeScaleBonus.get();
            case KNOCKBACK_RESISTANCE -> Config.COMMON.maxKnockbackResistanceScaleBonus.get();
        };
    }

    private static double getVariantMultiplier(SpawnVariant variant, AttributeKey key) {
        return switch (variant) {
            case ZOMBIE -> switch (key) {
                case HEALTH -> Config.COMMON.zombieHealthMultiplier.get();
                case ATTACK -> Config.COMMON.zombieAttackMultiplier.get();
                case SPEED -> Config.COMMON.zombieSpeedMultiplier.get();
                case ARMOR -> Config.COMMON.zombieArmorMultiplier.get();
                case FOLLOW_RANGE -> Config.COMMON.zombieFollowRangeMultiplier.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.zombieKnockbackResistanceMultiplier.get();
            };
            case HUSK -> switch (key) {
                case HEALTH -> Config.COMMON.huskHealthMultiplier.get();
                case ATTACK -> Config.COMMON.huskAttackMultiplier.get();
                case SPEED -> Config.COMMON.huskSpeedMultiplier.get();
                case ARMOR -> Config.COMMON.huskArmorMultiplier.get();
                case FOLLOW_RANGE -> Config.COMMON.huskFollowRangeMultiplier.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.huskKnockbackResistanceMultiplier.get();
            };
            case DROWNED -> switch (key) {
                case HEALTH -> Config.COMMON.drownedHealthMultiplier.get();
                case ATTACK -> Config.COMMON.drownedAttackMultiplier.get();
                case SPEED -> Config.COMMON.drownedSpeedMultiplier.get();
                case ARMOR -> Config.COMMON.drownedArmorMultiplier.get();
                case FOLLOW_RANGE -> Config.COMMON.drownedFollowRangeMultiplier.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.drownedKnockbackResistanceMultiplier.get();
            };
            case ZOMBIE_VILLAGER -> switch (key) {
                case HEALTH -> Config.COMMON.zombieVillagerHealthMultiplier.get();
                case ATTACK -> Config.COMMON.zombieVillagerAttackMultiplier.get();
                case SPEED -> Config.COMMON.zombieVillagerSpeedMultiplier.get();
                case ARMOR -> Config.COMMON.zombieVillagerArmorMultiplier.get();
                case FOLLOW_RANGE -> Config.COMMON.zombieVillagerFollowRangeMultiplier.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.zombieVillagerKnockbackResistanceMultiplier.get();
            };
        };
    }

    private static double getVariantBonus(SpawnVariant variant, AttributeKey key) {
        return switch (variant) {
            case ZOMBIE -> switch (key) {
                case HEALTH -> Config.COMMON.zombieHealthBonus.get();
                case ATTACK -> Config.COMMON.zombieAttackBonus.get();
                case SPEED -> Config.COMMON.zombieSpeedBonus.get();
                case ARMOR -> Config.COMMON.zombieArmorBonus.get();
                case FOLLOW_RANGE -> Config.COMMON.zombieFollowRangeBonus.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.zombieKnockbackResistanceBonus.get();
            };
            case HUSK -> switch (key) {
                case HEALTH -> Config.COMMON.huskHealthBonus.get();
                case ATTACK -> Config.COMMON.huskAttackBonus.get();
                case SPEED -> Config.COMMON.huskSpeedBonus.get();
                case ARMOR -> Config.COMMON.huskArmorBonus.get();
                case FOLLOW_RANGE -> Config.COMMON.huskFollowRangeBonus.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.huskKnockbackResistanceBonus.get();
            };
            case DROWNED -> switch (key) {
                case HEALTH -> Config.COMMON.drownedHealthBonus.get();
                case ATTACK -> Config.COMMON.drownedAttackBonus.get();
                case SPEED -> Config.COMMON.drownedSpeedBonus.get();
                case ARMOR -> Config.COMMON.drownedArmorBonus.get();
                case FOLLOW_RANGE -> Config.COMMON.drownedFollowRangeBonus.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.drownedKnockbackResistanceBonus.get();
            };
            case ZOMBIE_VILLAGER -> switch (key) {
                case HEALTH -> Config.COMMON.zombieVillagerHealthBonus.get();
                case ATTACK -> Config.COMMON.zombieVillagerAttackBonus.get();
                case SPEED -> Config.COMMON.zombieVillagerSpeedBonus.get();
                case ARMOR -> Config.COMMON.zombieVillagerArmorBonus.get();
                case FOLLOW_RANGE -> Config.COMMON.zombieVillagerFollowRangeBonus.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.zombieVillagerKnockbackResistanceBonus.get();
            };
        };
    }

    private static double getContextMultiplier(SpawnContext context, AttributeKey key) {
        double multiplier = 1.0;

        if (context.desertBiome()) {
            multiplier *= switch (key) {
                case HEALTH -> Config.COMMON.desertHealthMultiplier.get();
                case ATTACK -> Config.COMMON.desertAttackMultiplier.get();
                case SPEED -> Config.COMMON.desertSpeedMultiplier.get();
                case ARMOR -> Config.COMMON.desertArmorMultiplier.get();
                case FOLLOW_RANGE -> Config.COMMON.desertFollowRangeMultiplier.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.desertKnockbackResistanceMultiplier.get();
            };
        }

        if (context.waterBiome()) {
            multiplier *= switch (key) {
                case HEALTH -> Config.COMMON.waterHealthMultiplier.get();
                case ATTACK -> Config.COMMON.waterAttackMultiplier.get();
                case SPEED -> Config.COMMON.waterSpeedMultiplier.get();
                case ARMOR -> Config.COMMON.waterArmorMultiplier.get();
                case FOLLOW_RANGE -> Config.COMMON.waterFollowRangeMultiplier.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.waterKnockbackResistanceMultiplier.get();
            };
        }

        if (context.mushroomBiome()) {
            multiplier *= switch (key) {
                case HEALTH -> Config.COMMON.mushroomHealthMultiplier.get();
                case ATTACK -> Config.COMMON.mushroomAttackMultiplier.get();
                case SPEED -> Config.COMMON.mushroomSpeedMultiplier.get();
                case ARMOR -> Config.COMMON.mushroomArmorMultiplier.get();
                case FOLLOW_RANGE -> Config.COMMON.mushroomFollowRangeMultiplier.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.mushroomKnockbackResistanceMultiplier.get();
            };
        }

        if (context.netherDimension()) {
            multiplier *= switch (key) {
                case HEALTH -> Config.COMMON.netherHealthMultiplier.get();
                case ATTACK -> Config.COMMON.netherAttackMultiplier.get();
                case SPEED -> Config.COMMON.netherSpeedMultiplier.get();
                case ARMOR -> Config.COMMON.netherArmorMultiplier.get();
                case FOLLOW_RANGE -> Config.COMMON.netherFollowRangeMultiplier.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.netherKnockbackResistanceMultiplier.get();
            };
        }

        if (context.endDimension()) {
            multiplier *= switch (key) {
                case HEALTH -> Config.COMMON.endHealthMultiplier.get();
                case ATTACK -> Config.COMMON.endAttackMultiplier.get();
                case SPEED -> Config.COMMON.endSpeedMultiplier.get();
                case ARMOR -> Config.COMMON.endArmorMultiplier.get();
                case FOLLOW_RANGE -> Config.COMMON.endFollowRangeMultiplier.get();
                case KNOCKBACK_RESISTANCE -> Config.COMMON.endKnockbackResistanceMultiplier.get();
            };
        }

        return multiplier;
    }

    private static double safeFactor(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0 + SpawnMath.MAX_ENDLESS_SCALE, value));
    }

    private static double safeMultiplier(double value) {
        if (!Double.isFinite(value)) {
            return 1.0;
        }
        return Math.max(0.0, value);
    }

    private static double safeValue(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return value;
    }

    public static String getScalingStatus(ServerLevel level) {
        long currentDay = getCurrentDay(level);
        double factor = getStrengthFactor(level);
        int percentage = (int) Math.round(factor * 100.0);
        int healthBonus = (int) Math.round(Config.COMMON.maxHealthBoost.get() * factor);
        int speedBonusPercent = (int) Math.round(Config.COMMON.maxSpeedBoost.get() * factor * 100.0);
        String scalingEnabled = Config.COMMON.enableDifficultyScaling.get() ? "ENABLED" : "DISABLED";
        String attrs = Config.COMMON.enableAttributeModifiers.get() ? "ON" : "OFF";
        String attrScaling = Config.COMMON.scaleAttributesWithDifficulty.get() ? "ON" : "OFF";
        String variantProfiles = Config.COMMON.enableVariantAttributeProfiles.get() ? "ON" : "OFF";
        String contextProfiles = Config.COMMON.enableBiomeDimensionAttributeMultipliers.get() ? "ON" : "OFF";
        int stepDays = Config.COMMON.scalingStepDays.get();
        String steps = stepDays <= 0
                ? "daily"
                : "every " + stepDays + " days, next rise on day " + SpawnMath.nextScalingStepDay(currentDay, stepDays);
        int maxExtra = Config.COMMON.maxExtraZombiesPerWave.get();
        double endless = Config.COMMON.endlessScalingPercentPerDay.get();
        String afterFull = endless > 0.0
                ? "keeps rising " + formatPercentNumber(endless) + " per day (endless)"
                : "stays at 100%";

        return String.format(
                "Difficulty scaling status:\n"
                        + "Enabled: %s | Current day: %d | Current strength: %d%%\n"
                        + "Progression: starts day %d, full strength day %d | Rises: %s\n"
                        + "After full strength: %s\n"
                        + "Extra zombies per wave: +%d now, +%d at 100%% strength\n"
                        + "Current legacy bonuses: speed +%d%%, health +%d\n"
                        + "Full-strength gear chances: armor %.0f%%, weapon %.0f%% | drop %s per item\n"
                        + "Advanced attributes: %s | Day scaling: %s | Variant profiles: %s | Context profiles: %s\n"
                        + "Base multipliers: health x%.2f, attack x%.2f, speed x%.2f\n"
                        + "/za gear - choose the armor and weapons zombies get, including modded items",
                scalingEnabled,
                currentDay,
                percentage,
                Config.COMMON.scalingStartDay.get(),
                Config.COMMON.maxScalingDay.get(),
                steps,
                afterFull,
                SpawnMath.scaledExtraZombies(maxExtra, factor),
                maxExtra,
                speedBonusPercent,
                healthBonus,
                Config.COMMON.maxArmorChance.get() * 100.0,
                Config.COMMON.maxWeaponChance.get() * 100.0,
                ZombieGear.formatChance(ZombieGear.dropChance()),
                attrs,
                attrScaling,
                variantProfiles,
                contextProfiles,
                Config.COMMON.baseHealthMultiplier.get(),
                Config.COMMON.baseAttackMultiplier.get(),
                Config.COMMON.baseSpeedMultiplier.get());
    }

    /** 1.0 -> "1%", 0.5 -> "0.5%". */
    public static String formatPercentNumber(double percent) {
        return (percent == Math.rint(percent)
                ? String.valueOf((long) percent)
                : String.format(java.util.Locale.ROOT, "%.2f", percent).replaceAll("\\.?0+$", "")) + "%";
    }
}
