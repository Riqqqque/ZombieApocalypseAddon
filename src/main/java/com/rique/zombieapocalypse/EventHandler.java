package com.rique.zombieapocalypse;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

@EventBusSubscriber(modid = ZombieApocalypseAddon.MODID)
public final class EventHandler {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long EXTERNAL_FIRE_GRACE_TICKS = 30L * 20L;
    private static final long FIRE_STATE_PRUNE_INTERVAL_TICKS = 20L;
    private static final long COOLDOWN_PRUNE_INTERVAL_TICKS = 60L * 20L;
    private static final Map<UUID, Long> EXTERNAL_FIRE_UNTIL = new HashMap<>();
    private static final Map<UUID, Zombie> SUN_BURN_CANDIDATES = new HashMap<>();
    private static int lastWarnedMinSpawnDistance = Integer.MIN_VALUE;
    private static int lastWarnedSpawnRange = Integer.MIN_VALUE;

    private record SpawnRuntimeSettings(
            boolean deathCooldownEnabled,
            boolean debugLogging,
            boolean spawnEffectsEnabled,
            boolean spawnSoundEnabled,
            boolean spawnParticlesEnabled,
            boolean requireOpenSky,
            boolean variantsEnabled,
            boolean biomeModifiersEnabled,
            boolean mushroomSafeZone,
            int maxZombiesPerPlayer,
            int horizontalRange,
            int minDistance,
            int attemptsPerZombie,
            int maxBlockLightForSpawning,
            double babyZombieChance,
            double desertHuskBonus,
            double waterDrownedBonus,
            SpawnMath.VariantWeights baseVariantWeights) {

        static SpawnRuntimeSettings capture(ServerLevel level, boolean bloodMoonActive) {
            boolean variantsEnabled = Config.COMMON.enableZombieVariants.get();
            SpawnMath.VariantWeights baseVariantWeights = variantsEnabled
                    ? SpawnMath.normalizeVariantWeights(
                            ConfigValidator.probability(Config.COMMON.zombieVillagerChance.get()),
                            ConfigValidator.probability(Config.COMMON.huskChance.get()),
                            ConfigValidator.probability(Config.COMMON.drownedChance.get()))
                    : SpawnMath.normalizeVariantWeights(0.0, 0.0, 0.0);

            return new SpawnRuntimeSettings(
                    Config.COMMON.enableDeathCooldown.get(),
                    Config.COMMON.enableDebugLogging.get(),
                    Config.COMMON.enableSpawnEffects.get(),
                    Config.COMMON.spawnSound.get(),
                    Config.COMMON.spawnParticles.get(),
                    level.dimension() == Level.OVERWORLD && Config.COMMON.requireOpenSkyForOverworldSpawns.get(),
                    variantsEnabled,
                    Config.COMMON.enableBiomeModifiers.get(),
                    Config.COMMON.mushroomSafeZone.get(),
                    nearbyZombieCap(
                            Config.COMMON.maxDayZombiesPerPlayer.get(),
                            Config.COMMON.maxNightZombiesPerPlayer.get(),
                            Config.COMMON.maxBloodMoonZombiesPerPlayer.get(),
                            !level.dimensionType().hasFixedTime() && !level.isBrightOutside(),
                            bloodMoonActive),
                    Math.max(1, Config.COMMON.spawnRange.get()),
                    Math.max(0, Config.COMMON.minSpawnDistance.get()),
                    Math.max(1, Config.COMMON.spawnAttemptsPerZombie.get()),
                    Config.COMMON.maxBlockLightForSpawning.get(),
                    ConfigValidator.probability(Config.COMMON.babyZombieChance.get()),
                    Config.COMMON.desertHuskBonus.get(),
                    Config.COMMON.waterDrownedBonus.get(),
                    baseVariantWeights);
        }

        boolean hasImpossibleDistanceConfig() {
            return SpawnMath.isSpawnDistanceImpossible(minDistance, horizontalRange);
        }

        int minDistanceSquared() {
            return minDistance * minDistance;
        }

        int maxAttemptsForWave(int requestedSpawns) {
            return Math.max(requestedSpawns, requestedSpawns * attemptsPerZombie);
        }

        SpawnMath.VariantWeights variantWeights(boolean desertBiome, boolean waterBiome) {
            return ConfigValidator.biomeAdjustedVariantWeights(
                    baseVariantWeights,
                    variantsEnabled,
                    biomeModifiersEnabled,
                    desertHuskBonus,
                    waterDrownedBonus,
                    desertBiome,
                    waterBiome);
        }
    }

    private EventHandler() {
    }

