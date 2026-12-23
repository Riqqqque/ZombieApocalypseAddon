package com.rique.zombieapocalypse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import java.nio.file.Path;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import org.apache.commons.lang3.tuple.Pair;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

public final class Config {

    public static final ModConfigSpec COMMON_SPEC;
    public static final Common COMMON;
    private static final ThreadLocal<Map<List<String>, Object>> PENDING_CHANGES = new ThreadLocal<>();
    private static volatile ModConfig loadedConfig;

    static {
        Pair<Common, ModConfigSpec> specPair = new ModConfigSpec.Builder().configure(Common::new);
        COMMON_SPEC = specPair.getRight();
        COMMON = specPair.getLeft();
    }

    private Config() {
    }

    public static void bind(ModConfig config) {
        if (config.getSpec() == COMMON_SPEC) {
            loadedConfig = config;
        }
    }

    public static <T> void set(ModConfigSpec.ConfigValue<T> setting, T value) {
        ModConfigSpec.ValueSpec valueSpec = COMMON_SPEC.getSpec().get(setting.getPath());
        if (valueSpec != null && !valueSpec.test(value)) {
            throw new IllegalArgumentException("Value is outside the allowed range.");
        }

        Map<List<String>, Object> pending = PENDING_CHANGES.get();
        if (pending == null) {
            edit(() -> set(setting, value));
            return;
        }
        pending.put(List.copyOf(setting.getPath()), value);
    }

    public static void edit(Runnable changes) {
        if (PENDING_CHANGES.get() != null) {
            changes.run();
            return;
        }

        Map<List<String>, Object> pending = new LinkedHashMap<>();
        PENDING_CHANGES.set(pending);
        try {
            changes.run();
            applyChanges(pending);
        } finally {
            PENDING_CHANGES.remove();
        }
    }

    public static void editBreakingBlocks(java.util.function.UnaryOperator<String> edit) {
        applyChanges(new LinkedHashMap<>(), COMMON.zombieBlockBreakingAllowedBlocks, edit);
    }

    public static void editBreakingProfiles(java.util.function.UnaryOperator<String> edit) {
        applyChanges(new LinkedHashMap<>(), COMMON.zombieBlockBreakingProfiles, edit);
    }

    private static void applyChanges(Map<List<String>, Object> changes) {
        applyChanges(changes, null, null);
    }

    private static synchronized void applyChanges(Map<List<String>, Object> changes,
            ModConfigSpec.ConfigValue<String> editedSetting, java.util.function.UnaryOperator<String> edit) {
        if (changes.isEmpty() && edit == null) {
            return;
        }

        ModConfig config = loadedConfig;
        if (config == null || config.getLoadedConfig() == null) {
            throw new IllegalStateException("Zombie Apocalypse config is not loaded yet.");
        }

        var loaded = config.getLoadedConfig();
        if (adoptUnreloadedEdits(config.getFullPath(), loaded.config())) {
            COMMON_SPEC.afterReload();
            ConfigGuard.fileEdited();
        }
        // Merge list edits only after adopting any hand edit still waiting for the watcher.
        if (edit != null) {
            changes.put(editedSetting.getPath(), edit.apply(editedSetting.get()));
        }
        changes.forEach(loaded.config()::set);
        loaded.save();
        rememberFileState(config.getFullPath());
        COMMON_SPEC.afterReload();
        ConfigGuard.saved();
    }

    /**
     * The save below writes the whole in-memory config. If someone edited the file and NeoForge has
     * not reloaded it yet, that save would quietly undo their edit, so valid values that differ on
     * disk are taken into memory first. A file that does not parse or is missing more than a few
     * settings is ignored, because it is either mid-save or broken.
     */
    private static boolean adoptUnreloadedEdits(Path path, CommentedConfig memory) {
        ConfigRepair.stripByteOrderMark(path);
        Map<List<String>, Object> fromDisk = new LinkedHashMap<>();
        try (CommentedFileConfig disk = CommentedFileConfig.builder(path).sync().build()) {
            disk.load();
            int missing = 0;
            for (List<String> settingPath : defaultValues().keySet()) {
                Object value = normalize(settingPath, disk.get(settingPath));
                if (value == null) {
                    missing++;
                } else if (isAllowed(settingPath, value)
                        && !ConfigGuard.sameValue(value, memory.get(settingPath))) {
                    fromDisk.put(settingPath, value);
                }
            }
            if (missing > 3) {
                return false;
            }
        } catch (com.electronwill.nightconfig.core.io.ParsingException e) {
            // Saving now would write the settings in use over the file and throw away the rest of
            // the edit, so refuse until the file is fixed (the 1.20.1 build does the same).
            String where = ConfigRepair.brokenLines(path);
            throw new IllegalStateException("The config file has a syntax error"
                    + (where != null ? " on " + where : "") + ", so the change was not saved. Fix "
                    + path.getFileName() + " or delete it to regenerate it.", e);
        } catch (RuntimeException e) {
            return false;
        }
        fromDisk.forEach(memory::set);
        return !fromDisk.isEmpty();
    }

    public static void reloaded(ModConfig config) {
        bind(config);
    }

    /**
     * The loader accepts "true" and "false" written as text for on/off settings, but reading such a
     * setting then fails. Turns them into real booleans right after loading.
     */
    public static void normalizeLoaded(ModConfig config) {
        if (config.getSpec() != COMMON_SPEC || config.getLoadedConfig() == null) {
            return;
        }
        var loaded = config.getLoadedConfig();
        List<String> fixed = new java.util.ArrayList<>();
        for (List<String> settingPath : defaultValues().keySet()) {
            Object raw = loaded.config().get(settingPath);
            Object normalized = normalize(settingPath, raw);
            if (normalized != raw) {
                loaded.config().set(settingPath, normalized);
                fixed.add(settingPath.get(settingPath.size() - 1));
            }
        }
        if (!fixed.isEmpty()) {
            loaded.save();
            rememberFileState(config.getFullPath());
            COMMON_SPEC.afterReload();
            LOGGER.info("[ZombieApocalypse] Turned quoted on/off values into true/false: {}", String.join(", ", fixed));
        }
    }

    /** A setting's file value in the type the mod reads, such as "true" (text) to true for a switch. */
    static Object normalize(List<String> settingPath, Object value) {
        if (value instanceof String text && DEFAULTS_BY_PATH.get().get(settingPath) instanceof Boolean) {
            if (text.strip().equalsIgnoreCase("true")) {
                return Boolean.TRUE;
            }
            if (text.strip().equalsIgnoreCase("false")) {
                return Boolean.FALSE;
            }
        }
        return value;
    }

    private static final java.util.function.Supplier<Map<List<String>, Object>> DEFAULTS_BY_PATH =
            com.google.common.base.Suppliers.memoize(Config::defaultValues);

    // File watching. NeoForge reloads the file whenever it changes on disk, and when it catches a
    // text editor's save half written it "corrects" the missing settings to defaults and saves that
    // over the file, so the edit is lost and switches the player just turned on read as off again.
    // The mod removes that watch for its own file and polls instead, the same way the 1.20.1 build
    // does: a change is only applied once the file has stopped changing, a file that does not parse
    // or is mostly missing is never applied, and operators are told what changed.

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final long WATCH_INTERVAL_MILLIS = 1000L;
    private static final int MAX_MISSING_SETTINGS_TO_REPAIR = 3;
    private static volatile Thread watcher;
    private static volatile Path watchToRemove;
    private static volatile FileState appliedState = FileState.NONE;
    private static volatile FileState pendingState = FileState.NONE;
    private static volatile FileState reportedBrokenState = FileState.NONE;

    private record FileState(long modified, long size) {
        static final FileState NONE = new FileState(-1L, -1L);

        static FileState of(Path path) {
            try {
                return new FileState(java.nio.file.Files.getLastModifiedTime(path).toMillis(), java.nio.file.Files.size(path));
            } catch (java.io.IOException e) {
                return NONE;
            }
        }
    }

    public static void startWatching(ModConfig config) {
        if (config.getSpec() != COMMON_SPEC) {
            return;
        }
        Path path = config.getFullPath();
        // NeoForge adds its own watch right after the Loading event that calls this, so it is
        // removed from the watcher thread once loading has finished.
        watchToRemove = path;
        rememberFileState(path);
        synchronized (Config.class) {
            if (watcher == null) {
                Thread thread = new Thread(Config::watchLoop, "Zombie Apocalypse config watcher");
                thread.setDaemon(true);
                thread.start();
                watcher = thread;
            }
        }
    }

    private static void rememberFileState(Path path) {
        FileState state = FileState.of(path);
        appliedState = state;
        pendingState = state;
    }

