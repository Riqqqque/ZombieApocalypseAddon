package com.rique.zombieapocalypse;

import java.util.Map;
import java.util.WeakHashMap;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.block.state.BlockState;

public final class ZombieBlockBreaker {

    @FunctionalInterface
    public interface DestroyPermission {
        boolean canDestroy(ServerLevel level, BlockPos pos, Zombie zombie, boolean respectMobGriefing);
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Direction[] HORIZONTAL_DIRECTIONS = {
            Direction.NORTH,
            Direction.SOUTH,
            Direction.WEST,
            Direction.EAST
    };

    // Server thread only. A skipped tick (including unload or a tower action) cancels the attempt.
    private static final Map<Zombie, Attempt> ATTEMPTS = new WeakHashMap<>();
    private static String cachedIds;
    private static BreakingBlocks cachedFilter;
    private static String cachedProfileText;
    private static BreakingProfiles cachedProfiles;

    private static final class Attempt {
        final BlockPos pos;
        final BlockState state;
        final int targetId;
        final Settings settings;
        final long started;
        long lastTick;

        Attempt(BlockPos pos, BlockState state, int targetId, Settings settings, long started) {
            this.pos = pos;
            this.state = state;
            this.targetId = targetId;
            this.settings = settings;
            this.started = started;
            this.lastTick = started;
        }
    }

    static void clearRuntimeState() {
        ATTEMPTS.clear();
        cachedIds = null;
        cachedFilter = null;
        cachedProfileText = null;
        cachedProfiles = null;
    }

    private static BreakingBlocks filter() {
        String ids = Config.COMMON.zombieBlockBreakingAllowedBlocks.get();
        if (!ids.equals(cachedIds)) {
            cachedFilter = BreakingBlocks.parse(ids);
            cachedIds = ids;
        }
        return cachedFilter;
    }

    // EventHandler already checked zombie compatibility and external AI ownership.
    private static int breakDuration(Zombie zombie) {
        int fallback = Config.COMMON.zombieBlockBreakingDuration.get();
        String text = Config.COMMON.zombieBlockBreakingProfiles.get();
        if (text.isEmpty()) {
            return fallback;
        }
        if (!text.equals(cachedProfileText)) {
            cachedProfiles = BreakingProfiles.parse(text);
            cachedProfileText = text;
        }
        var id = EntityType.getKey(zombie.getType());
        return id == null ? fallback : cachedProfiles.duration(id.toString(), fallback);
    }

    private record Settings(
            BreakingBlocks filter,
            int duration,
            boolean debugLogging,
            double chance,
            int range,
            double maxHardness,
            boolean dropBlocks,
            boolean requireTarget,
            boolean requireObstacle,
            boolean respectMobGriefing,
            boolean allowBlockEntities,
            boolean allowToolRequiredBlocks,
            boolean allowLightBlocks) {

        static Settings capture(Zombie zombie) {
            return new Settings(
                    ZombieBlockBreaker.filter(),
                    breakDuration(zombie),
                    Config.COMMON.enableDebugLogging.get(),
                    ConfigValidator.probability(Config.COMMON.zombieBlockBreakingChance.get()),
                    Math.max(1, Config.COMMON.zombieBlockBreakingRange.get()),
                    Math.max(0.0, Config.COMMON.zombieBlockBreakingMaxHardness.get()),
                    Config.COMMON.zombieBlockBreakingDropBlocks.get(),
                    Config.COMMON.zombieBlockBreakingRequireTarget.get(),
                    Config.COMMON.zombieBlockBreakingRequireObstacle.get(),
                    Config.COMMON.zombieBlockBreakingRespectMobGriefing.get(),
                    Config.COMMON.zombieBlockBreakingAllowBlockEntities.get(),
                    Config.COMMON.zombieBlockBreakingAllowToolRequiredBlocks.get(),
                    Config.COMMON.zombieBlockBreakingAllowLightBlocks.get());
        }
    }

    private ZombieBlockBreaker() {
    }

    public static boolean tick(Zombie zombie, DestroyPermission destroyPermission) {
        Attempt attempt = ATTEMPTS.get(zombie);
        boolean acted = tick(zombie, destroyPermission, attempt);
        if (attempt != null && (!acted || durationReached(attempt.started, zombie.level().getGameTime(),
                attempt.settings.duration()))) {
            ATTEMPTS.remove(zombie);
        }
        return acted;
    }

    static boolean durationReached(long started, long now, int duration) {
        return now - started >= duration;
    }

    static boolean canContinue(long lastTick, long now, int previousTarget, int currentTarget,
            boolean sameSettings, boolean sameBlock) {
        return now == lastTick + 1 && previousTarget == currentTarget && sameSettings && sameBlock;
    }