    public static void clearRuntimeState() {
        EXTERNAL_FIRE_UNTIL.clear();
        SUN_BURN_CANDIDATES.clear();
        lastWarnedMinSpawnDistance = Integer.MIN_VALUE;
        lastWarnedSpawnRange = Integer.MIN_VALUE;
        ZombieBlockBreaker.clearRuntimeState();
        ZombieBlockPlacer.clearRuntimeState();
        ZombieTowering.clearRuntimeState();
        ZombieHunt.clearRuntimeState();
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        clearRuntimeState();
    }

    @SubscribeEvent
    public static void onLivingIncomingDamage(LivingIncomingDamageEvent event) {
        if (!Config.COMMON.preventSunBurn.get()
                || !(event.getEntity() instanceof Zombie zombie)
                || !ZombieClassMobs.isZombieClass(zombie)) {
            return;
        }

        if (!event.getSource().is(DamageTypeTags.IS_FIRE) || !(zombie.level() instanceof ServerLevel level)) {
            return;
        }

        long gameTime = level.getGameTime();
        boolean onFireDamage = event.getSource().is(DamageTypes.ON_FIRE);
        if (shouldCancelSunFireDamage(
                onFireDamage,
                onFireDamage && isLikelySunBurnContext(zombie),
                hasRecentExternalFire(zombie, gameTime))) {
            event.setCanceled(true);
            zombie.clearFire();
            return;
        }

        rememberExternalFire(zombie, gameTime);
    }

    @SubscribeEvent
    public static void onEntityTick(EntityTickEvent.Pre event) {
        if (!(event.getEntity() instanceof Zombie zombie) || zombie.level().isClientSide()) {
            return;
        }

        if (ZombieHunt.isEnabled()) {
            ZombieHunt.tick(zombie, zombie.level().getGameTime());
        }

        if (!ZombieClassMobs.isZombieClass(zombie)) {
            return;
        }

        if (Config.COMMON.preventSunBurn.get()) {
            prepareSunBurnTick(zombie);
        } else {
            SUN_BURN_CANDIDATES.remove(zombie.getUUID());
        }

        if (ZombieTowering.needsMaintenance(zombie)) {
            ZombieTowering.tick(zombie);
            return;
        }

        if (!zombie.isNoAi()
                && hasEnabledSiegeFeature(
                        Config.COMMON.enableZombieBlockBreaking.get(),
                        Config.COMMON.enableZombieBlockPlacing.get(),
                        Config.COMMON.enableZombieTowering.get())
                && ZombieCompatibility.shouldUseAddonAi(zombie)) {
            boolean acted = ZombieTowering.tick(zombie);
            if (!acted) {
                acted = ZombieBlockBreaker.tick(zombie, EventHandler::canZombieDestroyBlock);
            }
            if (!acted) {
                ZombieBlockPlacer.tick(zombie, EventHandler::canZombiePlaceBlock);
            }
        }
    }

    @SubscribeEvent
    public static void onEntityTickComplete(EntityTickEvent.Post event) {
        if (event.getEntity() instanceof Zombie zombie && !zombie.level().isClientSide()) {
            finishSunBurnTick(zombie);
        }
    }

    @SubscribeEvent
    public static void onLevelTickComplete(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (!SUN_BURN_CANDIDATES.isEmpty()) {
            SUN_BURN_CANDIDATES.entrySet().removeIf(entry -> entry.getValue().level() == level);
        }
        ZombieTowering.positionStandingTowers(level);
    }

    private static void prepareSunBurnTick(Zombie zombie) {
        boolean onFire = zombie.isOnFire();
        if (!onFire) {
            clearExpiredExternalFire(zombie);
        }

        long gameTime = zombie.level().getGameTime();
        // Only remember zombies that could catch fire from daylight this tick. The sunlight check
        // itself waits for finishSunBurnTick, which only runs it for zombies that actually ignited.
        if (shouldTrackPotentialSunIgnition(
                Config.COMMON.preventSunBurn.get(),
                onFire,
                !onFire && zombie.level().isBrightOutside(),
                hasRecentExternalFire(zombie, gameTime))) {
            SUN_BURN_CANDIDATES.put(zombie.getUUID(), zombie);
        } else {
            SUN_BURN_CANDIDATES.remove(zombie.getUUID());
        }
    }

    private static void finishSunBurnTick(Zombie zombie) {
        if (!SUN_BURN_CANDIDATES.remove(zombie.getUUID(), zombie)
                || !Config.COMMON.preventSunBurn.get()
                || !zombie.isOnFire()) {
            return;
        }

        long gameTime = zombie.level().getGameTime();
        if (isLikelySunBurnContext(zombie) && !hasRecentExternalFire(zombie, gameTime)) {
            zombie.clearFire();
        }
    }