    private static void watchLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(WATCH_INTERVAL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            try {
                Path loaderWatch = watchToRemove;
                if (loaderWatch != null) {
                    watchToRemove = null;
                    com.electronwill.nightconfig.core.file.FileWatcher.defaultInstance().removeWatch(loaderWatch);
                }
                checkForEdit();
            } catch (RuntimeException e) {
                LOGGER.error("[ZombieApocalypse] Config file check failed", e);
            }
        }
    }

    private static void checkForEdit() {
        ModConfig config = loadedConfig;
        if (config == null || config.getLoadedConfig() == null) {
            return;
        }
        Path path = config.getFullPath();
        FileState now = FileState.of(path);
        if (now.equals(appliedState) || now.equals(FileState.NONE) || now.equals(reportedBrokenState)) {
            pendingState = now;
            return;
        }
        if (!now.equals(pendingState)) {
            // Still changing. Wait until it holds still for a full interval.
            pendingState = now;
            return;
        }
        reloadEditedFile(config, path, now);
    }

    private static synchronized void reloadEditedFile(ModConfig config, Path path, FileState state) {
        if (ConfigRepair.stripByteOrderMark(path)) {
            return; // Rewritten without the mark; the next check applies it.
        }
        Map<List<String>, Object> onDisk = new LinkedHashMap<>();
        boolean fileNeedsRewrite = false;
        try (CommentedFileConfig file = CommentedFileConfig.builder(path).sync().build()) {
            file.load();
            for (List<String> settingPath : defaultValues().keySet()) {
                Object value = file.get(settingPath);
                if (value != null) {
                    Object normalized = normalize(settingPath, value);
                    fileNeedsRewrite |= normalized != value;
                    onDisk.put(settingPath, normalized);
                }
            }
        } catch (com.electronwill.nightconfig.core.io.ParsingException e) {
            if (!state.equals(reportedBrokenState)) {
                String where = ConfigRepair.brokenLines(path);
                reportBroken(state, "The config file has a syntax error"
                        + (where != null ? " on " + where : " (" + e.getMessage() + ")")
                        + ", so your last edit was not applied and the current settings stay in use. Fix it and save again.");
            }
            return;
        }

        if (onDisk.isEmpty()) {
            reportBroken(state, "The config file is empty, so it was ignored and the current settings stay in use."
                    + " Use /za config reset all for defaults.");
            return;
        }
        int missing = defaultValues().size() - onDisk.size();
        if (missing > MAX_MISSING_SETTINGS_TO_REPAIR) {
            // Most likely a save that has not finished, or a file cut short. Applying it would turn
            // every missing setting into its default, so keep what is in use and wait for a full file.
            reportBroken(state, "The config file is missing " + missing + " settings, so it looks incomplete and was"
                    + " not applied. The current settings stay in use. Save the full file again, or use"
                    + " /za config reset <section> to restore defaults on purpose.");
            return;
        }

        var loaded = config.getLoadedConfig();
        CommentedConfig memory = loaded.config();
        List<String> kept = new java.util.ArrayList<>();
        fileNeedsRewrite |= missing > 0;
        for (List<String> settingPath : defaultValues().keySet()) {
            Object value = onDisk.get(settingPath);
            if (value == null) {
                kept.add(settingPath.get(settingPath.size() - 1) + " (missing)");
            } else if (isAllowed(settingPath, value)) {
                memory.set(settingPath, value);
            } else {
                // A wrong value keeps the one in use rather than silently turning into the default.
                kept.add(settingPath.get(settingPath.size() - 1) + " (" + value + ")");
                fileNeedsRewrite = true;
            }
        }
        COMMON_SPEC.afterReload();
        if (fileNeedsRewrite) {
            loaded.save();
            rememberFileState(path);
        } else {
            appliedState = state;
        }
        if (!kept.isEmpty()) {
            String message = "Kept the current value for " + kept.size() + (kept.size() == 1 ? " setting" : " settings")
                    + " that " + (kept.size() == 1 ? "was" : "were") + " missing or not allowed in the config file: "
                    + String.join(", ", kept.subList(0, Math.min(5, kept.size())))
                    + (kept.size() > 5 ? ", ..." : "") + ". Check the range in the setting's comment.";
            LOGGER.warn("[ZombieApocalypse] {}", message);
            notifyOperators(message);
        }
        ConfigGuard.fileEdited();
    }

    /** True when the spec accepts the value and it has the type the setting is read as. */
    static boolean isAllowed(List<String> settingPath, Object value) {
        if (!(COMMON_SPEC.getSpec().get(settingPath) instanceof ModConfigSpec.ValueSpec spec) || !spec.test(value)) {
            return false;
        }
        Object defaultValue = DEFAULTS_BY_PATH.get().get(settingPath);
        if (defaultValue instanceof Boolean) {
            return value instanceof Boolean;
        }
        if (defaultValue instanceof Number) {
            return value instanceof Number;
        }
        return true;
    }

    private static void reportBroken(FileState state, String message) {
        if (!state.equals(reportedBrokenState)) {
            reportedBrokenState = state;
            LOGGER.warn("[ZombieApocalypse] {}", message);
            notifyOperators(message);
        }
    }

    /** Puts a setting back to its default value. */
    public static <T> void reset(ModConfigSpec.ConfigValue<T> setting) {
        set(setting, setting.getDefault());
    }

    /** Saves several settings by path in one write, the same way single changes are saved. */
    public static void setAll(Map<List<String>, Object> values) {
        Map<List<String>, Object> pending = PENDING_CHANGES.get();
        if (pending == null) {
            edit(() -> setAll(values));
            return;
        }
        values.forEach((path, value) -> pending.put(List.copyOf(path), value));
    }

    /** Current value of every setting, keyed by its path. */
    public static Map<List<String>, Object> currentValues() {
        Map<List<String>, Object> values = new LinkedHashMap<>();
        forEachValue(COMMON_SPEC.getValues(), value -> values.put(value.getPath(), value.get()));
        return values;
    }

    /** Default value of every setting, keyed by its path. */
    public static Map<List<String>, Object> defaultValues() {
        Map<List<String>, Object> values = new LinkedHashMap<>();
        forEachValue(COMMON_SPEC.getValues(), value -> values.put(value.getPath(), value.getDefault()));
        return values;
    }

    /** Top-level config sections, such as dayspawning or blockbreaking. */
    public static List<String> sections() {
        return COMMON_SPEC.getValues().entrySet().stream().map(UnmodifiableConfig.Entry::getKey).toList();
    }

    public static boolean isLoaded() {
        ModConfig config = loadedConfig;
        return config != null && config.getLoadedConfig() != null;
    }

    /** Runs the task on the server thread when a server is running, otherwise right away. */
    public static void runOnServerThread(Runnable task) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            task.run();
        } else {
            server.execute(task);
        }
    }

    /** Tells online operators about a config problem the mod handled on its own. */
    public static void notifyOperators(String message) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            Component text = Component.literal("[Zombie Apocalypse] " + message).withStyle(ChatFormatting.GOLD);
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
                    player.sendSystemMessage(text);
                }
            }
        });
    }

    private static void forEachValue(UnmodifiableConfig values, Consumer<ModConfigSpec.ConfigValue<?>> action) {
        for (UnmodifiableConfig.Entry child : values.entrySet()) {
            Object entry = child.getRawValue();
            if (entry instanceof UnmodifiableConfig section) {
                forEachValue(section, action);
            } else if (entry instanceof ModConfigSpec.ConfigValue<?> value) {
                action.accept(value);
            }
        }
    }

    public static final class Common {

        // General
        public final ModConfigSpec.BooleanValue preventSunBurn;
        public final ModConfigSpec.BooleanValue enableExtraDrops;
        public final ModConfigSpec.BooleanValue enableDebugLogging;

        // Mod compatibility
        public final ModConfigSpec.BooleanValue enableModdedZombieCompatibility;
        public final ModConfigSpec.BooleanValue applyDifficultyToModdedZombies;
        public final ModConfigSpec.BooleanValue applyAiFeaturesToModdedZombies;
        public final ModConfigSpec.BooleanValue respectExternalSpawnRules;
        public final ModConfigSpec.BooleanValue respectExternalZombieAi;
        public final ModConfigSpec.BooleanValue respectExternalDifficulty;
        public final ModConfigSpec.BooleanValue respectZombieDoorBreakingAbility;
        public final ModConfigSpec.BooleanValue preserveExistingZombieEquipment;
        public final ModConfigSpec.ConfigValue<String> additionalZombieEntityTypes;
        public final ModConfigSpec.ConfigValue<String> excludedZombieEntityTypes;

        // Day spawning core
        public final ModConfigSpec.BooleanValue enableDaySpawning;
        public final ModConfigSpec.BooleanValue enableDaytimeSpawning;
        public final ModConfigSpec.IntValue daySpawnInterval;
        public final ModConfigSpec.DoubleValue daySpawnChance;
        public final ModConfigSpec.IntValue maxDayZombiesPerPlayer;
        public final ModConfigSpec.IntValue zombiesPerSpawn;
        public final ModConfigSpec.IntValue spawnRange;
        public final ModConfigSpec.IntValue minSpawnDistance;
        public final ModConfigSpec.IntValue spawnAttemptsPerZombie;
        public final ModConfigSpec.BooleanValue requireOpenSkyForOverworldSpawns;
        public final ModConfigSpec.IntValue maxBlockLightForSpawning;
        public final ModConfigSpec.IntValue daylightSpawnStartDay;

        // Zombie variants
        public final ModConfigSpec.BooleanValue enableZombieVariants;
        public final ModConfigSpec.DoubleValue huskChance;
        public final ModConfigSpec.DoubleValue drownedChance;
        public final ModConfigSpec.DoubleValue babyZombieChance;
        public final ModConfigSpec.DoubleValue zombieVillagerChance;

        // Zombie block breaking
        public final ModConfigSpec.BooleanValue enableZombieBlockBreaking;
        public final ModConfigSpec.IntValue zombieBlockBreakingStartDay;
        public final ModConfigSpec.BooleanValue zombieBlockBreakingDuringEvents;
        public final ModConfigSpec.IntValue zombieBlockBreakingInterval;
        public final ModConfigSpec.IntValue zombieBlockBreakingDuration;
        public final ModConfigSpec.ConfigValue<String> zombieBlockBreakingProfiles;
        public final ModConfigSpec.ConfigValue<String> zombieBlockBreakingAllowedBlocks;
        public final ModConfigSpec.DoubleValue zombieBlockBreakingChance;
        public final ModConfigSpec.IntValue zombieBlockBreakingRange;
        public final ModConfigSpec.DoubleValue zombieBlockBreakingMaxHardness;
        public final ModConfigSpec.BooleanValue zombieBlockBreakingDropBlocks;
        public final ModConfigSpec.BooleanValue zombieBlockBreakingRequireTarget;
        public final ModConfigSpec.BooleanValue zombieBlockBreakingRequireObstacle;
        public final ModConfigSpec.BooleanValue zombieBlockBreakingRespectMobGriefing;
        public final ModConfigSpec.BooleanValue zombieBlockBreakingAllowBlockEntities;
        public final ModConfigSpec.BooleanValue zombieBlockBreakingAllowToolRequiredBlocks;
        public final ModConfigSpec.BooleanValue zombieBlockBreakingAllowLightBlocks;

        // Zombie block placing
        public final ModConfigSpec.BooleanValue enableZombieBlockPlacing;
        public final ModConfigSpec.IntValue zombieBlockPlacingStartDay;
        public final ModConfigSpec.BooleanValue zombieBlockPlacingDuringEvents;
        public final ModConfigSpec.IntValue zombieBlockPlacingInterval;
        public final ModConfigSpec.DoubleValue zombieBlockPlacingChance;
        public final ModConfigSpec.ConfigValue<String> zombieBlockPlacingBlock;
        public final ModConfigSpec.IntValue zombieBlockPlacingMaxPerZombie;
        public final ModConfigSpec.IntValue zombieBlockPlacingMaxTargetDistance;
        public final ModConfigSpec.BooleanValue zombieBlockPlacingRequireTarget;
        public final ModConfigSpec.BooleanValue zombieBlockPlacingRequireObstacle;
        public final ModConfigSpec.BooleanValue zombieBlockPlacingRespectMobGriefing;
        public final ModConfigSpec.BooleanValue zombieBlockPlacingAllowBridges;
        public final ModConfigSpec.BooleanValue zombieBlockPlacingAllowSteps;
        public final ModConfigSpec.BooleanValue zombieBlockPlacingReplaceFluids;
        public final ModConfigSpec.BooleanValue zombieBlockPlacingReplaceReplaceableBlocks;

        // Zombie towering
        public final ModConfigSpec.BooleanValue enableZombieTowering;
        public final ModConfigSpec.IntValue zombieToweringStartDay;
        public final ModConfigSpec.BooleanValue zombieToweringDuringEvents;
        public final ModConfigSpec.BooleanValue zombieToweringStanding;
        public final ModConfigSpec.IntValue zombieToweringInterval;
        public final ModConfigSpec.DoubleValue zombieToweringChance;
        public final ModConfigSpec.IntValue zombieToweringMaxTargetDistance;
        public final ModConfigSpec.IntValue zombieToweringMinNearbyZombies;
        public final ModConfigSpec.DoubleValue zombieToweringCrowdRadius;
        public final ModConfigSpec.IntValue zombieToweringMaxStackSize;
        public final ModConfigSpec.IntValue zombieToweringMaxTowersPerPlayer;
        public final ModConfigSpec.BooleanValue zombieToweringDynamicHeightEnabled;
        public final ModConfigSpec.IntValue zombieToweringTargetHeightOffset;
        public final ModConfigSpec.BooleanValue zombieToweringSmartDismountEnabled;
        public final ModConfigSpec.BooleanValue zombieToweringJumpingEnabled;
        public final ModConfigSpec.IntValue zombieToweringJumpCooldownTicks;
        public final ModConfigSpec.DoubleValue zombieToweringDismountDistance;
        public final ModConfigSpec.DoubleValue zombieToweringVerticalBoost;
        public final ModConfigSpec.DoubleValue zombieToweringForwardBoost;
        public final ModConfigSpec.IntValue zombieToweringMaxHeightAboveTarget;
        public final ModConfigSpec.BooleanValue zombieToweringRequireObstacle;

        // Horde events
        public final ModConfigSpec.BooleanValue enableHordeEvents;
        public final ModConfigSpec.IntValue hordeIntervalDays;
        public final ModConfigSpec.DoubleValue hordeStartChance;
        public final ModConfigSpec.BooleanValue hordeStartsAtDusk;
        public final ModConfigSpec.IntValue hordeDurationMinutes;
        public final ModConfigSpec.DoubleValue hordeSpawnMultiplier;
        public final ModConfigSpec.IntValue hordeZombiesPerSpawn;
        public final ModConfigSpec.IntValue eventSpawnInterval;
        public final ModConfigSpec.BooleanValue enableEventNotifications;
        public final ModConfigSpec.BooleanValue enableDayCounterAnnouncements;

        // Blood moon
        public final ModConfigSpec.BooleanValue enableBloodMoon;
        public final ModConfigSpec.DoubleValue bloodMoonChance;
        public final ModConfigSpec.IntValue bloodMoonStartDay;
        public final ModConfigSpec.DoubleValue bloodMoonSpawnMultiplier;
        public final ModConfigSpec.IntValue bloodMoonZombiesPerSpawn;
        public final ModConfigSpec.IntValue maxBloodMoonZombiesPerPlayer;

        // Difficulty scaling
        public final ModConfigSpec.BooleanValue enableDifficultyScaling;
        public final ModConfigSpec.IntValue scalingStartDay;
        public final ModConfigSpec.IntValue maxScalingDay;
        public final ModConfigSpec.IntValue scalingStepDays;
        public final ModConfigSpec.IntValue maxExtraZombiesPerWave;
        public final ModConfigSpec.DoubleValue endlessScalingPercentPerDay;
        public final ModConfigSpec.DoubleValue maxSpeedBoost;
        public final ModConfigSpec.IntValue maxHealthBoost;
        public final ModConfigSpec.DoubleValue maxArmorChance;
        public final ModConfigSpec.DoubleValue maxWeaponChance;
        public final ModConfigSpec.DoubleValue gearDropChance;
        public final ModConfigSpec.ConfigValue<String> tier1Gear;
        public final ModConfigSpec.ConfigValue<String> tier2Gear;
        public final ModConfigSpec.ConfigValue<String> tier3Gear;
        public final ModConfigSpec.ConfigValue<String> tier4Gear;

        // Attribute tuning for zombie-class mobs
        public final ModConfigSpec.BooleanValue enableAttributeModifiers;
        public final ModConfigSpec.DoubleValue baseHealthMultiplier;
        public final ModConfigSpec.DoubleValue baseHealthBonus;
        public final ModConfigSpec.DoubleValue baseAttackMultiplier;
        public final ModConfigSpec.DoubleValue baseAttackBonus;
        public final ModConfigSpec.DoubleValue baseSpeedMultiplier;
        public final ModConfigSpec.DoubleValue baseSpeedBonus;
        public final ModConfigSpec.DoubleValue baseArmorMultiplier;
        public final ModConfigSpec.DoubleValue baseArmorBonus;
        public final ModConfigSpec.DoubleValue baseFollowRangeMultiplier;
        public final ModConfigSpec.DoubleValue baseFollowRangeBonus;
        public final ModConfigSpec.DoubleValue baseKnockbackResistanceMultiplier;
        public final ModConfigSpec.DoubleValue baseKnockbackResistanceBonus;
        public final ModConfigSpec.BooleanValue scaleAttributesWithDifficulty;
        public final ModConfigSpec.DoubleValue maxHealthScaleMultiplier;
        public final ModConfigSpec.DoubleValue maxHealthScaleBonus;
        public final ModConfigSpec.DoubleValue maxAttackScaleMultiplier;
        public final ModConfigSpec.DoubleValue maxAttackScaleBonus;
        public final ModConfigSpec.DoubleValue maxSpeedScaleMultiplier;
        public final ModConfigSpec.DoubleValue maxSpeedScaleBonus;
        public final ModConfigSpec.DoubleValue maxArmorScaleMultiplier;
        public final ModConfigSpec.DoubleValue maxArmorScaleBonus;
        public final ModConfigSpec.DoubleValue maxFollowRangeScaleMultiplier;
        public final ModConfigSpec.DoubleValue maxFollowRangeScaleBonus;
        public final ModConfigSpec.DoubleValue maxKnockbackResistanceScaleMultiplier;
        public final ModConfigSpec.DoubleValue maxKnockbackResistanceScaleBonus;
        public final ModConfigSpec.BooleanValue enableVariantAttributeProfiles;
        public final ModConfigSpec.DoubleValue zombieHealthMultiplier;
        public final ModConfigSpec.DoubleValue zombieHealthBonus;
        public final ModConfigSpec.DoubleValue zombieAttackMultiplier;
        public final ModConfigSpec.DoubleValue zombieAttackBonus;
        public final ModConfigSpec.DoubleValue zombieSpeedMultiplier;
        public final ModConfigSpec.DoubleValue zombieSpeedBonus;
        public final ModConfigSpec.DoubleValue zombieArmorMultiplier;
        public final ModConfigSpec.DoubleValue zombieArmorBonus;
        public final ModConfigSpec.DoubleValue zombieFollowRangeMultiplier;
        public final ModConfigSpec.DoubleValue zombieFollowRangeBonus;
        public final ModConfigSpec.DoubleValue zombieKnockbackResistanceMultiplier;
        public final ModConfigSpec.DoubleValue zombieKnockbackResistanceBonus;
        public final ModConfigSpec.DoubleValue huskHealthMultiplier;
        public final ModConfigSpec.DoubleValue huskHealthBonus;
        public final ModConfigSpec.DoubleValue huskAttackMultiplier;
        public final ModConfigSpec.DoubleValue huskAttackBonus;
        public final ModConfigSpec.DoubleValue huskSpeedMultiplier;
        public final ModConfigSpec.DoubleValue huskSpeedBonus;
        public final ModConfigSpec.DoubleValue huskArmorMultiplier;
        public final ModConfigSpec.DoubleValue huskArmorBonus;
        public final ModConfigSpec.DoubleValue huskFollowRangeMultiplier;
        public final ModConfigSpec.DoubleValue huskFollowRangeBonus;
        public final ModConfigSpec.DoubleValue huskKnockbackResistanceMultiplier;
        public final ModConfigSpec.DoubleValue huskKnockbackResistanceBonus;
        public final ModConfigSpec.DoubleValue drownedHealthMultiplier;
        public final ModConfigSpec.DoubleValue drownedHealthBonus;
        public final ModConfigSpec.DoubleValue drownedAttackMultiplier;
        public final ModConfigSpec.DoubleValue drownedAttackBonus;
        public final ModConfigSpec.DoubleValue drownedSpeedMultiplier;
        public final ModConfigSpec.DoubleValue drownedSpeedBonus;
        public final ModConfigSpec.DoubleValue drownedArmorMultiplier;
        public final ModConfigSpec.DoubleValue drownedArmorBonus;
        public final ModConfigSpec.DoubleValue drownedFollowRangeMultiplier;
        public final ModConfigSpec.DoubleValue drownedFollowRangeBonus;
        public final ModConfigSpec.DoubleValue drownedKnockbackResistanceMultiplier;
        public final ModConfigSpec.DoubleValue drownedKnockbackResistanceBonus;
        public final ModConfigSpec.DoubleValue zombieVillagerHealthMultiplier;
        public final ModConfigSpec.DoubleValue zombieVillagerHealthBonus;
        public final ModConfigSpec.DoubleValue zombieVillagerAttackMultiplier;
        public final ModConfigSpec.DoubleValue zombieVillagerAttackBonus;
        public final ModConfigSpec.DoubleValue zombieVillagerSpeedMultiplier;
        public final ModConfigSpec.DoubleValue zombieVillagerSpeedBonus;
        public final ModConfigSpec.DoubleValue zombieVillagerArmorMultiplier;
        public final ModConfigSpec.DoubleValue zombieVillagerArmorBonus;
        public final ModConfigSpec.DoubleValue zombieVillagerFollowRangeMultiplier;
        public final ModConfigSpec.DoubleValue zombieVillagerFollowRangeBonus;
        public final ModConfigSpec.DoubleValue zombieVillagerKnockbackResistanceMultiplier;
        public final ModConfigSpec.DoubleValue zombieVillagerKnockbackResistanceBonus;
        public final ModConfigSpec.BooleanValue enableBiomeDimensionAttributeMultipliers;
        public final ModConfigSpec.DoubleValue desertHealthMultiplier;
        public final ModConfigSpec.DoubleValue desertAttackMultiplier;
        public final ModConfigSpec.DoubleValue desertSpeedMultiplier;
        public final ModConfigSpec.DoubleValue desertArmorMultiplier;
        public final ModConfigSpec.DoubleValue desertFollowRangeMultiplier;
        public final ModConfigSpec.DoubleValue desertKnockbackResistanceMultiplier;
        public final ModConfigSpec.DoubleValue waterHealthMultiplier;
        public final ModConfigSpec.DoubleValue waterAttackMultiplier;
        public final ModConfigSpec.DoubleValue waterSpeedMultiplier;
        public final ModConfigSpec.DoubleValue waterArmorMultiplier;
        public final ModConfigSpec.DoubleValue waterFollowRangeMultiplier;
        public final ModConfigSpec.DoubleValue waterKnockbackResistanceMultiplier;
        public final ModConfigSpec.DoubleValue mushroomHealthMultiplier;
        public final ModConfigSpec.DoubleValue mushroomAttackMultiplier;
        public final ModConfigSpec.DoubleValue mushroomSpeedMultiplier;
        public final ModConfigSpec.DoubleValue mushroomArmorMultiplier;
        public final ModConfigSpec.DoubleValue mushroomFollowRangeMultiplier;
        public final ModConfigSpec.DoubleValue mushroomKnockbackResistanceMultiplier;
        public final ModConfigSpec.DoubleValue netherHealthMultiplier;
        public final ModConfigSpec.DoubleValue netherAttackMultiplier;
        public final ModConfigSpec.DoubleValue netherSpeedMultiplier;
        public final ModConfigSpec.DoubleValue netherArmorMultiplier;
        public final ModConfigSpec.DoubleValue netherFollowRangeMultiplier;
        public final ModConfigSpec.DoubleValue netherKnockbackResistanceMultiplier;
        public final ModConfigSpec.DoubleValue endHealthMultiplier;
        public final ModConfigSpec.DoubleValue endAttackMultiplier;
        public final ModConfigSpec.DoubleValue endSpeedMultiplier;
        public final ModConfigSpec.DoubleValue endArmorMultiplier;
        public final ModConfigSpec.DoubleValue endFollowRangeMultiplier;
        public final ModConfigSpec.DoubleValue endKnockbackResistanceMultiplier;

        // Night boost
        public final ModConfigSpec.BooleanValue enableNightBoost;
        public final ModConfigSpec.DoubleValue nightSpawnMultiplier;
        public final ModConfigSpec.IntValue maxNightZombiesPerPlayer;

        // Biome and dimension controls
        public final ModConfigSpec.BooleanValue enableBiomeModifiers;
        public final ModConfigSpec.DoubleValue desertHuskBonus;
        public final ModConfigSpec.DoubleValue waterDrownedBonus;
        public final ModConfigSpec.BooleanValue mushroomSafeZone;
        public final ModConfigSpec.BooleanValue netherSpawning;
        public final ModConfigSpec.BooleanValue endSpawning;

        // Death cooldown
        public final ModConfigSpec.BooleanValue enableDeathCooldown;
        public final ModConfigSpec.IntValue deathCooldownSeconds;
        public final ModConfigSpec.DoubleValue cooldownSpawnReduction;

        // Spawn feedback
        public final ModConfigSpec.BooleanValue enableSpawnEffects;
        public final ModConfigSpec.BooleanValue spawnSound;
        public final ModConfigSpec.BooleanValue spawnParticles;

        // Statistics
        public final ModConfigSpec.BooleanValue enableStatistics;

        // Extra drops
        public final ModConfigSpec.DoubleValue boneChance;
        public final ModConfigSpec.DoubleValue stringChance;
        public final ModConfigSpec.DoubleValue gunpowderChance;
        public final ModConfigSpec.DoubleValue enderPearlChance;
        public final ModConfigSpec.DoubleValue phantomMembraneChance;

        // Animal hunting
        public final ModConfigSpec.BooleanValue enableAnimalHunting;
        public final ModConfigSpec.BooleanValue huntBabies;
        public final ModConfigSpec.BooleanValue alwaysHunting;
        public final ModConfigSpec.BooleanValue berserkerHunting;
        public final ModConfigSpec.IntValue huntStartDay;
        public final ModConfigSpec.IntValue huntCooldownTicks;
        public final ModConfigSpec.IntValue huntCapPerZombiePerDay;
        public final ModConfigSpec.IntValue huntCapPerLevelPerDay;
        public final ModConfigSpec.DoubleValue huntFollowDistanceFactor;
        public final ModConfigSpec.BooleanValue eatDroppedFood;
        public final ModConfigSpec.IntValue eatCooldownTicks;
        public final ModConfigSpec.IntValue healthPerNutrition;
        public final ModConfigSpec.IntValue feedingMaxHealthBoost;
        public final ModConfigSpec.IntValue feedingMaxHealthBoostHardBonus;
        public final ModConfigSpec.BooleanValue rottenFleshGivesResistance;
        public final ModConfigSpec.IntValue foodCombatLockTicks;
        public final ModConfigSpec.DoubleValue foodCombatLockDistance;
        public final ModConfigSpec.BooleanValue persistentAfterEating;
        public final ModConfigSpec.BooleanValue fedZombiesDropExtraLoot;
        public final ModConfigSpec.DoubleValue extraLootHealthRatio;
        public final ModConfigSpec.BooleanValue fedZombiesBecomeLeaders;
        public final ModConfigSpec.BooleanValue zombifyHorses;
        public final ModConfigSpec.BooleanValue zombifyTamedHorses;
        public final ModConfigSpec.BooleanValue rideZombieHorses;
        public final ModConfigSpec.BooleanValue neverHuntZombieHorses;
        public final ModConfigSpec.ConfigValue<String> additionalHuntTargets;
        public final ModConfigSpec.ConfigValue<String> excludedHuntTargets;

        public Common(ModConfigSpec.Builder builder) {
            builder.comment(sectionComment(
                    "START HERE",
                    "Most servers only need the [dayspawning], [variants], [horde], [bloodmoon], and [scaling] sections.",
                    "Fast setup in game: /za preset casual, /za preset standard, or /za preset hardcore.",
                    "Check the important live settings with /za status. Use /za help for short command topics.",
                    "20 ticks = 1 second. Chances use decimals: 0.25 = 25%, 0.50 = 50%, and 1.0 = 100%.",
                    "In-game /za commands save right away and never reset your other settings. /za config reset <section> restores defaults.",
                    "Edits to this file are picked up while the game runs, but editing with the server stopped is safest.",
                    "Advanced settings are safe to leave at their defaults."))
                    .push("general");
            preventSunBurn = builder
                    .comment(
                            "Controls whether zombie-class mobs can burn in daylight.",
                            "true = they ignore sunlight burning, false = they burn like normal vanilla zombies.",
                            "Only sunlight burning is blocked here; other fire damage still works normally.")
                    .define("preventSunBurn", true);

            enableExtraDrops = builder
                    .comment(
                            "Enables the bonus loot chances in the [drops] section below.",
                            "Set this to false if you want to disable every extra drop with one switch.")
                    .define("enableExtraDrops", true);

            enableDebugLogging = builder
                    .comment(
                            "Writes extra spawn and event details to the log for troubleshooting.",
                            "Best left off unless you are testing or tracking down a problem.")
                    .define("enableDebugLogging", false);
            builder.pop();

            builder.comment(sectionComment(
                    "MOD COMPATIBILITY",
                    "Controls how this addon cooperates with other zombie, difficulty, AI, and spawn-control mods.",
                    "Beginner advice: skip this section and keep every default.",
                    "Quick reset: /za config reset compatibility restores the recommended safeguards.",
                    "No compatibility option creates a hard dependency. Missing mods and missing optional entity IDs are ignored."))
                    .push("compatibility");
            enableModdedZombieCompatibility = builder
                    .comment(
                            "Recognizes modded entities that extend Minecraft's normal Zombie class.",
                            "This lets them count toward caps and cleanup and receive configured drops, kill credit, and sunlight handling.",
                            "false = only vanilla zombie, husk, drowned, zombie villager, and explicitly listed/tagged entities are recognized.")
                    .define("enableModdedZombieCompatibility", true);

            applyDifficultyToModdedZombies = builder
                    .comment(
                            "Allows this addon's attribute and day-scaling pipeline to affect recognized modded zombies.",
                            "Disable this if another mod should have complete control over the stats of its own zombie variants.",
                            "The addon still marks each entity after one application, so its own scaling is never applied twice.")
                    .define("applyDifficultyToModdedZombies", true);

            applyAiFeaturesToModdedZombies = builder
                    .comment(
                            "Allows recognized modded Zombie subclasses to use enabled block breaking, block placing, and towering features.",
                            "This does nothing while those individual systems are disabled.",
                            "Disable it if a custom zombie has movement or destruction behavior that should remain untouched.")
                    .define("applyAiFeaturesToModdedZombies", true);

            respectExternalSpawnRules = builder
                    .comment(
                            "Lets other mods veto or adjust this addon's custom spawns through the loader's normal mob-spawn events.",
                            "Keep this true for spawn-control mods such as In Control! and Bad Mobs.",
                            "The addon's daylight and block-light rules still decide the normal default result.")
                    .define("respectExternalSpawnRules", true);

            respectExternalZombieAi = builder
                    .comment(
                            "Avoids running this addon's optional destructive/movement AI on mobs already managed by a known AI overhaul.",
                            "This prevents duplicate block breaking, leaps, or towering with Zombies Reworked, Improved Mobs, and Undead Nights.",
                            "Set false only when you intentionally want both mods' AI systems to stack.")
                    .define("respectExternalZombieAi", true);

            respectExternalDifficulty = builder
                    .comment(
                            "Avoids stacking this addon's attribute scaling on mobs controlled by a known external difficulty system.",
                            "Improved Mobs and specially tagged event zombies keep their own intended stats when this is true.",
                            "Set false if you intentionally want both difficulty systems to multiply together.")
                    .define("respectExternalDifficulty", true);

            respectZombieDoorBreakingAbility = builder
                    .comment(
                            "Stops the addon's block breaker from destroying doors when that zombie is not allowed to break doors.",
                            "Keep this true so Zombie Proof Doors and vanilla door-breaking rules remain authoritative.",
                            "Set false only if the addon's block-breaking feature should ignore that protection.")
                    .define("respectZombieDoorBreakingAbility", true);

            preserveExistingZombieEquipment = builder
                    .comment(
                            "Prevents difficulty scaling from replacing weapons or armor a zombie already has.",
                            "Keep this true for specialized mobs such as archers, sword zombies, bosses, and modded variants.",
                            "The addon may still fill an empty equipment slot. false restores the old overwrite behavior.")
                    .define("preserveExistingZombieEquipment", true);

            additionalZombieEntityTypes = builder
                    .comment(
                            "Optional comma-separated entity IDs to treat as zombie-class even if they do not extend Zombie.",
                            "Example: minecraft:giant,examplemod:infected_mob",
                            "Use exact namespace:path IDs. Invalid or missing IDs are ignored and reported when debug logging is enabled.",
                            "Most zombie mods do not need this because Zombie subclasses are detected automatically.")
                    .define("additionalZombieEntityTypes", "");

            excludedZombieEntityTypes = builder
                    .comment(
                            "Optional comma-separated entity IDs that this addon must never treat as zombie-class.",
                            "Exclusions win over automatic subclass detection, tags, and the additional list.",
                            "Example: examplemod:zombie_boss,examplemod:friendly_zombie")
                    .define("excludedZombieEntityTypes", "");
            builder.pop();

            builder.comment(sectionComment(
                    "CUSTOM DAY/NIGHT SPAWNING",
                    "This is the main pressure system. It creates extra zombie waves around survival players.",
                    "Safe beginner setup: keep the defaults, then lower daySpawnChance if the world feels too packed.",
                    "In game: /za spawn on turns custom waves on and keeps every value below as you set it.",
                    "Use enableDaytimeSpawning = false for permanent night-only custom waves.",
                    "Use maxBlockLightForSpawning if you want player-placed lights to protect bases from custom waves.",
                    "Performance warning: low intervals, high wave size, high caps, and high attempts can lag weak servers.",
                    "Hardcore setup: increase chance/amount slowly, then test with multiple players before publishing a pack."))
                    .push("dayspawning");
            enableDaySpawning = builder
                    .comment(
                            "Main on/off switch for all custom zombie spawning added by this mod.",
                            "If false, the mod stops creating its own zombie waves around players.",
                            "Active or queued horde and blood moon pressure is canceled because those events use custom waves.",
                            "Difficulty, sunlight, drops, stats, optional siege AI, and the morning day counter stay independent.")
                    .define("enableDaySpawning", true);

            enableDaytimeSpawning = builder
                    .comment(
                            "Controls custom waves during daytime in dimensions with a normal day/night cycle.",
                            "true = custom waves can spawn during both day and night.",
                            "false = night-only mode. Night waves, blood moons, and dusk hordes still work.",
                            "Daytime horde waves are blocked, dawn hordes (hordeStartsAtDusk = false) are paused, and /za events start is rejected during the day.",
                            "The Nether, End, and other fixed-time dimensions still use their own dimension toggles.",
                            "While this is false, daylightSpawnStartDay only delays scheduled hordes.",
                            "Applying a gameplay preset turns daytime custom spawning back on.")
                    .define("enableDaytimeSpawning", true);

            daySpawnInterval = builder
                    .comment(
                            "How often the mod checks whether to spawn a custom wave.",
                            "20 ticks = 1 second.",
                            "Default 120 = one check every 6 seconds.",
                            "Lower numbers mean more checks and more CPU use. 20 or lower is very aggressive.")
                    .defineInRange("daySpawnInterval", 120, 1, 72000);

            daySpawnChance = builder
                    .comment(
                            "Chance that each spawn check turns into a real wave.",
                            "0.0 = never spawn, 1.0 = every check spawns a wave.",
                            "High chance plus a low interval can flood an area quickly.")
                    .defineInRange("daySpawnChance", 0.5, 0.0, 1.0);

            maxDayZombiesPerPlayer = builder
                    .comment(
                            "Maximum zombie-class mobs (from any source, vanilla included) within spawnRange of each player before new custom waves are skipped.",
                            "Applies day and night, including hordes and blood moons, unless maxNightZombiesPerPlayer or maxBloodMoonZombiesPerPlayer sets a separate cap.",
                            "This helps stop overcrowding and keeps performance under control.",
                            "Beginner: 30-60 is usually sane. Raising this above 100 is for stronger servers.")
                    .defineInRange("maxDayZombiesPerPlayer", 50, 1, 500);

            zombiesPerSpawn = builder
                    .comment(
                            "How many mobs the mod tries to place in each successful wave.",
                            "The real number can be lower if it cannot find enough valid spawn spots.",
                            "High values feel like mini-hordes and can spike lag if many players are online.")
                    .defineInRange("zombiesPerSpawn", 2, 1, 50);

            spawnRange = builder
                    .comment(
                            "How far from each player custom spawns are allowed to appear horizontally.",
                            "Higher values spread mobs farther out and can make them feel less concentrated.",
                            "Very high values make the mod check a wider area around every player.")
                    .defineInRange("spawnRange", 30, 16, 128);

            minSpawnDistance = builder
                    .comment(
                            "Closest distance a custom spawn is allowed to appear from a player.",
                            "Raise this if mobs feel like they are popping in too close.",
                            "This must still fit inside the square made by spawnRange.",
                            "Example: range 30 supports at most about 42 blocks diagonally. A larger minimum pauses custom spawning.")
                    .defineInRange("minSpawnDistance", 12, 8, 64);

            spawnAttemptsPerZombie = builder
                    .comment(
                            "How many location tries the mod makes for each mob in a wave.",
                            "Higher values help waves fill more reliably, but they also use more CPU time.",
                            "Beginner: 5-15 is normal. Do not max this out unless spawn placement is failing badly.")
                    .defineInRange("spawnAttemptsPerZombie", 10, 1, 40);

            requireOpenSkyForOverworldSpawns = builder
                    .comment(
                            "If true, overworld custom spawns only happen where the sky is open.",
                            "Turn this off to search near the player's height for caves, interiors, and covered areas before using the surface.",
                            "Block-light protection still prevents covered spawns that are brighter than maxBlockLightForSpawning.")
                    .define("requireOpenSkyForOverworldSpawns", true);

            maxBlockLightForSpawning = builder
                    .comment(
                            "Maximum block light level that still allows custom zombie spawning.",
                            "This only affects the mod's custom spawn waves. It does not change vanilla natural spawning.",
                            "Block light means light from blocks like torches, lanterns, glowstone, campfires, and similar sources.",
                            "Light never makes custom spawns more likely. This setting can only block spawns when the area is too bright.",
                            "0 = custom waves only spawn in complete block darkness, so torches and lanterns protect lit areas. This is the default.",
                            "7 = classic hostile-mob style limit, allowing spawns in dim spots.",
                            "15 = any block light is allowed, which is almost the same as ignoring this check.",
                            "-1 = ignore block light entirely, so lit bases are not protected from custom waves.",
                            "Sunlight is ignored on purpose so daytime apocalypse spawning still works.")
                    .defineInRange("maxBlockLightForSpawning", 0, -1, 15);

            daylightSpawnStartDay = builder
                    .comment(
                            "Grace period: no custom waves in daylight, and no scheduled hordes, until the day counter (/za day) reaches this number.",
                            "Default 1 = the first day (day 0) is safe in daylight so players can gather gear; the first night is not.",
                            "0 = no grace period.",
                            "Night waves and blood moons still happen before this day. /za events start ignores it.",
                            "The horde delay still applies while enableDaytimeSpawning is false.",
                            "Use enableDaytimeSpawning = false for permanent night-only spawning.")
                    .defineInRange("daylightSpawnStartDay", 1, 0, ConfigLimits.MAX_APOCALYPSE_DAY);
            builder.pop();

            builder.comment(sectionComment(
                    "ZOMBIE VARIANTS",
                    "Controls which zombie-type mobs can appear in custom waves.",
                    "Safe beginner setup: defaults add variety without making every spawn a special mob.",
                    "If the numbers add up high, the mod normalizes them so the total chance stays safe.",
                    "In game: /za spawn variants on|off."))
                    .push("variants");
            enableZombieVariants = builder
                    .comment(
                            "Allows the mod to spawn special zombie variants instead of only normal zombies.",
                            "Variants include husks, drowned, and zombie villagers.")
                    .define("enableZombieVariants", true);

            huskChance = builder
                    .comment(
                            "Base chance for a custom spawn to become a husk before biome bonuses are added.",
                            "0.0 = never, 1.0 = always when variant spawning picks a type.")
                    .defineInRange("huskChance", 0.15, 0.0, 1.0);

            drownedChance = builder
                    .comment(
                            "Base chance for a custom spawn to become a drowned before biome bonuses are added.",
                            "0.0 = never, 1.0 = always when variant spawning picks a type.")
                    .defineInRange("drownedChance", 0.10, 0.0, 1.0);

            babyZombieChance = builder
                    .comment(
                            "Chance for a custom spawned zombie-type mob to be a baby when that mob type supports it.",
                            "Set this to 0.0 to force new zombie-class spawns to stay adults.",
                            "The 0.0 adult-only rule also catches new vanilla and modded Zombie subclasses spawned outside custom waves.",
                            "1.0 = every supported custom spawn is a baby.")
                    .defineInRange("babyZombieChance", 0.05, 0.0, 1.0);

            zombieVillagerChance = builder
                    .comment(
                            "Base chance for a custom spawn to become a zombie villager.",
                            "Any remaining chance after the variant rolls becomes a normal zombie.")
                    .defineInRange("zombieVillagerChance", 0.05, 0.0, 1.0);
            builder.pop();

            builder.comment(sectionComment(
                    "ZOMBIE BLOCK BREAKING",
                    "Optional destructive behavior for zombie-class mobs.",
                    "Safe beginner setup: leave this disabled unless your server wants base pressure.",
                    "In game: /za breaking on turns it on with your values below. /za breaking dayone also starts it today.",
                    "When enabled, zombies only try on a timer and chance roll, so this avoids every-zombie every-tick scans.",
                    "The defaults protect chests, furnaces, modded machines, light sources, tool-required blocks, and unbreakable blocks.",
                    "Use start day 0 if you want it active immediately after enabling."))
                    .push("blockbreaking");
            enableZombieBlockBreaking = builder
                    .comment(
                            "Main on/off switch for zombie block breaking.",
                            "false = zombies never break blocks from this mod.",
                            "true = zombie-class mobs can break blocks after zombieBlockBreakingStartDay if the other rules allow it.")
                    .define("enableZombieBlockBreaking", false);

            zombieBlockBreakingStartDay = builder
                    .comment(
                            "Apocalypse day when block breaking is allowed to start after the feature is enabled.",
                            "0 = active from the first day.",
                            "10 = zombies cannot break blocks until the day counter reaches 10.")
                    .defineInRange("zombieBlockBreakingStartDay", 10, 0, ConfigLimits.MAX_APOCALYPSE_DAY);

            zombieBlockBreakingDuringEvents = builder
                    .comment(
                            "If true, zombies can also break blocks during hordes and blood moons before zombieBlockBreakingStartDay.",
                            "The main switch above still has to be on. Once the start day is reached it works every night and day.",
                            "Siege nights example: turn this on and set the start day to 50. Zombies break blocks only during events,",
                            "then all the time from day 50.")
                    .define("zombieBlockBreakingDuringEvents", false);

            zombieBlockBreakingInterval = builder
                    .comment(
                            "How often each zombie can attempt block breaking.",
                            "20 ticks = 1 second.",
                            "Default 100 = each zombie checks at most once every 5 seconds.",
                            "Lower values feel more aggressive but cost more CPU on crowded servers.")
                    .defineInRange("zombieBlockBreakingInterval", 100, 20, 72000);

            zombieBlockBreakingDuration = builder
                    .comment("Continuous ticks needed after a successful attempt. 20 ticks = 1 second. 0 breaks immediately.")
                    .defineInRange("zombieBlockBreakingDuration", 0, 0, 72000);

            zombieBlockBreakingProfiles = builder
                    .comment("Break times by exact entity ID, in ticks (0 to 72000). Example: minecraft:zombie=1000,minecraft:husk=40.",
                            "Only zombies allowed by compatibility settings can use profiles. Other zombies use zombieBlockBreakingDuration.",
                            "Leave empty to use the default duration. Invalid entries are ignored. The last valid entry per ID wins.")
                    .define("zombieBlockBreakingProfiles", "");

            zombieBlockBreakingAllowedBlocks = builder
                    .comment("Comma-separated exact block IDs, for example minecraft:glass,minecraft:oak_planks.",
                            "Empty allows all otherwise eligible blocks. Other protections always apply.")
                    .define("zombieBlockBreakingAllowedBlocks", "");

            zombieBlockBreakingChance = builder
                    .comment(
                            "Chance that a scheduled block-breaking check actually tries to break a block.",
                            "0.0 = never break, 1.0 = every scheduled check tries.",
                            "Default 0.20 means 20% per scheduled check.")
                    .defineInRange("zombieBlockBreakingChance", 0.20, 0.0, 1.0);

            zombieBlockBreakingRange = builder
                    .comment(
                            "How far in front of the zombie it can look for a block to break.",
                            "1 = only the immediate wall/door in front of it.",
                            "2-4 lets it reach slightly farther but increases checks per attempt.")
                    .defineInRange("zombieBlockBreakingRange", 1, 1, 4);

            zombieBlockBreakingMaxHardness = builder
                    .comment(
                            "Maximum block hardness zombies are allowed to break.",
                            "Low values make them break soft blocks only. Higher values allow stronger building blocks.",
                            "Examples: dirt is about 0.5, glass is about 0.3, planks are about 2.0, wooden doors are about 3.0, obsidian is 50.",
                            "Unbreakable blocks are always protected.")
                    .defineInRange("zombieBlockBreakingMaxHardness", 3.0, 0.0, 50.0);

            zombieBlockBreakingDropBlocks = builder
                    .comment(
                            "Whether blocks broken by zombies should drop items.",
                            "false avoids item spam and farming exploits.",
                            "true makes broken blocks drop like normal block destruction.")
                    .define("zombieBlockBreakingDropBlocks", false);

            zombieBlockBreakingRequireTarget = builder
                    .comment(
                            "If true, zombies only break blocks while they have a valid target.",
                            "This stops random terrain griefing when zombies are wandering.")
                    .define("zombieBlockBreakingRequireTarget", true);

            zombieBlockBreakingRequireObstacle = builder
                    .comment(
                            "If true, zombies only try to break blocks when blocked or when their target is behind cover.",
                            "This helps focus breaking on walls, doors, and barriers instead of random nearby blocks.")
                    .define("zombieBlockBreakingRequireObstacle", true);

            zombieBlockBreakingRespectMobGriefing = builder
                    .comment(
                            "If true, the vanilla mobGriefing gamerule and loader mob-griefing events can stop zombie block breaking.",
                            "If false, this feature can work even when mobGriefing is false, but block protection and destroy events still apply.")
                    .define("zombieBlockBreakingRespectMobGriefing", true);

            zombieBlockBreakingAllowBlockEntities = builder
                    .comment(
                            "If true, zombies may break blocks with block entities, like chests, furnaces, and many modded machines.",
                            "Strong warning: leave this false unless you really want zombies to destroy storage or machinery.")
                    .define("zombieBlockBreakingAllowBlockEntities", false);

            zombieBlockBreakingAllowToolRequiredBlocks = builder
                    .comment(
                            "If true, zombies may break blocks that normally require the correct tool for drops.",
                            "false protects many stone, ore, metal, and stronger building blocks even if max hardness would allow them.")
                    .define("zombieBlockBreakingAllowToolRequiredBlocks", false);

            zombieBlockBreakingAllowLightBlocks = builder
                    .comment(
                            "If true, zombies may break light-emitting blocks like torches, lanterns, glowstone, and similar blocks.",
                            "false keeps light-based base protection useful when maxBlockLightForSpawning is configured.")
                    .define("zombieBlockBreakingAllowLightBlocks", false);
            builder.pop();

            builder.comment(sectionComment(
                    "ZOMBIE BLOCK PLACING",
                    "Optional siege behavior that lets zombie-class mobs place simple building blocks to reach targets.",
                    "Safe beginner setup: leave this disabled. It is separate from zombie block breaking.",
                    "In game: /za placing on turns it on with your values below. /za placing dayone also starts it today.",
                    "Placement honors mobGriefing and loader block-place events by default, so protection mods can cancel it.",
                    "Each zombie has a configurable placement limit to prevent unlimited terrain clutter.",
                    "Use start day 0 if you want it active immediately after enabling."))
                    .push("blockplacing");
            enableZombieBlockPlacing = builder
                    .comment(
                            "Main on/off switch for zombie block placing.",
                            "false = zombies never place blocks from this mod.",
                            "true = zombie-class mobs can place blocks after zombieBlockPlacingStartDay if the other rules allow it.")
                    .define("enableZombieBlockPlacing", false);

            zombieBlockPlacingStartDay = builder
                    .comment(
                            "Apocalypse day when block placing is allowed to start after the feature is enabled.",
                            "0 = active from the first day.",
                            "15 = zombies cannot place blocks until the day counter reaches 15.")
                    .defineInRange("zombieBlockPlacingStartDay", 15, 0, ConfigLimits.MAX_APOCALYPSE_DAY);

            zombieBlockPlacingDuringEvents = builder
                    .comment(
                            "If true, zombies can also place blocks during hordes and blood moons before zombieBlockPlacingStartDay.",
                            "The main switch above still has to be on. Once the start day is reached it works every night and day.",
                            "Siege nights example: turn this on and set the start day to 50. Zombies place blocks only during events,",
                            "then all the time from day 50.")
                    .define("zombieBlockPlacingDuringEvents", false);

            zombieBlockPlacingInterval = builder
                    .comment(
                            "How often each zombie can attempt block placing.",
                            "20 ticks = 1 second.",
                            "Default 100 = each zombie checks at most once every 5 seconds.",
                            "Lower values feel more aggressive but cost more CPU on crowded servers.")
                    .defineInRange("zombieBlockPlacingInterval", 100, 20, 72000);

            zombieBlockPlacingChance = builder
                    .comment(
                            "Chance that a scheduled block-placing check actually tries to place a block.",
                            "0.0 = never place, 1.0 = every scheduled check tries.",
                            "Default 0.15 means 15% per scheduled check.")
                    .defineInRange("zombieBlockPlacingChance", 0.15, 0.0, 1.0);

            zombieBlockPlacingBlock = builder
                    .comment(
                            "Block zombies place, written as a namespaced block ID.",
                            "Examples: minecraft:cobblestone, minecraft:dirt, minecraft:oak_planks.",
                            "Air, falling blocks, block-entity blocks, unbreakable blocks, fluids, and non-solid blocks are rejected for safety.",
                            "Invalid IDs pause block placing and produce one clear server warning.")
                    .define("zombieBlockPlacingBlock", "minecraft:cobblestone");

            zombieBlockPlacingMaxPerZombie = builder
                    .comment(
                            "Maximum number of blocks one zombie may place during its lifetime.",
                            "0 = unlimited. Use unlimited only if terrain clutter is intentional.",
                            "Default 8 limits griefing even when many placement attempts succeed.")
                    .defineInRange("zombieBlockPlacingMaxPerZombie", 8, 0, 256);

            zombieBlockPlacingMaxTargetDistance = builder
                    .comment(
                            "Farthest target distance where a zombie may place blocks.",
                            "This stops distant targets from causing unnecessary building.",
                            "Default 32 blocks is close enough for active pursuit without broad terrain changes.")
                    .defineInRange("zombieBlockPlacingMaxTargetDistance", 32, 4, 128);

            zombieBlockPlacingRequireTarget = builder
                    .comment(
                            "If true, zombies only place blocks while pursuing a valid living target.",
                            "Creative and spectator players do not count as valid targets.",
                            "Leave this true to prevent wandering zombies from building randomly.")
                    .define("zombieBlockPlacingRequireTarget", true);

            zombieBlockPlacingRequireObstacle = builder
                    .comment(
                            "If true, zombies only place when blocked, when the target is above/behind cover, or when bridging a gap.",
                            "If false, zombies may place valid step blocks while pursuing a target even on open terrain.")
                    .define("zombieBlockPlacingRequireObstacle", true);

            zombieBlockPlacingRespectMobGriefing = builder
                    .comment(
                            "If true, the vanilla mobGriefing gamerule and loader mob-griefing events can stop block placing.",
                            "Block-place events are always fired so claim and protection mods can cancel placement.",
                            "Set false only if you intentionally want this feature to ignore the mobGriefing gamerule.")
                    .define("zombieBlockPlacingRespectMobGriefing", true);

            zombieBlockPlacingAllowBridges = builder
                    .comment(
                            "Allows zombies to fill a one-block-deep gap directly in front of them.",
                            "The new block must attach to solid ground behind it, so zombies cannot build floating bridges.")
                    .define("zombieBlockPlacingAllowBridges", true);

            zombieBlockPlacingAllowSteps = builder
                    .comment(
                            "Allows zombies to place a one-block step directly in front of them.",
                            "Steps require solid support below and enough empty space for entities.")
                    .define("zombieBlockPlacingAllowSteps", true);

            zombieBlockPlacingReplaceFluids = builder
                    .comment(
                            "Allows placement to replace water or other replaceable fluid blocks.",
                            "false protects water builds and prevents zombies from filling fluids.",
                            "This never replaces solid blocks.")
                    .define("zombieBlockPlacingReplaceFluids", false);

            zombieBlockPlacingReplaceReplaceableBlocks = builder
                    .comment(
                            "Allows placement to replace non-fluid replaceable blocks such as grass, flowers, or snow layers.",
                            "false means zombies only place into air, plus fluids when zombieBlockPlacingReplaceFluids is enabled.",
                            "Block entities and solid blocks are always protected.")
                    .define("zombieBlockPlacingReplaceReplaceableBlocks", false);
            builder.pop();

            builder.comment(sectionComment(
                    "ZOMBIE TOWERING",
                    "Optional World War Z-style swarm movement that lets zombie-class mobs form real moving stacks.",
                    "Safe beginner setup: leave this disabled. It never places or breaks blocks.",
                    "Towering requires a valid target and a nearby crowd, and is day-gated to prevent early-world pressure.",
                    "Normal ground combat and ordinary player jumps do not trigger a tower with the default obstacle rule.",
                    "In game: /za towering on turns it on with your values below. /za towering dayone also starts it today.",
                    "Checks are staggered by entity ID so large hordes do not all scan on the same tick."))
                    .push("towering");
            enableZombieTowering = builder
                    .comment(
                            "Main on/off switch for zombie towering.",
                            "false = zombies never form passenger stacks from this mod.",
                            "true = recognized Zombie subclasses can form moving stacks after zombieToweringStartDay.")
                    .define("enableZombieTowering", false);

            zombieToweringStartDay = builder
                    .comment(
                            "Apocalypse day when towering is allowed to start after the feature is enabled.",
                            "0 = active from the first day.",
                            "20 = zombies cannot tower until the day counter reaches 20.")
                    .defineInRange("zombieToweringStartDay", 20, 0, ConfigLimits.MAX_APOCALYPSE_DAY);

            zombieToweringDuringEvents = builder
                    .comment(
                            "If true, zombies can also tower during hordes and blood moons before zombieToweringStartDay.",
                            "The main switch above still has to be on. Once the start day is reached it works every night and day.",
                            "Siege nights example: turn this on and set the start day to 50. Zombies tower only during events,",
                            "then all the time from day 50.")
                    .define("zombieToweringDuringEvents", false);

            zombieToweringStanding = builder
                    .comment(
                            "How tower zombies look. false (default) = each zombie rides the one below and is drawn sitting;",
                            "towers move smoothly. true = they stand on each other's heads instead.",
                            "Standing towers can look slightly wobbly while they move, because the game sends mob",
                            "positions to players a few times a second. Still towers look solid either way.",
                            "Changing this takes existing towers apart; they re-form in the new pose.",
                            "Command: /za towering pose sit|stand")
                    .define("zombieToweringStanding", false);

            zombieToweringInterval = builder
                    .comment(
                            "How often each zombie can check for a towering opportunity.",
                            "20 ticks = 1 second. Checks are spread across ticks using the entity ID.",
                            "Lower values react faster but increase nearby-entity scans in crowded areas.")
                    .defineInRange("zombieToweringInterval", 20, 1, 72000);

            zombieToweringChance = builder
                    .comment(
                            "Chance that a scheduled towering check continues to the nearby-crowd scan.",
                            "0.0 = never tower, 1.0 = every eligible scheduled check tries.",
                            "The chance roll happens before the entity scan to keep failed attempts cheap.")
                    .defineInRange("zombieToweringChance", 0.45, 0.0, 1.0);

            zombieToweringMaxTargetDistance = builder
                    .comment(
                            "Farthest target distance where towering is allowed.",
                            "This prevents a distant or unloaded fight from making nearby zombies pile up.")
                    .defineInRange("zombieToweringMaxTargetDistance", 32, 4, 128);

            zombieToweringMinNearbyZombies = builder
                    .comment(
                            "Minimum number of other nearby Zombie subclasses required before a stack can form.",
                            "Default 2 means towering needs a crowd of at least three including the climbing zombie.")
                    .defineInRange("zombieToweringMinNearbyZombies", 2, 1, 16);

            zombieToweringCrowdRadius = builder
                    .comment(
                            "Horizontal radius used to find nearby zombie-class mobs.",
                            "Keep this small because every eligible attempt performs one bounded entity lookup.")
                    .defineInRange("zombieToweringCrowdRadius", 2.25, 0.75, 6.0);

            zombieToweringMaxStackSize = builder
                    .comment(
                            "Maximum number of zombies allowed in one vertical stack, including the bottom zombie.",
                            "Default 0 means no configured zombie-count limit; dynamic target height stops normal towers.",
                            "1 prevents a stack from forming. Values 2 and higher set an exact per-tower cap.",
                            "Unlimited mode still needs enough zombies, a useful raised target, and collision-free rider space.")
                    .defineInRange("zombieToweringMaxStackSize", 0, 0, ConfigLimits.MAX_TOWER_STACK_SIZE);

            zombieToweringMaxTowersPerPlayer = builder
                    .comment(
                            "Maximum number of separate zombie towers that may target one player at the same time.",
                            "Default 3 allows pressure from several directions without turning every crowd into a tower.",
                            "0 = unlimited. Lowering this live releases extra loaded towers cleanly.")
                    .defineInRange("zombieToweringMaxTowersPerPlayer", 3, 0, ConfigLimits.MAX_TOWERS_PER_PLAYER);

            zombieToweringDynamicHeightEnabled = builder
                    .comment(
                            "Smart height limit for normal zombie towers.",
                            "true = grow only through the target's block Y level plus zombieToweringTargetHeightOffset.",
                            "false = use zombieToweringMaxHeightAboveTarget instead.",
                            "Default true keeps stacks useful without letting them grow above a grounded player.")
                    .define("zombieToweringDynamicHeightEnabled", true);

            zombieToweringTargetHeightOffset = builder
                    .comment(
                            "Extra block levels allowed above the target while dynamic height is enabled.",
                            "Default 1 means the top zombie may occupy the block level at player Y + 1.",
                            "This uses block Y levels, so normal passenger spacing does not stop one level too early.")
                    .defineInRange("zombieToweringTargetHeightOffset", 1, 0,
                            ConfigLimits.MAX_TOWER_HEIGHT_OFFSET);

            zombieToweringSmartDismountEnabled = builder
                    .comment(
                            "Let towers return to normal zombies when stacking is no longer useful.",
                            "When a target stays on reachable ground, riders move one at a time to nearby safe floor positions.",
                            "The short stability delay prevents a single jump or pathfinding hiccup from collapsing the tower.",
                            "Blocked or unsafe dismount positions are rejected instead of putting zombies inside the floor.",
                            "Disable this only for intentionally permanent or unlimited towers.",
                            "While zombieToweringRequireObstacle is false, towers may form on open ground, so they are not taken apart for it.")
                    .define("zombieToweringSmartDismountEnabled", true);

            zombieToweringJumpingEnabled = builder
                    .comment(
                            "Controls whether the top zombie can jump off a tall-enough tower toward its target.",
                            "Default false keeps normal towers stable and lets smart dismounting handle grounded targets.",
                            "When enabled, inherited hit/knockback velocity is discarded so riders cannot be launched.")
                    .define("zombieToweringJumpingEnabled", false);

            zombieToweringJumpCooldownTicks = builder
                    .comment(
                            "Minimum delay between changes to the same tower: growth, safe dismounts, and jump attacks.",
                            "Default 10 ticks makes stacks build and separate gradually instead of snapping together.",
                            "20 ticks = 1 second. Lower values react faster; higher values look calmer and cost less CPU.",
                            "The config key keeps its old jumpCooldown name so existing server configs remain compatible.")
                    .defineInRange("zombieToweringJumpCooldownTicks", 10, 1, 1200);

            zombieToweringDismountDistance = builder
                    .comment(
                            "Horizontal distance from the target where a high-enough stacked zombie jumps off to attack.",
                            "Only used when zombieToweringJumpingEnabled is true.",
                            "Default 2.75 blocks lets the upper zombie clear a wall edge without launching from far away.")
                    .defineInRange("zombieToweringDismountDistance", 2.75, 1.0, 8.0);

            zombieToweringVerticalBoost = builder
                    .comment(
                            "Upward velocity used when the upper zombie jumps off its stack toward the target.",
                            "Only used when zombieToweringJumpingEnabled is true.",
                            "Default 0.48 clears a normal block edge without acting like flight.")
                    .defineInRange("zombieToweringVerticalBoost", 0.48, 0.1, 1.0);

            zombieToweringForwardBoost = builder
                    .comment(
                            "Horizontal velocity toward the target when a stacked zombie jumps off.",
                            "Only used when zombieToweringJumpingEnabled is true.",
                            "The result is capped so repeated attempts cannot create runaway horizontal speed.")
                    .defineInRange("zombieToweringForwardBoost", 0.18, 0.0, 0.6);

            zombieToweringMaxHeightAboveTarget = builder
                    .comment(
                            "Fallback height above the target when dynamic height is disabled.",
                            "0 = no configured height cap. Values 1 and higher set the maximum blocks above the target.",
                            "Use 0 with max stack size 0 only when intentionally allowing unrestricted towers.")
                    .defineInRange("zombieToweringMaxHeightAboveTarget", 8, 0,
                            ConfigLimits.MAX_TOWER_HEIGHT_LIMIT);

            zombieToweringRequireObstacle = builder
                    .comment(
                            "If true, towering only starts for a meaningfully raised target or a genuinely blocked route.",
                            "Ordinary ground combat, crowd collisions, and normal player jumps are ignored.",
                            "Leave this true for smooth gameplay. false allows towers to form anywhere, including flat ground.")
                    .define("zombieToweringRequireObstacle", true);
            builder.pop();

            builder.comment(sectionComment(
                    "HORDE EVENTS",
                    "Scheduled high-pressure events that temporarily increase custom spawning.",
                    "Safe beginner setup: keep interval and duration at defaults until you know your server can handle more.",
                    "In game: /za events on turns scheduled hordes on and keeps every value below as you set it.",
                    "Performance warning: hordeZombiesPerSpawn, hordeSpawnMultiplier, and eventSpawnInterval are the big lag knobs.",
                    "Hardcore setup: increase one setting at a time, not all at once."))
                    .push("horde");
            enableHordeEvents = builder
                    .comment(
                            "Enables scheduled horde days that can trigger large pressure spikes.",
                            "Admins can still use horde commands even if this automatic system is disabled.",
                            "Hordes require the main custom spawning switch because they strengthen custom waves.")
                    .define("enableHordeEvents", true);

            hordeIntervalDays = builder
                    .comment(
                            "How often the mod reaches a scheduled horde day.",
                            "Example: 5 means every 5th day is checked for a horde.")
                    .defineInRange("hordeIntervalDays", 5, 1, ConfigLimits.MAX_APOCALYPSE_DAY);

            hordeStartChance = builder
                    .comment(
                            "Chance that a scheduled horde day actually starts a horde.",
                            "It is rolled at dusk, or at dawn when hordeStartsAtDusk is false.",
                            "0.0 = scheduled days never trigger, 1.0 = every scheduled day triggers.")
                    .defineInRange("hordeStartChance", 0.5, 0.0, 1.0);

            hordeStartsAtDusk = builder
                    .comment(
                            "true (default) = scheduled hordes roll their start chance at dusk (around 18:00 in-game),",
                            "so the horde hits just as night begins. false = they roll at dawn instead.",
                            "This also allows scheduled hordes while enableDaytimeSpawning is false, since the",
                            "horde begins at nightfall rather than during the day. daylightSpawnStartDay still delays scheduled hordes.",
                            "Manual horde commands are unaffected and still follow the normal daytime rules.")
                    .define("hordeStartsAtDusk", true);

            hordeDurationMinutes = builder
                    .comment(
                            "How long a horde lasts, in minutes of play (1200 game ticks each).",
                            "Default 10 lasts from dusk to about dawn when hordes start at dusk.",
                            "Longer hordes keep the stronger event settings active for more time.")
                    .defineInRange("hordeDurationMinutes", 10, 1, 10080);

            hordeSpawnMultiplier = builder
                    .comment(
                            "Extra spawn chance multiplier used while a horde is active.",
                            "1.0 = no extra boost, 3.0 = three times the normal chance.",
                            "High values can overwhelm players and servers very fast.")
                    .defineInRange("hordeSpawnMultiplier", 3.0, 1.0, 20.0);

            hordeZombiesPerSpawn = builder
                    .comment(
                            "How many mobs each custom wave tries to spawn during a horde.",
                            "This overrides the normal wave size while the event is active.",
                            "Do not raise this too high unless the server is strong and the pack is meant to be brutal.")
                    .defineInRange("hordeZombiesPerSpawn", 5, 1, 100);

            eventSpawnInterval = builder
                    .comment(
                            "Spawn check interval used during hordes and blood moons.",
                            "Lower values mean more frequent checks. 20 ticks = 1 second.",
                            "Performance warning: this runs for every eligible player during events.",
                            "Keep this at or below daySpawnInterval, or events check for waves less often than normal play.")
                    .defineInRange("eventSpawnInterval", 20, 1, 200);

            enableEventNotifications = builder
                    .comment(
                            "Shows on-screen title popups when major events start or end.",
                            "This includes horde and blood moon announcements.")
                    .define("enableEventNotifications", true);

            enableDayCounterAnnouncements = builder
                    .comment(
                            "Shows the current day on screen each morning as a title popup.",
                            "Useful as a visible day counter for players without checking commands.")
                    .define("enableDayCounterAnnouncements", true);
            builder.pop();

            builder.comment(sectionComment(
                    "BLOOD MOON EVENTS",
                    "Random night events that raise zombie pressure until dawn.",
                    "Blood moon settings stack with other spawn systems, so small changes can hit hard.",
                    "Safe beginner setup: keep chance low and avoid huge multipliers.",
                    "In game: /za bloodmoon on turns random blood moons on and keeps every value below as you set it.",
                    "/za bloodmoon startday <day> keeps early nights free of random blood moons.",
                    "/za spawn bloodmoonmax <0-500> gives blood moons their own nearby zombie cap."))
                    .push("bloodmoon");
            enableBloodMoon = builder
                    .comment(
                            "Enables random blood moon nights from bloodMoonStartDay on.",
                            "Admins can still force a blood moon with the command even if this is off.",
                            "Blood moons require the main custom spawning switch because they strengthen custom waves.")
                    .define("enableBloodMoon", true);

            bloodMoonChance = builder
                    .comment(
                            "Chance each night (from bloodMoonStartDay on) becomes a blood moon.",
                            "0.0 = never, 1.0 = every night.")
                    .defineInRange("bloodMoonChance", 0.15, 0.0, 1.0);

            bloodMoonStartDay = builder
                    .comment(
                            "First day (the day counter, /za day) that can roll a random blood moon.",
                            "0 = blood moons can happen from the first night.",
                            "Example: 10 keeps the first ten nights free of random blood moons.",
                            "/za bloodmoon start still works on any day.")
                    .defineInRange("bloodMoonStartDay", 0, 0, ConfigLimits.MAX_APOCALYPSE_DAY);

            bloodMoonSpawnMultiplier = builder
                    .comment(
                            "Extra spawn chance multiplier used during a blood moon.",
                            "1.0 = no extra boost, 5.0 = five times the normal chance.",
                            "High values can turn one night into a server-wide stress test.")
                    .defineInRange("bloodMoonSpawnMultiplier", 5.0, 1.0, 50.0);

            bloodMoonZombiesPerSpawn = builder
                    .comment(
                            "How many mobs each custom wave tries to spawn during a blood moon.",
                            "This overrides the normal wave size while the blood moon is active.",
                            "Raise slowly if you want harder nights without runaway mob counts.")
                    .defineInRange("bloodMoonZombiesPerSpawn", 4, 1, 100);

            maxBloodMoonZombiesPerPlayer = builder
                    .comment(
                            "Separate nearby zombie cap while a blood moon is active. It can be higher or lower than the other caps.",
                            "0 = blood moons use the night cap (maxNightZombiesPerPlayer), or maxDayZombiesPerPlayer when no night cap is set.",
                            "Example: 100 lets blood moons get much busier than normal nights.",
                            "It counts the same way as the day cap. Only custom waves stop at the cap; vanilla spawning is not affected.")
                    .defineInRange("maxBloodMoonZombiesPerPlayer", 0, 0, 500);
            builder.pop();

            builder.comment(sectionComment(
                    "DAY-BASED DIFFICULTY SCALING",
                    "Makes the apocalypse get harder as the world day counter rises.",
                    "Safe beginner setup: keep scalingStartDay above 0 so new worlds get a short grace period.",
                    "In game: /za scaling on turns scaling on and keeps every value below as you set it.",
                    "/za scaling endless <percent> keeps strength rising slowly after maxScalingDay, with no end.",
                    "Hardcore setup: lower scalingStartDay or maxScalingDay, but test before combining with strong hordes."))
                    .push("scaling");
            enableDifficultyScaling = builder
                    .comment(
                            "Enables day-based scaling so zombies get tougher as the world gets older.",
                            "This affects the legacy stat and gear progression system.")
                    .define("enableDifficultyScaling", true);

            scalingStartDay = builder
                    .comment(
                            "The first day where scaling starts to increase.",
                            "Before this day, the scaling factor stays at 0%.")
                    .defineInRange("scalingStartDay", 3, 0, ConfigLimits.MAX_APOCALYPSE_DAY);

            maxScalingDay = builder
                    .comment(
                            "The day where scaling reaches full strength.",
                            "After this day, strength stays at 100% unless endlessScalingPercentPerDay is above 0.")
                    .defineInRange("maxScalingDay", 50, 1, ConfigLimits.MAX_APOCALYPSE_DAY);

            scalingStepDays = builder
                    .comment(
                            "0 = strength climbs a little every day.",
                            "Above 0 = strength only rises once every this many days, on the morning after each step.",
                            "Example: 10 makes zombies jump in strength on days 11, 21, 31 and so on.",
                            "Set it to the same value as hordeIntervalDays so each jump lands the morning after a scheduled horde.")
                    .defineInRange("scalingStepDays", 0, 0, ConfigLimits.MAX_APOCALYPSE_DAY);

            maxExtraZombiesPerWave = builder
                    .comment(
                            "Extra zombies added to every custom wave at 100% scaling, including horde and blood moon waves.",
                            "It grows with the scaling strength, so 4 means +2 at 50% and +4 at full strength.",
                            "With endless scaling it keeps growing past full strength (+8 at 200%), up to +100.",
                            "0 = scaling never changes wave size. The nearby zombie cap (day, night, or blood moon) still caps the total around each player.")
                    .defineInRange("maxExtraZombiesPerWave", 0, 0, 50);

            endlessScalingPercentPerDay = builder
                    .comment(
                            "Endless scaling: after maxScalingDay, strength keeps rising by this percent every day, forever.",
                            "0 = strength stops at 100% on maxScalingDay (default).",
                            "Example: 1.0 with maxScalingDay 100 gives 150% on day 150 and 200% on day 200.",
                            "Above 100%, health, speed, the attribute scale settings, and maxExtraZombiesPerWave keep growing.",
                            "Armor and weapon chances and gear tiers stay at their full-strength values.",
                            "Speed rises too, so keep this low; 0.5 to 2 is a slow, steady climb. scalingStepDays still applies.")
                    .defineInRange("endlessScalingPercentPerDay", 0.0, 0.0, 100.0);

            maxSpeedBoost = builder
                    .comment(
                            "Maximum extra movement speed from the legacy scaling system at 100% scaling.",
                            "0.2 means up to 20% more movement speed.",
                            "Be careful: speed changes are very noticeable in combat.")
                    .defineInRange("maxSpeedBoost", 0.2, 0.0, 1.0);

            maxHealthBoost = builder
                    .comment(
                            "Maximum extra health added by the legacy scaling system at 100% scaling.",
                            "10 means up to 10 extra health points, which equals 5 extra hearts.")
                    .defineInRange("maxHealthBoost", 10, 0, 40);

            maxArmorChance = builder
                    .comment(
                            "Chance a scaled zombie gets armor at 100% scaling.",
                            "0.0 = never, 1.0 = always.",
                            "Which armor it gets comes from tier1Gear to tier4Gear below.")
                    .defineInRange("maxArmorChance", 0.3, 0.0, 1.0);

            maxWeaponChance = builder
                    .comment(
                            "Chance a scaled zombie gets a weapon at 100% scaling.",
                            "0.0 = never, 1.0 = always.",
                            "Which weapon it gets comes from tier1Gear to tier4Gear below.")
                    .defineInRange("maxWeaponChance", 0.2, 0.0, 1.0);

            gearDropChance = builder
                    .comment(
                            "Chance each armor piece or weapon the addon gives a zombie drops when a player kills it.",
                            "0.085 = the vanilla mob default (8.5%), 0.0 = never, 1.0 = always.",
                            "Dropped gear comes off worn, like other mob gear. Gear zombies pick up themselves is not affected.",
                            "Command: /za gear dropchance <0.0-1.0>")
                    .defineInRange("gearDropChance", ZombieGear.DEFAULT_DROP_CHANCE, 0.0, 1.0);

            tier1Gear = builder
                    .comment(
                            "Armor and weapons scaled zombies can get from tier 1, the most common tier on early days.",
                            "Later days shift the odds toward tiers 3 and 4. /za gear shows today's odds.",
                            "Comma-separated item IDs from any mod. The slot is detected automatically:",
                            "helmets go on the head, boots on the feet, and swords or other items in the main hand.",
                            "List an item twice to make it twice as likely. Shields and offhand items are skipped.",
                            "Items from mods that are not installed are skipped, so one list can work across modpacks.",
                            "If a tier has no item for a slot, zombies rolling that tier leave the slot empty.",
                            "Leave a tier blank to use its vanilla gear. Blank tier 1 = leather armor and a wooden sword.",
                            "Easiest setup: hold an item in game and run /za gear add <tier>. /za gear preview <tier> shows the result.",
                            "Zombies can still spawn with vanilla's own random armor. /za compatibility equipment off",
                            "lets the addon's gear replace it when both use the same slot.")
                    .define("tier1Gear", ZombieGear.DEFAULT_TIER_1);

            tier2Gear = builder
                    .comment(
                            "Gear for tier 2. Same format as tier1Gear.",
                            "Blank = chainmail armor and a stone sword.")
                    .define("tier2Gear", ZombieGear.DEFAULT_TIER_2);

            tier3Gear = builder
                    .comment(
                            "Gear for tier 3. Same format as tier1Gear.",
                            "Blank = iron armor and an iron sword.")
                    .define("tier3Gear", ZombieGear.DEFAULT_TIER_3);

            tier4Gear = builder
                    .comment(
                            "Gear for tier 4, the rarest tier. It becomes more common as scaling reaches full strength.",
                            "Same format as tier1Gear. Blank = diamond armor and a diamond sword.")
                    .define("tier4Gear", ZombieGear.DEFAULT_TIER_4);
            builder.pop();

            builder.comment(sectionComment(
                    "ADVANCED ATTRIBUTE SYSTEM",
                    "Deep stat tuning for zombie-class mobs when they enter the world.",
                    "Beginner advice: leave this on with default numbers unless you are building a custom difficulty profile.",
                    "In game: /za attributes on turns the attribute system on and keeps every value below as you set it.",
                    "Hardcore setup: use small multiplier changes first. 1.20 is already 20% stronger.",
                    "Warning: extreme health, speed, follow range, or knockback values can feel broken or hurt performance."))
                    .push("attributes");
            enableAttributeModifiers = builder
                    .comment(
                            "Main switch for the advanced attribute system.",
                            "Applies to zombie-class mobs when they enter the world: zombies, husks, drowned, and zombie villagers.")
                    .define("enableAttributeModifiers", true);

            scaleAttributesWithDifficulty = builder
                    .comment(
                            "Makes the attribute scaling values below grow over time with the day-based difficulty factor.",
                            "The factor goes from 0.0 to 1.0 between scalingStartDay and maxScalingDay.")
                    .define("scaleAttributesWithDifficulty", true);

            enableVariantAttributeProfiles = builder
                    .comment(
                            "Lets each zombie type have its own stat profile on top of the base values.",
                            "Profiles exist for zombie, husk, drowned, and zombie villager.")
                    .define("enableVariantAttributeProfiles", true);

            enableBiomeDimensionAttributeMultipliers = builder
                    .comment(
                            "Lets biomes and dimensions further modify zombie stats.",
                            "Biome contexts: desert, water, mushroom. Dimension contexts: nether, end.",
                            "If more than one context matches, their multipliers stack together.")
                    .define("enableBiomeDimensionAttributeMultipliers", true);

            builder.comment(sectionComment(
                    "BASE ATTRIBUTE PROFILE",
                    "Global stat layer applied to all zombie-class mobs.",
                    "This is the easiest place to make every zombie a little stronger or weaker.",
                    "Safe beginner setup: keep multipliers at 1.0 and bonuses at 0.0."))
                    .push("base");
            baseHealthMultiplier = builder
                    .comment(
                            "Base max health multiplier for zombie-class mobs.",
                            "1.0 = vanilla-style value, 1.5 = 50% more health.",
                            "Typical vanilla zombie max health is 20.0.")
                    .defineInRange("baseHealthMultiplier", 1.0, 0.0, 10.0);

            baseHealthBonus = builder
                    .comment(
                            "Flat max health bonus added after the health multiplier.",
                            "0.0 = no extra health. Negative values reduce health.",
                            "Typical vanilla zombie max health is 20.0.")
                    .defineInRange("baseHealthBonus", 0.0, -200.0, 200.0);

            baseAttackMultiplier = builder
                    .comment(
                            "Base attack damage multiplier for zombie-class mobs.",
                            "1.0 = vanilla-style value, 1.25 = 25% more damage.",
                            "Typical vanilla zombie attack damage is 3.0.",
                            "Final damage can still vary with vanilla difficulty and effects.")
                    .defineInRange("baseAttackMultiplier", 1.0, 0.0, 10.0);

            baseAttackBonus = builder
                    .comment(
                            "Flat attack damage bonus added after the attack multiplier.",
                            "0.0 = no extra damage. Negative values reduce damage.",
                            "Typical vanilla zombie attack damage is 3.0.")
                    .defineInRange("baseAttackBonus", 0.0, -50.0, 50.0);

            baseSpeedMultiplier = builder
                    .comment(
                            "Base movement speed multiplier for zombie-class mobs.",
                            "1.0 = vanilla-style value, 1.2 = 20% faster.",
                            "Typical vanilla zombie movement speed is about 0.23.")
                    .defineInRange("baseSpeedMultiplier", 1.0, 0.0, 10.0);

            baseSpeedBonus = builder
                    .comment(
                            "Flat movement speed bonus added after the speed multiplier.",
                            "0.0 = no extra speed. Negative values reduce speed.",
                            "Typical vanilla zombie movement speed is about 0.23.")
                    .defineInRange("baseSpeedBonus", 0.0, -1.0, 1.0);

            baseArmorMultiplier = builder
                    .comment(
                            "Base armor multiplier for zombie-class mobs.",
                            "1.0 = vanilla-style value, 2.0 = double armor.",
                            "Typical vanilla zombie armor is 2.0.")
                    .defineInRange("baseArmorMultiplier", 1.0, 0.0, 10.0);

            baseArmorBonus = builder
                    .comment(
                            "Flat armor bonus added after the armor multiplier.",
                            "0.0 = no extra armor. Negative values reduce armor.",
                            "Typical vanilla zombie armor is 2.0.")
                    .defineInRange("baseArmorBonus", 0.0, -30.0, 30.0);

            baseFollowRangeMultiplier = builder
                    .comment(
                            "Base follow range multiplier for zombie-class mobs.",
                            "Higher values let mobs notice players from farther away.",
                            "Typical vanilla zombie follow range is 35.0.")
                    .defineInRange("baseFollowRangeMultiplier", 1.0, 0.0, 10.0);

            baseFollowRangeBonus = builder
                    .comment(
                            "Flat follow range bonus added after the follow range multiplier.",
                            "0.0 = no extra range. Negative values reduce the range.",
                            "Typical vanilla zombie follow range is 35.0.")
                    .defineInRange("baseFollowRangeBonus", 0.0, -100.0, 100.0);

            baseKnockbackResistanceMultiplier = builder
                    .comment(
                            "Base knockback resistance multiplier for zombie-class mobs.",
                            "Higher values make mobs harder to knock back.",
                            "Typical vanilla zombie knockback resistance is 0.0.")
                    .defineInRange("baseKnockbackResistanceMultiplier", 1.0, 0.0, 10.0);

            baseKnockbackResistanceBonus = builder
                    .comment(
                            "Flat knockback resistance bonus added after the multiplier.",
                            "0.0 = no extra resistance. Negative values reduce resistance.",
                            "Useful values are usually between 0.0 and 1.0.")
                    .defineInRange("baseKnockbackResistanceBonus", 0.0, -1.0, 1.0);
            builder.pop();

            builder.comment(sectionComment(
                    "ATTRIBUTE SCALING PROFILE",
                    "Extra stat growth added over time when scaleAttributesWithDifficulty is enabled.",
                    "These values are multiplied by the day-based difficulty factor.",
                    "Beginner advice: start with health or attack only. Avoid stacking speed boosts everywhere."))
                    .push("scaling");
            maxHealthScaleMultiplier = builder
                    .comment(
                            "Extra health multiplier added by the advanced attribute system at 100% difficulty.",
                            "0.0 = no extra scaling. 1.0 = up to 100% more health at full scaling.")
                    .defineInRange("maxHealthScaleMultiplier", 0.0, 0.0, 10.0);

            maxHealthScaleBonus = builder
                    .comment(
                            "Extra flat health bonus added by the advanced attribute system at 100% difficulty.",
                            "The full value is only reached when the difficulty factor reaches 1.0.")
                    .defineInRange("maxHealthScaleBonus", 0.0, -200.0, 200.0);

            maxAttackScaleMultiplier = builder
                    .comment(
                            "Extra attack damage multiplier added at 100% difficulty.",
                            "0.0 = no extra scaling. 1.0 = up to 100% more damage at full scaling.")
                    .defineInRange("maxAttackScaleMultiplier", 0.0, 0.0, 10.0);

            maxAttackScaleBonus = builder
                    .comment(
                            "Extra flat attack damage bonus added at 100% difficulty.",
                            "The full value is only reached when the difficulty factor reaches 1.0.")
                    .defineInRange("maxAttackScaleBonus", 0.0, -50.0, 50.0);

            maxSpeedScaleMultiplier = builder
                    .comment(
                            "Extra movement speed multiplier added at 100% difficulty.",
                            "0.0 = no extra scaling. 0.2 = up to 20% faster at full scaling.")
                    .defineInRange("maxSpeedScaleMultiplier", 0.0, 0.0, 10.0);

            maxSpeedScaleBonus = builder
                    .comment(
                            "Extra flat movement speed bonus added at 100% difficulty.",
                            "The full value is only reached when the difficulty factor reaches 1.0.")
                    .defineInRange("maxSpeedScaleBonus", 0.0, -1.0, 1.0);

            maxArmorScaleMultiplier = builder
                    .comment(
                            "Extra armor multiplier added at 100% difficulty.",
                            "0.0 = no extra scaling. 1.0 = up to 100% more armor at full scaling.")
                    .defineInRange("maxArmorScaleMultiplier", 0.0, 0.0, 10.0);

            maxArmorScaleBonus = builder
                    .comment(
                            "Extra flat armor bonus added at 100% difficulty.",
                            "The full value is only reached when the difficulty factor reaches 1.0.")
                    .defineInRange("maxArmorScaleBonus", 0.0, -30.0, 30.0);

            maxFollowRangeScaleMultiplier = builder
                    .comment(
                            "Extra follow range multiplier added at 100% difficulty.",
                            "Higher values let late-game mobs notice players from farther away.")
                    .defineInRange("maxFollowRangeScaleMultiplier", 0.0, 0.0, 10.0);

            maxFollowRangeScaleBonus = builder
                    .comment(
                            "Extra flat follow range bonus added at 100% difficulty.",
                            "The full value is only reached when the difficulty factor reaches 1.0.")
                    .defineInRange("maxFollowRangeScaleBonus", 0.0, -100.0, 100.0);

            maxKnockbackResistanceScaleMultiplier = builder
                    .comment(
                            "Extra knockback resistance multiplier added at 100% difficulty.",
                            "Higher values make late-game mobs harder to knock back.")
                    .defineInRange("maxKnockbackResistanceScaleMultiplier", 0.0, 0.0, 10.0);

            maxKnockbackResistanceScaleBonus = builder
                    .comment(
                            "Extra flat knockback resistance bonus added at 100% difficulty.",
                            "Useful values are usually between 0.0 and 1.0.")
                    .defineInRange("maxKnockbackResistanceScaleBonus", 0.0, -1.0, 1.0);
            builder.pop();

            builder.comment(sectionComment(
                    "VARIANT ATTRIBUTE PROFILES",
                    "Per-mob stat layers for zombies, husks, drowned, and zombie villagers.",
                    "Use this when you want one variant to feel different from the others."))
                    .push("variants");

            builder.comment(subsectionComment(
                    "Normal zombie stat overrides.",
                    "Good beginner use: keep normal zombies close to vanilla and make special variants scarier."))
                    .push("zombie");
            zombieHealthMultiplier = builder
                    .comment(
                            "Normal zombie health multiplier.",
                            "1.0 = no change. This stacks on top of attributes.base.* values.",
                            "Vanilla baseline reference: health 20.0, attack 3.0, speed 0.23, armor 2.0, follow range 35.0, knockback resistance 0.0.")
                    .defineInRange("healthMultiplier", 1.0, 0.0, 10.0);
            zombieHealthBonus = builder
                    .comment(bonusComment("Normal zombie max health"))
                    .defineInRange("healthBonus", 0.0, -200.0, 200.0);
            zombieAttackMultiplier = builder
                    .comment(multiplierComment("Normal zombie attack damage"))
                    .defineInRange("attackMultiplier", 1.0, 0.0, 10.0);
            zombieAttackBonus = builder
                    .comment(bonusComment("Normal zombie attack damage"))
                    .defineInRange("attackBonus", 0.0, -50.0, 50.0);
            zombieSpeedMultiplier = builder
                    .comment(multiplierComment("Normal zombie movement speed"))
                    .defineInRange("speedMultiplier", 1.0, 0.0, 10.0);
            zombieSpeedBonus = builder
                    .comment(bonusComment("Normal zombie movement speed"))
                    .defineInRange("speedBonus", 0.0, -1.0, 1.0);
            zombieArmorMultiplier = builder
                    .comment(multiplierComment("Normal zombie armor"))
                    .defineInRange("armorMultiplier", 1.0, 0.0, 10.0);
            zombieArmorBonus = builder
                    .comment(bonusComment("Normal zombie armor"))
                    .defineInRange("armorBonus", 0.0, -30.0, 30.0);
            zombieFollowRangeMultiplier = builder
                    .comment(multiplierComment("Normal zombie follow range"))
                    .defineInRange("followRangeMultiplier", 1.0, 0.0, 10.0);
            zombieFollowRangeBonus = builder
                    .comment(bonusComment("Normal zombie follow range"))
                    .defineInRange("followRangeBonus", 0.0, -100.0, 100.0);
            zombieKnockbackResistanceMultiplier = builder
                    .comment(multiplierComment("Normal zombie knockback resistance"))
                    .defineInRange("knockbackResistanceMultiplier", 1.0, 0.0, 10.0);
            zombieKnockbackResistanceBonus = builder
                    .comment(bonusComment("Normal zombie knockback resistance", "Useful values are usually between 0.0 and 1.0."))
                    .defineInRange("knockbackResistanceBonus", 0.0, -1.0, 1.0);
            builder.pop();

            builder.comment(subsectionComment(
                    "Husk stat overrides.",
                    "Good hardcore use: make husks hit harder in deserts without changing all zombies."))
                    .push("husk");
            huskHealthMultiplier = builder
                    .comment(
                            "Husk health multiplier.",
                            "1.0 = no change. This stacks on top of attributes.base.* values.")
                    .defineInRange("healthMultiplier", 1.0, 0.0, 10.0);
            huskHealthBonus = builder
                    .comment(bonusComment("Husk max health"))
                    .defineInRange("healthBonus", 0.0, -200.0, 200.0);
            huskAttackMultiplier = builder
                    .comment(multiplierComment("Husk attack damage"))
                    .defineInRange("attackMultiplier", 1.0, 0.0, 10.0);
            huskAttackBonus = builder
                    .comment(bonusComment("Husk attack damage"))
                    .defineInRange("attackBonus", 0.0, -50.0, 50.0);
            huskSpeedMultiplier = builder
                    .comment(multiplierComment("Husk movement speed"))
                    .defineInRange("speedMultiplier", 1.0, 0.0, 10.0);
            huskSpeedBonus = builder
                    .comment(bonusComment("Husk movement speed"))
                    .defineInRange("speedBonus", 0.0, -1.0, 1.0);
            huskArmorMultiplier = builder
                    .comment(multiplierComment("Husk armor"))
                    .defineInRange("armorMultiplier", 1.0, 0.0, 10.0);
            huskArmorBonus = builder
                    .comment(bonusComment("Husk armor"))
                    .defineInRange("armorBonus", 0.0, -30.0, 30.0);
            huskFollowRangeMultiplier = builder
                    .comment(multiplierComment("Husk follow range"))
                    .defineInRange("followRangeMultiplier", 1.0, 0.0, 10.0);
            huskFollowRangeBonus = builder
                    .comment(bonusComment("Husk follow range"))
                    .defineInRange("followRangeBonus", 0.0, -100.0, 100.0);
            huskKnockbackResistanceMultiplier = builder
                    .comment(multiplierComment("Husk knockback resistance"))
                    .defineInRange("knockbackResistanceMultiplier", 1.0, 0.0, 10.0);
            huskKnockbackResistanceBonus = builder
                    .comment(bonusComment("Husk knockback resistance", "Useful values are usually between 0.0 and 1.0."))
                    .defineInRange("knockbackResistanceBonus", 0.0, -1.0, 1.0);
            builder.pop();

            builder.comment(subsectionComment(
                    "Drowned stat overrides.",
                    "Good hardcore use: make drowned tankier or faster in water-heavy worlds."))
                    .push("drowned");
            drownedHealthMultiplier = builder
                    .comment(
                            "Drowned health multiplier.",
                            "1.0 = no change. This stacks on top of attributes.base.* values.")
                    .defineInRange("healthMultiplier", 1.0, 0.0, 10.0);
            drownedHealthBonus = builder
                    .comment(bonusComment("Drowned max health"))
                    .defineInRange("healthBonus", 0.0, -200.0, 200.0);
            drownedAttackMultiplier = builder
                    .comment(multiplierComment("Drowned attack damage"))
                    .defineInRange("attackMultiplier", 1.0, 0.0, 10.0);
            drownedAttackBonus = builder
                    .comment(bonusComment("Drowned attack damage"))
                    .defineInRange("attackBonus", 0.0, -50.0, 50.0);
            drownedSpeedMultiplier = builder
                    .comment(multiplierComment("Drowned movement speed"))
                    .defineInRange("speedMultiplier", 1.0, 0.0, 10.0);
            drownedSpeedBonus = builder
                    .comment(bonusComment("Drowned movement speed"))
                    .defineInRange("speedBonus", 0.0, -1.0, 1.0);
            drownedArmorMultiplier = builder
                    .comment(multiplierComment("Drowned armor"))
                    .defineInRange("armorMultiplier", 1.0, 0.0, 10.0);
            drownedArmorBonus = builder
                    .comment(bonusComment("Drowned armor"))
                    .defineInRange("armorBonus", 0.0, -30.0, 30.0);
            drownedFollowRangeMultiplier = builder
                    .comment(multiplierComment("Drowned follow range"))
                    .defineInRange("followRangeMultiplier", 1.0, 0.0, 10.0);
            drownedFollowRangeBonus = builder
                    .comment(bonusComment("Drowned follow range"))
                    .defineInRange("followRangeBonus", 0.0, -100.0, 100.0);
            drownedKnockbackResistanceMultiplier = builder
                    .comment(multiplierComment("Drowned knockback resistance"))
                    .defineInRange("knockbackResistanceMultiplier", 1.0, 0.0, 10.0);
            drownedKnockbackResistanceBonus = builder
                    .comment(bonusComment("Drowned knockback resistance", "Useful values are usually between 0.0 and 1.0."))
                    .defineInRange("knockbackResistanceBonus", 0.0, -1.0, 1.0);
            builder.pop();

            builder.comment(subsectionComment(
                    "Zombie villager stat overrides.",
                    "Good beginner use: keep these near normal zombies unless you want them to be rare threats."))
                    .push("zombieVillager");
            zombieVillagerHealthMultiplier = builder
                    .comment(
                            "Zombie villager health multiplier.",
                            "1.0 = no change. This stacks on top of attributes.base.* values.")
                    .defineInRange("healthMultiplier", 1.0, 0.0, 10.0);
            zombieVillagerHealthBonus = builder
                    .comment(bonusComment("Zombie villager max health"))
                    .defineInRange("healthBonus", 0.0, -200.0, 200.0);
            zombieVillagerAttackMultiplier = builder
                    .comment(multiplierComment("Zombie villager attack damage"))
                    .defineInRange("attackMultiplier", 1.0, 0.0, 10.0);
            zombieVillagerAttackBonus = builder
                    .comment(bonusComment("Zombie villager attack damage"))
                    .defineInRange("attackBonus", 0.0, -50.0, 50.0);
            zombieVillagerSpeedMultiplier = builder
                    .comment(multiplierComment("Zombie villager movement speed"))
                    .defineInRange("speedMultiplier", 1.0, 0.0, 10.0);
            zombieVillagerSpeedBonus = builder
                    .comment(bonusComment("Zombie villager movement speed"))
                    .defineInRange("speedBonus", 0.0, -1.0, 1.0);
            zombieVillagerArmorMultiplier = builder
                    .comment(multiplierComment("Zombie villager armor"))
                    .defineInRange("armorMultiplier", 1.0, 0.0, 10.0);
            zombieVillagerArmorBonus = builder
                    .comment(bonusComment("Zombie villager armor"))
                    .defineInRange("armorBonus", 0.0, -30.0, 30.0);
            zombieVillagerFollowRangeMultiplier = builder
                    .comment(multiplierComment("Zombie villager follow range"))
                    .defineInRange("followRangeMultiplier", 1.0, 0.0, 10.0);
            zombieVillagerFollowRangeBonus = builder
                    .comment(bonusComment("Zombie villager follow range"))
                    .defineInRange("followRangeBonus", 0.0, -100.0, 100.0);
            zombieVillagerKnockbackResistanceMultiplier = builder
                    .comment(multiplierComment("Zombie villager knockback resistance"))
                    .defineInRange("knockbackResistanceMultiplier", 1.0, 0.0, 10.0);
            zombieVillagerKnockbackResistanceBonus = builder
                    .comment(bonusComment("Zombie villager knockback resistance", "Useful values are usually between 0.0 and 1.0."))
                    .defineInRange("knockbackResistanceBonus", 0.0, -1.0, 1.0);
            builder.pop();
            builder.pop();

            builder.comment(sectionComment(
                    "BIOME AND DIMENSION ATTRIBUTE CONTEXTS",
                    "Context multipliers apply based on where the mob enters the world.",
                    "Multiple contexts can stack, so avoid huge values here.",
                    "Beginner advice: use small changes like 1.10 or 0.90 first."))
                    .push("contexts");

            builder.comment(subsectionComment(
                    "Desert and badlands context multipliers.",
                    "Useful for dry-biome husk pressure."))
                    .push("desert");
            desertHealthMultiplier = builder
                    .comment(
                            "Health multiplier applied when the mob spawns in desert or badlands biomes.",
                            "1.0 = no change. Values above 1.0 make those mobs tougher.")
                    .defineInRange("healthMultiplier", 1.0, 0.0, 10.0);
            desertAttackMultiplier = builder
                    .comment(multiplierComment("Desert and badlands attack damage"))
                    .defineInRange("attackMultiplier", 1.0, 0.0, 10.0);
            desertSpeedMultiplier = builder
                    .comment(multiplierComment("Desert and badlands movement speed"))
                    .defineInRange("speedMultiplier", 1.0, 0.0, 10.0);
            desertArmorMultiplier = builder
                    .comment(multiplierComment("Desert and badlands armor"))
                    .defineInRange("armorMultiplier", 1.0, 0.0, 10.0);
            desertFollowRangeMultiplier = builder
                    .comment(multiplierComment("Desert and badlands follow range"))
                    .defineInRange("followRangeMultiplier", 1.0, 0.0, 10.0);
            desertKnockbackResistanceMultiplier = builder
                    .comment(multiplierComment("Desert and badlands knockback resistance"))
                    .defineInRange("knockbackResistanceMultiplier", 1.0, 0.0, 10.0);
            builder.pop();

            builder.comment(subsectionComment(
                    "Ocean, river, swamp, and mangrove swamp context multipliers.",
                    "Useful for making drowned or wet-biome zombies feel different."))
                    .push("water");
            waterHealthMultiplier = builder
                    .comment(
                            "Health multiplier applied when the mob spawns in ocean, river, or swamp biomes.",
                            "Use this to make water-heavy areas easier or harder than normal.")
                    .defineInRange("healthMultiplier", 1.0, 0.0, 10.0);
            waterAttackMultiplier = builder
                    .comment(multiplierComment("Water-biome attack damage"))
                    .defineInRange("attackMultiplier", 1.0, 0.0, 10.0);
            waterSpeedMultiplier = builder
                    .comment(multiplierComment("Water-biome movement speed"))
                    .defineInRange("speedMultiplier", 1.0, 0.0, 10.0);
            waterArmorMultiplier = builder
                    .comment(multiplierComment("Water-biome armor"))
                    .defineInRange("armorMultiplier", 1.0, 0.0, 10.0);
            waterFollowRangeMultiplier = builder
                    .comment(multiplierComment("Water-biome follow range"))
                    .defineInRange("followRangeMultiplier", 1.0, 0.0, 10.0);
            waterKnockbackResistanceMultiplier = builder
                    .comment(multiplierComment("Water-biome knockback resistance"))
                    .defineInRange("knockbackResistanceMultiplier", 1.0, 0.0, 10.0);
            builder.pop();

            builder.comment(subsectionComment(
                    "Mushroom fields context multipliers.",
                    "If mushroomSafeZone is true, custom spawns are blocked there, but natural zombies can still use these stats."))
                    .push("mushroom");
            mushroomHealthMultiplier = builder
                    .comment(
                            "Health multiplier applied when the mob spawns in mushroom fields.",
                            "Useful if you want mushroom areas to stay safer or become a trap instead.")
                    .defineInRange("healthMultiplier", 1.0, 0.0, 10.0);
            mushroomAttackMultiplier = builder
                    .comment(multiplierComment("Mushroom-biome attack damage"))
                    .defineInRange("attackMultiplier", 1.0, 0.0, 10.0);
            mushroomSpeedMultiplier = builder
                    .comment(multiplierComment("Mushroom-biome movement speed"))
                    .defineInRange("speedMultiplier", 1.0, 0.0, 10.0);
            mushroomArmorMultiplier = builder
                    .comment(multiplierComment("Mushroom-biome armor"))
                    .defineInRange("armorMultiplier", 1.0, 0.0, 10.0);
            mushroomFollowRangeMultiplier = builder
                    .comment(multiplierComment("Mushroom-biome follow range"))
                    .defineInRange("followRangeMultiplier", 1.0, 0.0, 10.0);
            mushroomKnockbackResistanceMultiplier = builder
                    .comment(multiplierComment("Mushroom-biome knockback resistance"))
                    .defineInRange("knockbackResistanceMultiplier", 1.0, 0.0, 10.0);
            builder.pop();

            builder.comment(subsectionComment(
                    "Nether context multipliers.",
                    "Only affects zombie-class mobs in the Nether. Keep values modest because Nether combat is already risky."))
                    .push("nether");
            netherHealthMultiplier = builder
                    .comment(
                            "Health multiplier applied when the mob spawns in the Nether.",
                            "Use this to give Nether zombie spawns their own difficulty profile.")
                    .defineInRange("healthMultiplier", 1.0, 0.0, 10.0);
            netherAttackMultiplier = builder
                    .comment(multiplierComment("Nether attack damage"))
                    .defineInRange("attackMultiplier", 1.0, 0.0, 10.0);
            netherSpeedMultiplier = builder
                    .comment(multiplierComment("Nether movement speed"))
                    .defineInRange("speedMultiplier", 1.0, 0.0, 10.0);
            netherArmorMultiplier = builder
                    .comment(multiplierComment("Nether armor"))
                    .defineInRange("armorMultiplier", 1.0, 0.0, 10.0);
            netherFollowRangeMultiplier = builder
                    .comment(multiplierComment("Nether follow range"))
                    .defineInRange("followRangeMultiplier", 1.0, 0.0, 10.0);
            netherKnockbackResistanceMultiplier = builder
                    .comment(multiplierComment("Nether knockback resistance"))
                    .defineInRange("knockbackResistanceMultiplier", 1.0, 0.0, 10.0);
            builder.pop();

            builder.comment(subsectionComment(
                    "End context multipliers.",
                    "Only affects zombie-class mobs in the End. Useful for custom packs that add zombie pressure there."))
                    .push("end");
            endHealthMultiplier = builder
                    .comment(
                            "Health multiplier applied when the mob spawns in the End.",
                            "Use this to give End zombie spawns their own difficulty profile.")
                    .defineInRange("healthMultiplier", 1.0, 0.0, 10.0);
            endAttackMultiplier = builder
                    .comment(multiplierComment("End attack damage"))
                    .defineInRange("attackMultiplier", 1.0, 0.0, 10.0);
            endSpeedMultiplier = builder
                    .comment(multiplierComment("End movement speed"))
                    .defineInRange("speedMultiplier", 1.0, 0.0, 10.0);
            endArmorMultiplier = builder
                    .comment(multiplierComment("End armor"))
                    .defineInRange("armorMultiplier", 1.0, 0.0, 10.0);
            endFollowRangeMultiplier = builder
                    .comment(multiplierComment("End follow range"))
                    .defineInRange("followRangeMultiplier", 1.0, 0.0, 10.0);
            endKnockbackResistanceMultiplier = builder
                    .comment(multiplierComment("End knockback resistance"))
                    .defineInRange("knockbackResistanceMultiplier", 1.0, 0.0, 10.0);
            builder.pop();

            builder.pop();
            builder.pop();

            builder.comment(sectionComment(
                    "NIGHT SPAWN BOOST",
                    "Raises custom spawn chance at night. This does not directly change zombie speed or health.",
                    "maxNightZombiesPerPlayer can give nights their own nearby zombie cap.",
                    "In game: /za spawn nightboost on|off, /za spawn nightmultiplier <1.0-10.0>, /za spawn nightmax <0-500>.",
                    "Safe beginner setup: 1.5 keeps nights scarier without making every check guaranteed."))
                    .push("nightspawning");
            enableNightBoost = builder
                    .comment(
                            "Adds an extra spawn chance boost at night.",
                            "This stacks on top of normal spawn settings in dimensions with a real day/night cycle.",
                            "Nether, End, and other fixed-time dimensions do not receive a permanent night boost.",
                            "Night here follows vanilla mob spawning, so a daytime thunderstorm also counts as night.")
                    .define("enableNightBoost", true);

            nightSpawnMultiplier = builder
                    .comment(
                            "Extra spawn chance multiplier used at night.",
                            "1.0 = no extra boost, 1.5 = 50% more chance at night.")
                    .defineInRange("nightSpawnMultiplier", 1.5, 1.0, 10.0);

            maxNightZombiesPerPlayer = builder
                    .comment(
                            "Separate nearby zombie cap for night. It can be higher or lower than maxDayZombiesPerPlayer.",
                            "0 = nights use maxDayZombiesPerPlayer.",
                            "Example: 20 keeps nights calmer; 80 lets nights get much busier than days.",
                            "It counts the same way as the day cap and also holds during hordes at night, and during blood moons unless maxBloodMoonZombiesPerPlayer is set.",
                            "Only custom waves stop at the cap. Vanilla spawning is not affected.",
                            "Night here follows vanilla mob spawning, so a daytime thunderstorm also counts as night.",
                            "Works even when enableNightBoost is false. Fixed-time dimensions such as the Nether always use the day cap.")
                    .defineInRange("maxNightZombiesPerPlayer", 0, 0, 500);
            builder.pop();

            builder.comment(sectionComment(
                    "BIOME SPAWN RULES",
                    "Controls biome-based variant chances and dimension custom spawning.",
                    "Safe beginner setup: leave Nether and End spawning off unless the pack is designed around it.",
                    "Performance warning: enabling extra dimensions means more places can run custom spawn checks.",
                    "In game: /za spawn biomes on|off, /za spawn nether on|off, /za spawn end on|off."))
                    .push("biomes");
            enableBiomeModifiers = builder
                    .comment(
                            "Lets biome type influence which zombie variants spawn more often.",
                            "Example: more husks in deserts and more drowned in wet biomes.",
                            "This does not disable mushroomSafeZone; the safe-zone switch remains independent.")
                    .define("enableBiomeModifiers", true);

            desertHuskBonus = builder
                    .comment(
                            "Extra husk chance added in desert and badlands biomes.",
                            "0.5 adds 50 percentage points to the normal husk chance in those biomes.")
                    .defineInRange("desertHuskBonus", 0.5, 0.0, 1.0);

            waterDrownedBonus = builder
                    .comment(
                            "Extra drowned chance added in ocean, river, and swamp biomes.",
                            "0.4 adds 40 percentage points to the normal drowned chance in those biomes.")
                    .defineInRange("waterDrownedBonus", 0.4, 0.0, 1.0);

            mushroomSafeZone = builder
                    .comment(
                            "If true, the mod will not do custom spawning in mushroom fields.",
                            "This lets mushroom biomes act like a safer refuge.",
                            "It works even when enableBiomeModifiers is false.")
                    .define("mushroomSafeZone", true);

            netherSpawning = builder
                    .comment(
                            "Allows the mod's custom spawning system to work in the Nether.",
                            "If false, Nether zombie pressure comes only from normal vanilla spawning.")
                    .define("netherSpawning", false);

            endSpawning = builder
                    .comment(
                            "Allows the mod's custom spawning system to work in the End.",
                            "If false, End zombie pressure comes only from normal vanilla spawning.")
                    .define("endSpawning", false);
            builder.pop();

            builder.comment(sectionComment(
                    "DEATH COOLDOWN",
                    "A mercy system that reduces custom spawn pressure after a player dies.",
                    "Recommended for public servers so players do not get spawn-camped by fresh waves.",
                    "In game: /za spawn cooldown on|off."))
                    .push("deathcooldown");
            enableDeathCooldown = builder
                    .comment(
                            "Temporarily lowers custom spawn pressure around players after they die.",
                            "This helps prevent repeated instant-death loops.")
                    .define("enableDeathCooldown", true);

            deathCooldownSeconds = builder
                    .comment(
                            "How long the death cooldown lasts after a player dies.",
                            "30 means the reduced pressure lasts for 30 seconds.")
                    .defineInRange("deathCooldownSeconds", 30, 5, 600);

            cooldownSpawnReduction = builder
                    .comment(
                            "How much the custom spawn chance is reduced during death cooldown.",
                            "0.5 = cut the chance in half, 1.0 = remove all custom spawn chance during the cooldown.")
                    .defineInRange("cooldownSpawnReduction", 0.5, 0.0, 1.0);
            builder.pop();

            builder.comment(sectionComment(
                    "SPAWN FEEDBACK EFFECTS",
                    "Cosmetic sound and particle feedback when custom waves spawn.",
                    "Safe to disable if players find it noisy or if you want slightly less client-side clutter.",
                    "In game: /za spawn effects on|off."))
                    .push("effects");
            enableSpawnEffects = builder
                    .comment(
                            "Enables extra sound and particle feedback when custom spawns happen.",
                            "One effect is produced per successful wave instead of once per zombie.",
                            "Purely cosmetic.")
                    .define("enableSpawnEffects", true);

            spawnSound = builder
                    .comment(
                            "Plays a zombie sound when the mod creates a custom spawn wave.",
                            "Only matters if enableSpawnEffects is true.")
                    .define("spawnSound", true);

            spawnParticles = builder
                    .comment(
                            "Shows smoke particles when the mod creates a custom spawn wave.",
                            "Only matters if enableSpawnEffects is true.")
                    .define("spawnParticles", true);
            builder.pop();

            builder.comment(sectionComment(
                    "STATISTICS",
                    "Controls kill totals shown by /za stats.",
                    "Milestone advancements use their own progress so achievements can still work if this is disabled.",
                    "Quick control: /za stats on or /za stats off."))
                    .push("statistics");
            enableStatistics = builder
                    .comment(
                            "Tracks zombie kill totals shown by /za stats.",
                            "Milestone advancements keep their own progress so achievements can still work if this is off.")
                    .define("enableStatistics", true);
            builder.pop();

            builder.comment(sectionComment(
                    "EXTRA DROPS",
                    "Bonus loot chances for zombie-class mobs.",
                    "Safe beginner setup: keep rare items low so zombies do not replace normal farming.",
                    "0.10 means 10% chance per killed zombie-class mob.",
                    "The vanilla doMobLoot gamerule still controls whether any bonus loot can drop."))
                    .push("drops");
            boneChance = builder
                    .comment(
                            "Chance for an extra bone to drop from a zombie-class mob.",
                            "0.15 = 15% chance.")
                    .defineInRange("boneChance", 0.15, 0.0, 1.0);

            stringChance = builder
                    .comment(
                            "Chance for an extra string to drop from a zombie-class mob.",
                            "0.15 = 15% chance.")
                    .defineInRange("stringChance", 0.15, 0.0, 1.0);

            gunpowderChance = builder
                    .comment(
                            "Chance for an extra gunpowder to drop from a zombie-class mob.",
                            "0.10 = 10% chance.")
                    .defineInRange("gunpowderChance", 0.10, 0.0, 1.0);

            enderPearlChance = builder
                    .comment(
                            "Chance for an extra ender pearl to drop from a zombie-class mob.",
                            "0.02 = 2% chance.")
                    .defineInRange("enderPearlChance", 0.02, 0.0, 1.0);

            phantomMembraneChance = builder
                    .comment(
                            "Chance for an extra phantom membrane to drop from a zombie-class mob.",
                            "0.03 = 3% chance.")
                    .defineInRange("phantomMembraneChance", 0.03, 0.0, 1.0);
            builder.pop();

            builder.comment(sectionComment(
                    "ANIMAL HUNTING",
                    "Optional predator system: zombies hunt animals, eat dropped meat, and grow stronger.",
                    "Everything in this section stays OFF until enableAnimalHunting is set to true.",
                    "Zombies hunt animals whose drops include zombie_food tag items, plus any forced targets.",
                    "Food items come from the zombieapocalypseaddon:zombie_food item tag (vanilla meats and rotten flesh).",
                    "Manage it in game with /za hunt."))
                    .push("animalhunting");

            enableAnimalHunting = builder
                    .comment(
                            "Master switch for animal hunting, meat eating, health growth, and horse interactions.",
                            "Everything in this section does nothing while this is false.")
                    .define("enableAnimalHunting", false);

            huntBabies = builder
                    .comment(
                            "If true, zombies may also hunt baby animals.")
                    .define("huntBabies", false);

            alwaysHunting = builder
                    .comment(
                            "If true, zombies look for prey even when fully healed and at the health-growth cap.",
                            "Normal mode only hunts while a zombie is injured or can still grow.",
                            "Does NOT bypass hunt cooldowns or daily caps.")
                    .define("alwaysHunting", false);

            berserkerHunting = builder
                    .comment(
                            "If true, zombies ignore hunt motivation checks, cooldowns, and daily caps entirely.",
                            "Very aggressive. Intended for short events or hardcore packs.")
                    .define("berserkerHunting", false);

            huntStartDay = builder
                    .comment(
                            "First apocalypse day when zombies may hunt animals.",
                            "0 = hunting allowed from world start. 5 = hunting begins on day 5.")
                    .defineInRange("huntStartDay", 0, 0, ConfigLimits.MAX_APOCALYPSE_DAY);

            huntCooldownTicks = builder
                    .comment(
                            "Cooldown between successful hunts for each zombie, in ticks.",
                            "1200 = 1 minute. Only used when berserkerHunting is false.")
                    .defineInRange("huntCooldownTicks", 1200, 0, 72000);

            huntCapPerZombiePerDay = builder
                    .comment(
                            "Maximum successful animal hunts per zombie within one Minecraft day.",
                            "0 = no daily cap.",
                            "Only used when berserkerHunting is false.")
                    .defineInRange("huntCapPerZombiePerDay", 10, 0, 100000);

            huntCapPerLevelPerDay = builder
                    .comment(
                            "Maximum successful hunts by all zombies in the same dimension within one Minecraft day.",
                            "0 = no dimension-wide cap.",
                            "Only used when berserkerHunting is false.")
                    .defineInRange("huntCapPerLevelPerDay", 20, 0, 100000);

            huntFollowDistanceFactor = builder
                    .comment(
                            "Multiplier applied to a zombie's follow range while searching for animals.",
                            "1.0 = normal follow range, 2.0 = double it.",
                            "0 stops zombies finding prey. Above 3 widens every zombie's search and can lag busy servers.")
                    .defineInRange("huntFollowDistanceFactor", 1.0, 0.0, 64.0);

            eatDroppedFood = builder
                    .comment(
                            "If true, zombies seek out dropped zombie_food items, eat them to heal,",
                            "and grow permanent bonus health. This is the core feeding mechanic.")
                    .define("eatDroppedFood", true);

            eatCooldownTicks = builder
                    .comment(
                            "Cooldown after a successful eating action, in ticks.")
                    .defineInRange("eatCooldownTicks", 40, 0, 72000);

            healthPerNutrition = builder
                    .comment(
                            "Health restored per food nutrition point when a zombie eats, in half-hearts.",
                            "1 = each nutrition point restores half a heart. Overflow becomes bonus max health.")
                    .defineInRange("healthPerNutrition", 1, 0, 40);

            feedingMaxHealthBoost = builder
                    .comment(
                            "Maximum bonus max-health a zombie can gain from feeding, in half-hearts.",
                            "20 = +10 hearts. Reaching the cap can promote the zombie to a horde leader.")
                    .defineInRange("feedingMaxHealthBoost", 20, 0, 1024);

            feedingMaxHealthBoostHardBonus = builder
                    .comment(
                            "Extra feeding health-growth cap on Hard difficulty, in half-hearts.")
                    .defineInRange("feedingMaxHealthBoostHardBonus", 20, 0, 1024);

            rottenFleshGivesResistance = builder
                    .comment(
                            "If true, eating rotten flesh grants the zombie a short Resistance effect.")
                    .define("rottenFleshGivesResistance", true);

            foodCombatLockTicks = builder
                    .comment(
                            "Zombies damaged within this many ticks will not leave combat to seek food.")
                    .defineInRange("foodCombatLockTicks", 100, 0, 24000);

            foodCombatLockDistance = builder
                    .comment(
                            "Zombies will not abandon an attack target within this distance to pick up food.")
                    .defineInRange("foodCombatLockDistance", 8.0, 0.0, 64.0);

            persistentAfterEating = builder
                    .comment(
                            "If true, zombies that have eaten no longer despawn naturally.",
                            "Well-fed zombies stick around until killed.")
                    .define("persistentAfterEating", false);

            fedZombiesDropExtraLoot = builder
                    .comment(
                            "If true, zombies drop bonus loot scaled by the health they gained from feeding.")
                    .define("fedZombiesDropExtraLoot", false);

            extraLootHealthRatio = builder
                    .comment(
                            "Health gained per extra loot roll. Each (base max health x this value) of gained",
                            "health adds one extra roll of the zombie's loot table when it dies.",
                            "1.0 = one extra roll per full base-health worth of growth.")
                    .defineInRange("extraLootHealthRatio", 1.0, 0.1, 64.0);

            fedZombiesBecomeLeaders = builder
                    .comment(
                            "If true, zombies that reach the feeding health cap become horde leaders:",
                            "higher reinforcement-spawn chance and the ability to break doors.")
                    .define("fedZombiesBecomeLeaders", true);

            zombifyHorses = builder
                    .comment(
                            "If true, horses killed by zombies may rise again as zombie horses.",
                            "Hard difficulty always converts; Normal converts 50% of the time; Easy never does.",
                            "The zombie horse keeps the original's speed, jump, saddle, name, and owner.")
                    .define("zombifyHorses", false);

            zombifyTamedHorses = builder
                    .comment(
                            "If true, tamed horses can also be zombified. Only used when zombifyHorses is true.")
                    .define("zombifyTamedHorses", false);

            rideZombieHorses = builder
                    .comment(
                            "If true, idle zombies may seek out and ride nearby zombie horses.")
                    .define("rideZombieHorses", false);

            neverHuntZombieHorses = builder
                    .comment(
                            "If true, zombies never hunt zombie horses.",
                            "Keep true if you use rideZombieHorses or zombifyHorses.")
                    .define("neverHuntZombieHorses", true);

            additionalHuntTargets = builder
                    .comment(
                            "Optional comma-separated entity IDs to always treat as valid hunt targets.",
                            "Useful for modded prey that does not extend the Animal class.",
                            "Example: examplemod:deer,examplemod:wild_boar")
                    .define("additionalHuntTargets", "");

            excludedHuntTargets = builder
                    .comment(
                            "Optional comma-separated entity IDs that zombies must never hunt.",
                            "Exclusions win over everything, including the force-target tag.",
                            "Example: minecraft:cat,minecraft:wolf")
                    .define("excludedHuntTargets", "");
            builder.pop();
        }

        private static String[] multiplierComment(String label) {
            return new String[] {
                    label + " multiplier.",
                    "1.0 = no change. Higher values increase it and lower values reduce it."
            };
        }

        private static String[] sectionComment(String title, String... details) {
            String[] lines = new String[details.length + 5];
            lines[0] = " ";
            lines[1] = "============================================================";
            lines[2] = title;
            lines[3] = "============================================================";
            lines[4] = " ";
            System.arraycopy(details, 0, lines, 5, details.length);
            return lines;
        }

        private static String[] subsectionComment(String title, String... details) {
            String[] lines = new String[details.length + 3];
            lines[0] = " ";
            lines[1] = "-------------------- " + title + " --------------------";
            lines[2] = " ";
            System.arraycopy(details, 0, lines, 3, details.length);
            return lines;
        }

        private static String[] bonusComment(String label) {
            return bonusComment(label, null);
        }

        private static String[] bonusComment(String label, String extraLine) {
            if (extraLine == null || extraLine.isBlank()) {
                return new String[] {
                        label + " flat bonus added after the multiplier.",
                        "0.0 = no extra bonus. Negative values reduce the final value."
                };
            }

            return new String[] {
                    label + " flat bonus added after the multiplier.",
                    "0.0 = no extra bonus. Negative values reduce the final value.",
                    extraLine
            };
        }
    }
}