    private static boolean tick(Zombie zombie, DestroyPermission destroyPermission, Attempt attempt) {
        if (!(zombie.level() instanceof ServerLevel level) || !zombie.isAlive() || zombie.isNoAi()) {
            return false;
        }

        if (!HordeManager.isAbilityActive(level,
                Config.COMMON.enableZombieBlockBreaking.get(),
                Config.COMMON.zombieBlockBreakingStartDay.get(),
                Config.COMMON.zombieBlockBreakingDuringEvents.get())) {
            return false;
        }

        long gameTime = level.getGameTime();
        if (attempt == null && !isScheduledTick(gameTime, zombie.getId(), Config.COMMON.zombieBlockBreakingInterval.get())) {
            return false;
        }

        Settings settings = Settings.capture(zombie);
        LivingEntity target = getValidTarget(zombie);
        if (settings.requireTarget() && target == null) {
            return false;
        }

        if (settings.chance() <= 0.0 || (attempt == null && zombie.getRandom().nextDouble() >= settings.chance())) {
            return false;
        }

        boolean hasLineOfSight = target != null && zombie.hasLineOfSight(target);
        if (!isObstacleCheckSatisfied(settings.requireObstacle(), zombie.horizontalCollision, target != null, hasLineOfSight)) {
            return false;
        }

        int targetId = target == null ? -1 : target.getId();
        if (attempt != null && !canContinue(attempt.lastTick, gameTime, attempt.targetId, targetId,
                settings.equals(attempt.settings), level.isLoaded(attempt.pos)
                        && attempt.state == level.getBlockState(attempt.pos))) {
            return false;
        }
        boolean waiting = attempt != null && !durationReached(attempt.started, gameTime, settings.duration());
        // The loader hook can fire events. Do not fire it every tick during the countdown.
        BlockPos targetPos = findBreakTarget(level, zombie, target, settings,
                attempt == null ? destroyPermission : (world, pos, mob, respect) -> pos.equals(attempt.pos)
                        && (waiting || destroyPermission.canDestroy(world, pos, mob, respect)));
        if (targetPos == null) {
            return false;
        }

        if (attempt != null) {
            if (!attempt.pos.equals(targetPos) || attempt.state != level.getBlockState(targetPos)) {
                return false;
            }
            if (waiting) {
                attempt.lastTick = gameTime;
                return true;
            }
        } else if (settings.duration() > 0) {
            ATTEMPTS.put(zombie, new Attempt(targetPos, level.getBlockState(targetPos),
                    targetId, settings, gameTime));
            return true;
        }

        boolean destroyed = level.destroyBlock(targetPos, settings.dropBlocks(), zombie);
        if (destroyed && settings.debugLogging()) {
            LOGGER.info("[ZombieApocalypse] {} broke block at {}", zombie.getType().getDescriptionId(), targetPos);
        }
        return destroyed;
    }

    static boolean isBlockBreakingActive(boolean enabled, long currentDay, int startDay) {
        return HordeManager.isAbilityActive(enabled, currentDay, startDay, false, false);
    }

    static boolean isScheduledTick(long gameTime, int entityId, int intervalTicks) {
        int safeInterval = Math.max(1, intervalTicks);
        return Math.floorMod(gameTime + entityId, safeInterval) == 0L;
    }

    static boolean isObstacleCheckSatisfied(
            boolean requireObstacle,
            boolean horizontalCollision,
            boolean hasTarget,
            boolean hasLineOfSight) {
        return !requireObstacle || horizontalCollision || (hasTarget && !hasLineOfSight);
    }

    static boolean isHardnessAllowed(float hardness, double maxHardness) {
        return hardness >= 0.0F && hardness <= Math.max(0.0, maxHardness);
    }

    static boolean isProtectedByConfig(
            boolean hasBlockEntity,
            boolean allowBlockEntities,
            boolean requiresCorrectTool,
            boolean allowToolRequiredBlocks,
            int lightEmission,
            boolean allowLightBlocks) {
        return (hasBlockEntity && !allowBlockEntities)
                || (requiresCorrectTool && !allowToolRequiredBlocks)
                || (lightEmission > 0 && !allowLightBlocks);
    }

    private static LivingEntity getValidTarget(Zombie zombie) {
        LivingEntity target = zombie.getTarget();
        if (target == null || !target.isAlive()) {
            return null;
        }

        if (target instanceof ServerPlayer player && (player.isCreative() || player.isSpectator())) {
            return null;
        }

        return target;
    }