    @SubscribeEvent
    public static void onLivingDrops(LivingDropsEvent event) {
        if (!ZombieClassMobs.isZombieClass(event.getEntity())
                || !Config.COMMON.enableExtraDrops.get()
                || !(event.getEntity().level() instanceof ServerLevel dropLevel)
                || !dropLevel.getGameRules().get(GameRules.MOB_DROPS)) {
            return;
        }

        RandomSource random = event.getEntity().getRandom();
        addDrop(event, Items.BONE, ConfigValidator.probability(Config.COMMON.boneChance.get()), random);
        addDrop(event, Items.STRING, ConfigValidator.probability(Config.COMMON.stringChance.get()), random);
        addDrop(event, Items.GUNPOWDER, ConfigValidator.probability(Config.COMMON.gunpowderChance.get()), random);
        addDrop(event, Items.ENDER_PEARL, ConfigValidator.probability(Config.COMMON.enderPearlChance.get()), random);
        addDrop(event, Items.PHANTOM_MEMBRANE, ConfigValidator.probability(Config.COMMON.phantomMembraneChance.get()),
                random);
    }

    private static void addDrop(LivingDropsEvent event, Item item, double chance, RandomSource random) {
        if (chance <= 0.0 || random.nextDouble() >= chance) {
            return;
        }

        ItemEntity itemEntity = new ItemEntity(
                event.getEntity().level(),
                event.getEntity().getX(),
                event.getEntity().getY(),
                event.getEntity().getZ(),
                new ItemStack(item));
        event.getDrops().add(itemEntity);
    }

    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide()
                && event.getEntity() instanceof Zombie huntZombie
                && ZombieCompatibility.shouldUseAddonAi(huntZombie)) {
            ZombieHunt.injectGoals(huntZombie);
        }
        if (event.loadedFromDisk()
                || !(event.getLevel() instanceof ServerLevel level)
                || !(event.getEntity() instanceof Mob mob)
                || !ZombieClassMobs.isZombieClass(mob)) {
            return;
        }

        if (mob instanceof Zombie zombie
                && shouldForceAdultZombie(zombie.isBaby(), Config.COMMON.babyZombieChance.get())) {
            forceAdultZombie(zombie);
        }

        if (ZombieCompatibility.shouldApplyDifficulty(mob)) {
            DifficultyManager.applyScaling(mob, level, mob.blockPosition());
        }
    }

    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        if (event.getSource().getEntity() instanceof Zombie killerZombie) {
            ZombieHunt.onKilledByZombie(event.getEntity(), killerZombie);
        }
        if (event.getEntity() instanceof Zombie deadZombie
                && deadZombie.level() instanceof ServerLevel dropLevel) {
            int bonusRolls = ZombieHunt.bonusLootRolls(deadZombie);
            if (bonusRolls > 0) {
                ZombieHuntCompat.spawnBonusLoot(deadZombie, dropLevel, event.getSource(), bonusRolls);
            }
        }
        if (ZombieClassMobs.isZombieClass(event.getEntity()) && event.getEntity().level() instanceof ServerLevel serverLevel) {
            EXTERNAL_FIRE_UNTIL.remove(event.getEntity().getUUID());
            SUN_BURN_CANDIDATES.remove(event.getEntity().getUUID());
            if (event.getSource().getEntity() instanceof ServerPlayer player) {
                StatisticsManager.KillUpdate killUpdate = StatisticsManager.get(serverLevel)
                        .recordZombieClassKill(player.getUUID());
                ZombieKillAdvancements.awardForKillCount(player, killUpdate.milestoneKills());
            }
        }

        if (event.getEntity() instanceof ServerPlayer player && player.level() instanceof ServerLevel serverLevel) {
            StatisticsManager.get(serverLevel).startDeathCooldown(player.getUUID(), serverLevel.getGameTime());

            if (Config.COMMON.enableDebugLogging.get()) {
                LOGGER.info("[ZombieApocalypse] Death cooldown started for {}", player.getGameProfile().name());
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)
                || !(player.level() instanceof ServerLevel serverLevel)) {
            return;
        }

        StatisticsManager stats = StatisticsManager.get(serverLevel);
        if (stats.consumePendingAdvancementReset(player.getUUID())) {
            ZombieKillAdvancements.clearMilestones(player);
        }
        if (player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER) || serverLevel.getServer().isSingleplayerOwner(player.nameAndId())) {
            String notice = ConfigRepair.takeNotice();
            if (notice != null) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal("[Zombie Apocalypse] " + notice)
                        .withStyle(net.minecraft.ChatFormatting.GOLD));
            }
        }
    }

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Pre event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        long gameTime = level.getGameTime();
        if (level.dimension() == Level.OVERWORLD) {
            if (gameTime % FIRE_STATE_PRUNE_INTERVAL_TICKS == 0L) {
                pruneExpiredExternalFire(gameTime);
            }
            if (gameTime % COOLDOWN_PRUNE_INTERVAL_TICKS == 0L) {
                StatisticsManager.get(level).pruneExpiredCooldowns(gameTime);
            }
            HordeManager.tick(level);
        }

        if (!Config.COMMON.enableDaySpawning.get() || !canSpawnInDimension(level)) {
            return;
        }

        HordeManager.EventState eventState = HordeManager.getEventState(level);
        if (isDaytimeCustomSpawningBlocked(level, eventState.hordeActive())) {
            return;
        }

        boolean eventActive = eventState.hordeActive() || eventState.bloodMoonActive();
        int interval = ConfigValidator.spawnIntervalTicks(eventActive);
        // Each player gets their own offset inside the interval, so a full server does not run
        // every player's wave on the same tick.
        boolean anyPlayerDue = false;
        for (ServerPlayer player : level.players()) {
            if (isPlayerSpawnTick(gameTime, player.getId(), interval)) {
                anyPlayerDue = true;
                break;
            }
        }
        if (!anyPlayerDue) {
            return;
        }

        double effectiveChance = ConfigValidator.probability(Config.COMMON.daySpawnChance.get());
        if (shouldApplyNightBoost(
                !level.dimensionType().hasFixedTime(),
                level.isBrightOutside(),
                Config.COMMON.enableNightBoost.get())) {
            effectiveChance *= Config.COMMON.nightSpawnMultiplier.get();
        }

        effectiveChance *= eventState.spawnMultiplier();
        effectiveChance = Math.min(1.0, effectiveChance);

        if (effectiveChance <= 0.0) {
            return;
        }

        if (level.players().isEmpty()) {
            return;
        }

        SpawnRuntimeSettings settings = SpawnRuntimeSettings.capture(level, eventState.bloodMoonActive());
        if (settings.hasImpossibleDistanceConfig()) {
            warnImpossibleSpawnDistance(settings.minDistance(), settings.horizontalRange());
            return;
        }
        clearSpawnDistanceWarning();

        StatisticsManager stats = settings.deathCooldownEnabled() ? StatisticsManager.get(level) : null;
        for (ServerPlayer player : level.players()) {
            if (isPlayerSpawnTick(gameTime, player.getId(), interval)
                    && isEligibleSpawnPlayer(player.isAlive(), player.isSpectator(), player.isCreative())) {
                attemptSpawnZombie(level, player, effectiveChance, eventState, stats, settings, gameTime);
            }
        }
    }

    private static boolean canSpawnInDimension(ServerLevel level) {
        if (level.dimension() == Level.NETHER) {
            return Config.COMMON.netherSpawning.get();
        }
        if (level.dimension() == Level.END) {
            return Config.COMMON.endSpawning.get();
        }
        return true;
    }

    private static void attemptSpawnZombie(
            ServerLevel level,
            ServerPlayer player,
            double baseChance,
            HordeManager.EventState eventState,
            StatisticsManager stats,
            SpawnRuntimeSettings settings,
            long gameTime) {
        RandomSource random = level.getRandom();
        double effectiveChance = baseChance;

        if (stats != null) {
            effectiveChance *= stats.getSpawnFactor(player.getUUID(), gameTime);
        }

        if (effectiveChance <= 0.0 || random.nextDouble() >= effectiveChance) {
            return;
        }

        int nearbyZombies = countNearbyZombies(level, player, settings.horizontalRange());
        int maxZombies = settings.maxZombiesPerPlayer();

        if (nearbyZombies >= maxZombies) {
            if (settings.debugLogging()) {
                LOGGER.debug("[ZombieApocalypse] Skip spawn near {} because nearby={}/{}",
                        player.getGameProfile().name(), nearbyZombies, maxZombies);
            }
            return;
        }

        int countToSpawn = computeSpawnQuota(nearbyZombies, maxZombies, eventState.zombiesPerSpawn());
        if (countToSpawn <= 0) {
            return;
        }

        int maxAttempts = settings.maxAttemptsForWave(countToSpawn);
        int horizontalRange = settings.horizontalRange();
        int minDistanceSq = settings.minDistanceSquared();
        BlockPos playerPos = player.blockPosition();
        int playerX = playerPos.getX();
        int playerY = playerPos.getY();
        int playerZ = playerPos.getZ();
        BlockPos.MutableBlockPos spawnPos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();
        BlockPos firstSpawnPos = null;

        int spawned = 0;
        for (int i = 0; i < maxAttempts && spawned < countToSpawn; i++) {
            int x = playerX + random.nextInt(horizontalRange * 2 + 1) - horizontalRange;
            int z = playerZ + random.nextInt(horizontalRange * 2 + 1) - horizontalRange;
            if (!isSpawnColumnLoaded(level, x, z)) {
                continue;
            }

            int y = chooseSpawnY(level, playerY, random, x, z, scratchPos, settings.requireOpenSky());
            spawnPos.set(x, y, z);

            if (horizontalDistanceSquared(spawnPos, playerPos) < minDistanceSq) {
                continue;
            }

            if (settings.requireOpenSky() && !level.canSeeSky(spawnPos)) {
                continue;
            }

            if (!canSpawnInBiome(level, spawnPos, settings)) {
                continue;
            }

            if (!isValidSpawnSpace(level, spawnPos, scratchPos, EntityTypes.ZOMBIE)) {
                continue;
            }

            if (!isAllowedByBlockLight(level, spawnPos, settings.maxBlockLightForSpawning())) {
                continue;
            }

            Zombie zombie = createZombie(level, spawnPos, random, settings);
            if (zombie == null) {
                continue;
            }

            zombie.snapTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                    random.nextFloat() * 360.0F, 0.0F);

            boolean spawnAsBaby = random.nextDouble() < settings.babyZombieChance();
            zombie.setBaby(spawnAsBaby);

            if (!level.noCollision(zombie)) {
                continue;
            }

            Zombie.ZombieGroupData spawnGroupData = new Zombie.ZombieGroupData(spawnAsBaby, spawnAsBaby);
            if (!SpawnCompatibilityHooks.isPositionAllowed(zombie, level, EntitySpawnReason.EVENT)) {
                continue;
            }
            SpawnCompatibilityHooks.finalizeSpawn(
                    zombie,
                    level,
                    level.getCurrentDifficultyAt(spawnPos),
                    EntitySpawnReason.EVENT,
                    spawnGroupData);
            zombie.setBaby(spawnAsBaby);
            DifficultyManager.applyScaling(zombie, level, spawnPos);
            if (!level.addFreshEntity(zombie)) {
                continue;
            }
            spawned++;
            if (firstSpawnPos == null) {
                firstSpawnPos = spawnPos.immutable();
            }

            if (settings.debugLogging()) {
                LOGGER.debug("[ZombieApocalypse] Spawned {} at {} for {} (blockLight={}, maxBlockLight={})",
                        zombie.getType().getDescriptionId(),
                        spawnPos,
                        player.getGameProfile().name(),
                        level.getBrightness(LightLayer.BLOCK, spawnPos),
                        formatMaxBlockLight(settings.maxBlockLightForSpawning()));
            }
        }

        if (firstSpawnPos != null && settings.spawnEffectsEnabled()) {
            playSpawnEffects(level, firstSpawnPos, settings);
        }

        if (settings.debugLogging() && spawned > 0) {
            LOGGER.info("[ZombieApocalypse] Spawned {}/{} near {}",
                    spawned,
                    countToSpawn,
                    player.getGameProfile().name());
        }
    }

    private static int chooseSpawnY(
            ServerLevel level,
            int playerY,
            RandomSource random,
            int x,
            int z,
            BlockPos.MutableBlockPos scratchPos,
            boolean requireOpenSky) {
        if (level.dimension() == Level.NETHER) {
            int nearbyY = chooseNearbySpawnY(level, playerY, random, x, z, scratchPos);
            return nearbyY != Integer.MIN_VALUE
                    ? nearbyY
                    : Mth.clamp(playerY, level.getMinY() + 1, level.getMaxY() - 1);
        }

        if (level.dimension() == Level.OVERWORLD && !requireOpenSky) {
            int nearbyY = chooseNearbySpawnY(level, playerY, random, x, z, scratchPos);
            if (nearbyY != Integer.MIN_VALUE) {
                return nearbyY;
            }
        }

        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    private static int chooseNearbySpawnY(
            ServerLevel level,
            int playerY,
            RandomSource random,
            int x,
            int z,
            BlockPos.MutableBlockPos scratchPos) {
        int minY = Math.max(level.getMinY() + 1, playerY - 16);
        int maxY = Math.min(level.getMaxY() - 1, playerY + 16);
        if (minY > maxY) {
            return Integer.MIN_VALUE;
        }

        int startY = Mth.nextInt(random, minY, maxY);
        int maxOffset = maxY - minY;
        for (int offset = 0; offset <= maxOffset; offset++) {
            int below = startY - offset;
            if (below >= minY && hasStandingSpace(level, x, below, z, scratchPos)) {
                return below;
            }

            int above = startY + offset;
            if (offset > 0 && above <= maxY && hasStandingSpace(level, x, above, z, scratchPos)) {
                return above;
            }
        }

        return Integer.MIN_VALUE;
    }

    private static boolean hasStandingSpace(
            ServerLevel level,
            int x,
            int y,
            int z,
            BlockPos.MutableBlockPos scratchPos) {
        scratchPos.set(x, y, z);
        if (!level.getBlockState(scratchPos).isAir()) {
            return false;
        }

        scratchPos.set(x, y + 1, z);
        if (!level.getBlockState(scratchPos).isAir()) {
            return false;
        }

        scratchPos.set(x, y - 1, z);
        return level.getBlockState(scratchPos).isFaceSturdy(level, scratchPos, Direction.UP);
    }

    static boolean isSpawnColumnLoaded(ServerLevel level, int x, int z) {
        return level.hasChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
    }

    private static boolean isValidSpawnSpace(
            ServerLevel level,
            BlockPos spawnPos,
            BlockPos.MutableBlockPos scratchPos,
            EntityType<?> entityType) {
        if (!level.getWorldBorder().isWithinBounds(spawnPos)) {
            return false;
        }

        scratchPos.set(spawnPos.getX(), spawnPos.getY() - 1, spawnPos.getZ());
        if (!level.getBlockState(scratchPos).isValidSpawn(level, scratchPos, entityType)) {
            return false;
        }

        if (!isValidEmptySpawnBlock(level, spawnPos, entityType)) {
            return false;
        }

        scratchPos.set(spawnPos.getX(), spawnPos.getY() + 1, spawnPos.getZ());
        return isValidEmptySpawnBlock(level, scratchPos, entityType);
    }

    private static boolean isValidEmptySpawnBlock(ServerLevel level, BlockPos pos, EntityType<?> entityType) {
        BlockState state = level.getBlockState(pos);
        return NaturalSpawner.isValidEmptySpawnBlock(level, pos, state, state.getFluidState(), entityType);
    }

    private static boolean isAllowedByBlockLight(ServerLevel level, BlockPos spawnPos, int maxBlockLightForSpawning) {
        return isBlockLightSpawnAllowed(
                level.getBrightness(LightLayer.BLOCK, spawnPos),
                maxBlockLightForSpawning);
    }

    private static boolean canZombieDestroyBlock(
            ServerLevel level,
            BlockPos pos,
            Zombie zombie,
            boolean respectMobGriefing) {
        if (respectMobGriefing) {
            return CommonHooks.canEntityDestroy(level, pos, zombie);
        }

        BlockState state = level.getBlockState(pos);
        return state.canEntityDestroy(level, pos, zombie)
                && EventHooks.onEntityDestroyBlock(zombie, pos, state);
    }

    private static boolean canZombiePlaceBlock(
            ServerLevel level,
            BlockPos pos,
            Zombie zombie,
            boolean respectMobGriefing,
            Direction placementDirection) {
        if (respectMobGriefing && !EventHooks.canEntityGrief(level, zombie)) {
            return false;
        }

        return !EventHooks.onBlockPlace(
                zombie,
                BlockSnapshot.create(level.dimension(), level, pos),
                placementDirection);
    }

    private static int countNearbyZombies(ServerLevel level, ServerPlayer player, int range) {
        return level.getEntitiesOfClass(
                Mob.class,
                player.getBoundingBox().inflate(range),
                mob -> mob.isAlive() && ZombieClassMobs.isZombieClass(mob)).size();
    }

    private static boolean canSpawnInBiome(ServerLevel level, BlockPos pos, SpawnRuntimeSettings settings) {
        if (!settings.mushroomSafeZone()) {
            return true;
        }
        Holder<Biome> biomeHolder = level.getBiome(pos);
        return isBiomeSpawnAllowed(true, biomeHolder.is(Biomes.MUSHROOM_FIELDS));
    }

    static boolean isBiomeSpawnAllowed(boolean mushroomSafeZone, boolean mushroomFieldsBiome) {
        return !mushroomSafeZone || !mushroomFieldsBiome;
    }

    /**
     * The nearby cap for custom waves: the blood moon cap during a blood moon, the night cap at
     * night, otherwise the day cap. A cap of 0 falls through to the next one.
     */
    static int nearbyZombieCap(int dayCap, int nightCap, int bloodMoonCap, boolean night, boolean bloodMoon) {
        if (bloodMoon && bloodMoonCap > 0) {
            return bloodMoonCap;
        }
        return night && nightCap > 0 ? nightCap : dayCap;
    }

    /** True on the one tick per spawn interval that belongs to this player. */
    static boolean isPlayerSpawnTick(long gameTime, int playerId, int interval) {
        return interval <= 1 || Math.floorMod(gameTime + playerId, (long) interval) == 0L;
    }

    static boolean shouldApplyNightBoost(boolean hasDayNightCycle, boolean day, boolean enabled) {
        return enabled && hasDayNightCycle && !day;
    }

    static boolean hasEnabledSiegeFeature(boolean breaking, boolean placing, boolean towering) {
        return breaking || placing || towering;
    }

    static boolean isEligibleSpawnPlayer(boolean alive, boolean spectator, boolean creative) {
        return alive && !spectator && !creative;
    }

    static int computeSpawnQuota(int nearbyZombies, int maxZombies, int requestedSpawns) {
        int availableCapacity = Math.max(0, maxZombies - nearbyZombies);
        return Math.min(Math.max(1, requestedSpawns), availableCapacity);
    }

    static boolean isDaytimeCustomSpawningBlocked(
            boolean hasDayNightCycle,
            boolean isDay,
            boolean daytimeSpawningEnabled,
            long currentDay,
            int daylightSpawnStartDay,
            boolean hordeActive) {
        if (!hasDayNightCycle || !isDay) {
            return false;
        }
        if (!daytimeSpawningEnabled) {
            return true;
        }
        return !hordeActive && currentDay < Math.max(0, daylightSpawnStartDay);
    }

    static boolean isBlockLightSpawnAllowed(int blockLight, int maxBlockLightForSpawning) {
        if (maxBlockLightForSpawning < 0) {
            return true;
        }

        int cappedBlockLight = Mth.clamp(blockLight, 0, 15);
        int cappedMaxLight = Mth.clamp(maxBlockLightForSpawning, 0, 15);
        return cappedBlockLight <= cappedMaxLight;
    }

    static String formatMaxBlockLight(int maxBlockLightForSpawning) {
        return maxBlockLightForSpawning < 0 ? "ignored" : Integer.toString(Mth.clamp(maxBlockLightForSpawning, 0, 15));
    }

    static long horizontalDistanceSquared(BlockPos first, BlockPos second) {
        long dx = (long) first.getX() - second.getX();
        long dz = (long) first.getZ() - second.getZ();
        return dx * dx + dz * dz;
    }

    static boolean shouldForceAdultZombie(boolean isBaby, double babyZombieChance) {
        return isBaby && ConfigValidator.probability(babyZombieChance) <= 0.0;
    }

    private static void forceAdultZombie(Zombie zombie) {
        zombie.setBaby(false);
        if (zombie.isPassenger()) {
            zombie.stopRiding();
        }
    }

    private static boolean isDaytimeCustomSpawningBlocked(ServerLevel level, boolean hordeActive) {
        return isDaytimeCustomSpawningBlocked(
                !level.dimensionType().hasFixedTime(),
                level.isBrightOutside(),
                Config.COMMON.enableDaytimeSpawning.get(),
                DifficultyManager.getCurrentDay(level),
                Config.COMMON.daylightSpawnStartDay.get(),
                hordeActive);
    }

    private static Zombie createZombie(ServerLevel level, BlockPos pos, RandomSource random, SpawnRuntimeSettings settings) {
        if (!settings.variantsEnabled()) {
            return net.minecraft.world.entity.EntityTypes.ZOMBIE.create(level, EntitySpawnReason.EVENT);
        }

        Holder<Biome> biomeHolder = level.getBiome(pos);
        boolean desertBiome = ConfigValidator.isDesertStyleBiome(biomeHolder);
        boolean waterBiome = ConfigValidator.isWaterStyleBiome(biomeHolder);

        SpawnMath.VariantWeights weights = settings.variantWeights(desertBiome, waterBiome);
        double roll = random.nextDouble();

        if (roll < weights.zombieVillagerChance()) {
            return net.minecraft.world.entity.EntityTypes.ZOMBIE_VILLAGER.create(level, EntitySpawnReason.EVENT);
        }

        roll -= weights.zombieVillagerChance();
        if (roll < weights.huskChance()) {
            return net.minecraft.world.entity.EntityTypes.HUSK.create(level, EntitySpawnReason.EVENT);
        }

        roll -= weights.huskChance();
        if (roll < weights.drownedChance()) {
            return net.minecraft.world.entity.EntityTypes.DROWNED.create(level, EntitySpawnReason.EVENT);
        }

        return net.minecraft.world.entity.EntityTypes.ZOMBIE.create(level, EntitySpawnReason.EVENT);
    }

    private static void playSpawnEffects(ServerLevel level, BlockPos pos, SpawnRuntimeSettings settings) {
        if (settings.spawnSoundEnabled()) {
            level.playSound(null, pos, SoundEvents.ZOMBIE_AMBIENT, SoundSource.HOSTILE, 1.0F, 1.0F);
        }

        if (settings.spawnParticlesEnabled()) {
            level.sendParticles(ParticleTypes.SMOKE,
                    pos.getX() + 0.5D,
                    pos.getY() + 0.5D,
                    pos.getZ() + 0.5D,
                    10,
                    0.5D,
                    0.5D,
                    0.5D,
                    0.02D);
        }
    }

    private static boolean isLikelySunBurnContext(Zombie zombie) {
        if (!zombie.level().isBrightOutside() || zombie.level().isClientSide()) {
            return false;
        }

        if (zombie.isInWaterOrRain() || zombie.isInLava()) {
            return false;
        }

        BlockPos eyePos = BlockPos.containing(zombie.getX(), zombie.getEyeY(), zombie.getZ());
        if (!zombie.level().canSeeSky(eyePos)) {
            return false;
        }

        return hasStrongSunlight(
                zombie.level().getMaxLocalRawBrightness(eyePos),
                zombie.level().dimensionType().ambientLight());
    }

    static boolean hasStrongSunlight(int rawBrightness, float ambientLight) {
        float normalizedBrightness = (float) Mth.clamp(rawBrightness, 0, 15) / 15.0F;
        float adjustedBrightness = normalizedBrightness / (4.0F - (3.0F * normalizedBrightness));
        return Mth.lerp(Mth.clamp(ambientLight, 0.0F, 1.0F), adjustedBrightness, 1.0F) > 0.5F;
    }

    static boolean shouldCancelSunFireDamage(
            boolean onFireDamage,
            boolean likelySunBurnContext,
            boolean recentExternalFire) {
        return onFireDamage && likelySunBurnContext && !recentExternalFire;
    }

    static boolean shouldTrackPotentialSunIgnition(
            boolean preventSunBurn,
            boolean currentlyOnFire,
            boolean likelySunBurnContext,
            boolean recentExternalFire) {
        return preventSunBurn && !currentlyOnFire && likelySunBurnContext && !recentExternalFire;
    }

    private static void rememberExternalFire(Zombie zombie, long gameTime) {
        EXTERNAL_FIRE_UNTIL.put(zombie.getUUID(), gameTime + EXTERNAL_FIRE_GRACE_TICKS);
    }

    private static boolean hasRecentExternalFire(Zombie zombie, long gameTime) {
        Long until = EXTERNAL_FIRE_UNTIL.get(zombie.getUUID());
        if (until == null) {
            return false;
        }

        if (gameTime >= until) {
            EXTERNAL_FIRE_UNTIL.remove(zombie.getUUID());
            return false;
        }

        return true;
    }

    private static void clearExpiredExternalFire(Zombie zombie) {
        if (!EXTERNAL_FIRE_UNTIL.isEmpty()) {
            EXTERNAL_FIRE_UNTIL.remove(zombie.getUUID());
        }
    }

    static void pruneExpiredExternalFire(long gameTime) {
        if (EXTERNAL_FIRE_UNTIL.isEmpty()) {
            return;
        }
        EXTERNAL_FIRE_UNTIL.entrySet().removeIf(entry -> gameTime >= entry.getValue());
    }

    private static void warnImpossibleSpawnDistance(int minDistance, int horizontalRange) {
        if (lastWarnedMinSpawnDistance == minDistance && lastWarnedSpawnRange == horizontalRange) {
            return;
        }

        lastWarnedMinSpawnDistance = minDistance;
        lastWarnedSpawnRange = horizontalRange;
        LOGGER.warn(
                "[ZombieApocalypse] Custom spawning is paused: minSpawnDistance={} cannot fit inside spawnRange={}. "
                        + "Lower minSpawnDistance to {} or less, or raise spawnRange.",
                minDistance,
                horizontalRange,
                SpawnMath.maxHorizontalDistance(horizontalRange));
    }

    private static void clearSpawnDistanceWarning() {
        lastWarnedMinSpawnDistance = Integer.MIN_VALUE;
        lastWarnedSpawnRange = Integer.MIN_VALUE;
    }
}