    private static BlockPos findBreakTarget(
            ServerLevel level,
            Zombie zombie,
            LivingEntity target,
            Settings settings,
            DestroyPermission destroyPermission) {
        Direction primaryDirection = getPrimaryDirection(zombie, target);
        BlockPos origin = zombie.blockPosition();

        BlockPos found = findBreakTargetInDirection(
                level, zombie, settings, destroyPermission, origin, primaryDirection, settings.range());
        if (found != null) {
            return found;
        }

        for (Direction direction : HORIZONTAL_DIRECTIONS) {
            if (direction == primaryDirection) {
                continue;
            }

            found = findBreakTargetInDirection(level, zombie, settings, destroyPermission, origin, direction, 1);
            if (found != null) {
                return found;
            }
        }

        return null;
    }

    private static BlockPos findBreakTargetInDirection(
            ServerLevel level,
            Zombie zombie,
            Settings settings,
            DestroyPermission destroyPermission,
            BlockPos origin,
            Direction direction,
            int maxDistance) {
        for (int distance = 1; distance <= maxDistance; distance++) {
            boolean encounteredBlockingBlock = false;

            for (int height = 0; height <= 1; height++) {
                BlockPos candidate = origin.relative(direction, distance).above(height);
                if (!level.isLoaded(candidate) || !level.getWorldBorder().isWithinBounds(candidate)) {
                    continue;
                }

                BlockState state = level.getBlockState(candidate);
                boolean passThrough = isSearchPassThrough(
                        state.isAir(),
                        !state.getFluidState().isEmpty(),
                        state.getCollisionShape(level, candidate).isEmpty());
                if (passThrough) {
                    continue;
                }

                encounteredBlockingBlock = true;
                if (canBreakCandidate(level, candidate, state, zombie, settings, destroyPermission)) {
                    return candidate.immutable();
                }
            }

            // Never reach through a protected or unbreakable front block to damage
            // something behind it.
            if (encounteredBlockingBlock) {
                return null;
            }
        }

        return null;
    }

    static boolean isSearchPassThrough(boolean air, boolean hasFluid, boolean collisionShapeEmpty) {
        return air || (hasFluid && collisionShapeEmpty);
    }

    private static Direction getPrimaryDirection(Zombie zombie, LivingEntity target) {
        if (target != null) {
            double dx = target.getX() - zombie.getX();
            double dz = target.getZ() - zombie.getZ();
            if (Math.abs(dx) > Math.abs(dz)) {
                return dx >= 0.0 ? Direction.EAST : Direction.WEST;
            }
            if (Math.abs(dz) > 0.0001D) {
                return dz >= 0.0 ? Direction.SOUTH : Direction.NORTH;
            }
        }

        Direction direction = zombie.getDirection();
        return direction.getAxis().isVertical() ? Direction.NORTH : direction;
    }

    private static boolean canBreakCandidate(
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            Zombie zombie,
            Settings settings,
            DestroyPermission destroyPermission) {
        if (isDoorProtected(
                state.is(BlockTags.DOORS),
                ZombieCompatibility.shouldRespectDoorBreakingAbility(),
                zombie.canBreakDoors())) {
            return false;
        }

        if (!isAllowedBlockState(level, pos, state, settings)) {
            return false;
        }

        return destroyPermission.canDestroy(level, pos, zombie, settings.respectMobGriefing())
                && state == level.getBlockState(pos);
    }

    static boolean isDoorProtected(boolean door, boolean respectDoorBreakingAbility, boolean zombieCanBreakDoors) {
        return door && respectDoorBreakingAbility && !zombieCanBreakDoors;
    }

    private static boolean isAllowedBlockState(ServerLevel level, BlockPos pos, BlockState state, Settings settings) {
        if (!settings.filter().unrestricted()) {
            var id = level.registryAccess().lookupOrThrow(Registries.BLOCK).getKey(state.getBlock());
            if (id == null || !settings.filter().allows(id.toString())) {
                return false;
            }
        }
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }

        if (state.is(BlockTags.DRAGON_IMMUNE)
                || state.is(BlockTags.WITHER_IMMUNE)
                || state.is(BlockTags.FEATURES_CANNOT_REPLACE)) {
            return false;
        }

        if (!isHardnessAllowed(state.getDestroySpeed(level, pos), settings.maxHardness())) {
            return false;
        }

        return !isProtectedByConfig(
                state.hasBlockEntity(),
                settings.allowBlockEntities(),
                state.requiresCorrectToolForDrops(),
                settings.allowToolRequiredBlocks(),
                state.getLightEmission(level, pos),
                settings.allowLightBlocks());
    }
}
