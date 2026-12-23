package com.rique.zombieapocalypse.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;

import com.rique.zombieapocalypse.BreakingBlocks;
import com.rique.zombieapocalypse.BreakingProfiles;
import com.rique.zombieapocalypse.Config;
import com.rique.zombieapocalypse.ConfigLimits;
import com.rique.zombieapocalypse.DifficultyManager;
import com.rique.zombieapocalypse.HordeManager;

public final class BlockBreakCommands {

    private BlockBreakCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("zblockbreak")
                .executes(context -> {
                    CommandUtil.feedback(context.getSource(), buildStatusMessage(context.getSource()), false);
                    return 1;
                })
                .then(Commands.literal("status")
                        .executes(context -> {
                            CommandUtil.feedback(context.getSource(), buildStatusMessage(context.getSource()), false);
                            return 1;
                        }))
                .then(CommandUtil.admin(Commands.literal("on")
                        .executes(context -> setEnabled(context.getSource(), true, false))))
                .then(CommandUtil.admin(Commands.literal("off")
                        .executes(context -> setEnabled(context.getSource(), false, false))))
                .then(CommandUtil.admin(Commands.literal("dayone")
                        .executes(context -> setEnabled(context.getSource(), true, true))))
                .then(CommandUtil.switchSetting("enabled",
                        Config.COMMON.enableZombieBlockBreaking::get,
                        (source, enabled) -> setEnabled(source, enabled, false),
                        "Zombie block breaking"))
                .then(CommandUtil.intSetting("startday", "day", 0, ConfigLimits.MAX_APOCALYPSE_DAY,
                        Config.COMMON.zombieBlockBreakingStartDay::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingStartDay, value),
                        value -> value <= 0
                                ? "Zombie block breaking can start immediately when enabled."
                                : "Zombie block breaking starts on day " + value + '.',
                        0, 1, 5, 10, 15, 30, 50, 100))
                .then(CommandUtil.toggleSetting("events", Config.COMMON.zombieBlockBreakingDuringEvents::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingDuringEvents, value),
                        "Zombie block breaking during hordes and blood moons before the start day"))
                .then(Commands.literal("blocks")
                        .executes(context -> showBlocks(context.getSource()))
                        .then(Commands.literal("list").executes(context -> showBlocks(context.getSource())))
                        .then(CommandUtil.admin(Commands.literal("add")
                                .then(Commands.argument("block", ResourceLocationArgument.id())
                                        .suggests((context, builder) -> SharedSuggestionProvider.suggestResource(
                                                context.getSource().registryAccess().registryOrThrow(Registries.BLOCK).keySet(),
                                                builder))
                                        .executes(context -> editBlocks(context.getSource(),
                                                ResourceLocationArgument.getId(context, "block"), true)))))
                        .then(CommandUtil.admin(Commands.literal("remove")
                                .then(Commands.argument("block", ResourceLocationArgument.id())
                                        .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                                                blocks().ids(), builder))
                                        .executes(context -> editBlocks(context.getSource(),
                                                ResourceLocationArgument.getId(context, "block"), false)))))
                        .then(CommandUtil.admin(Commands.literal("clear")
                                .executes(context -> saveBlocks(context.getSource(), ignored -> "")))))
                .then(Commands.literal("profiles")
                        .executes(context -> showProfiles(context.getSource(), false))
                        .then(Commands.literal("list").executes(context -> showProfiles(context.getSource(), false)))
                        .then(CommandUtil.admin(Commands.literal("set")
                                .then(Commands.argument("entity", ResourceLocationArgument.id())
                                        .suggests((context, builder) -> SharedSuggestionProvider.suggestResource(
                                                context.getSource().registryAccess().registryOrThrow(Registries.ENTITY_TYPE).keySet(),
                                                builder))
                                        .then(Commands.argument("ticks", IntegerArgumentType.integer(0, 72000))
                                                .suggests(CommandSuggestions.integers(
                                                        Config.COMMON.zombieBlockBreakingDuration::get, 0, 20, 60, 100, 1000))
                                                .executes(context -> setProfile(context.getSource(),
                                                        ResourceLocationArgument.getId(context, "entity"),
                                                        IntegerArgumentType.getInteger(context, "ticks")))))))
                        .then(CommandUtil.admin(Commands.literal("remove")
                                .then(Commands.argument("entity", ResourceLocationArgument.id())
                                        .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                                                profiles().ids(), builder))
                                        .executes(context -> saveProfiles(context.getSource(), value ->
                                                BreakingProfiles.parse(value).edit(
                                                        ResourceLocationArgument.getId(context, "entity").toString(), null))))))
                        .then(CommandUtil.admin(Commands.literal("clear")
                                .executes(context -> saveProfiles(context.getSource(), ignored -> "")))))
                .then(CommandUtil.intSetting("duration", "ticks", 0, 72000,
                        Config.COMMON.zombieBlockBreakingDuration::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingDuration, value),
                        value -> "Zombie block breaking duration: " + duration(value),
                        0, 20, 40, 60, 100, 200))
                .then(CommandUtil.intSetting("interval", "ticks", 20, 72000,
                        Config.COMMON.zombieBlockBreakingInterval::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingInterval, value),
                        value -> "Zombie block breaking interval: " + CommandUtil.ticks(value),
                        20, 40, 100, 200, 600, 1200))
                .then(CommandUtil.doubleSetting("chance", "chance", 0.0, 1.0,
                        Config.COMMON.zombieBlockBreakingChance::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingChance, value),
                        value -> "Zombie block breaking chance: " + CommandUtil.percent(value),
                        0.0, 0.1, 0.25, 0.5, 0.75, 1.0))
                .then(CommandUtil.intSetting("range", "blocks", 1, 4,
                        Config.COMMON.zombieBlockBreakingRange::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingRange, value),
                        value -> "Zombie block breaking range: " + CommandUtil.count(value, "block"),
                        1, 2, 3, 4))
                .then(CommandUtil.doubleSetting("hardness", "hardness", 0.0, 50.0,
                        Config.COMMON.zombieBlockBreakingMaxHardness::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingMaxHardness, value),
                        value -> "Zombie block breaking max hardness: " + CommandUtil.number(value),
                        0.5, 1.5, 2.0, 3.0, 5.0, 10.0, 50.0))
                .then(CommandUtil.toggleSetting("drops", Config.COMMON.zombieBlockBreakingDropBlocks::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingDropBlocks, value), "Block drops from zombie breaking"))
                .then(CommandUtil.toggleSetting("target", Config.COMMON.zombieBlockBreakingRequireTarget::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingRequireTarget, value), "Require zombie target"))
                .then(CommandUtil.toggleSetting("obstacle", Config.COMMON.zombieBlockBreakingRequireObstacle::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingRequireObstacle, value), "Require blocked path/covered target"))
                .then(CommandUtil.toggleSetting("mobgriefing", Config.COMMON.zombieBlockBreakingRespectMobGriefing::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingRespectMobGriefing, value), "Respect mobGriefing"))
                .then(CommandUtil.toggleSetting("containers", Config.COMMON.zombieBlockBreakingAllowBlockEntities::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingAllowBlockEntities, value), "Allow containers/block entities"))
                .then(CommandUtil.toggleSetting("toolblocks", Config.COMMON.zombieBlockBreakingAllowToolRequiredBlocks::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingAllowToolRequiredBlocks, value), "Allow tool-required blocks"))
                .then(CommandUtil.toggleSetting("lights", Config.COMMON.zombieBlockBreakingAllowLightBlocks::get,
                        value -> Config.set(Config.COMMON.zombieBlockBreakingAllowLightBlocks, value), "Allow light-emitting blocks")));
    }

    private static String duration(int ticks) {
        return ticks == 0 ? "instant" : CommandUtil.ticks(ticks);
    }

    private static BreakingProfiles profiles() {
        return BreakingProfiles.parse(Config.COMMON.zombieBlockBreakingProfiles.get());
    }

    private static int showProfiles(CommandSourceStack source, boolean changed) {
        CommandUtil.feedback(source, "Break times by entity (ticks): " + profiles().describe()
                + "\nDefault: " + duration(Config.COMMON.zombieBlockBreakingDuration.get())
                + "\nOnly eligible zombies use profiles. Check /za compatibility for modded zombie AI.", changed);
        return 1;
    }

    private static int setProfile(CommandSourceStack source, ResourceLocation id, int ticks) {
        if (!source.registryAccess().registryOrThrow(Registries.ENTITY_TYPE).containsKey(id)) {
            CommandUtil.failure(source, "Choose a registered entity type: " + id);
            return 0;
        }
        // A modded Zombie subclass may only be recognized when an instance is available.
        return saveProfiles(source, value -> BreakingProfiles.parse(value).edit(id.toString(), ticks));
    }

    private static int saveProfiles(CommandSourceStack source, java.util.function.UnaryOperator<String> edit) {
        if (!CommandUtil.applied(source, () -> Config.editBreakingProfiles(edit))) {
            return 0;
        }
        return showProfiles(source, true);
    }

    private static BreakingBlocks blocks() {
        return BreakingBlocks.parse(Config.COMMON.zombieBlockBreakingAllowedBlocks.get());
    }

    private static int showBlocks(CommandSourceStack source) {
        CommandUtil.feedback(source, "Allowed blocks: " + blocks().describe(), false);
        return 1;
    }

    private static int editBlocks(CommandSourceStack source, ResourceLocation id, boolean add) {
        var registry = source.registryAccess().registryOrThrow(Registries.BLOCK);
        if (add && (!registry.containsKey(id) || registry.get(id) == Blocks.AIR)) {
            CommandUtil.failure(source, "Choose a registered block other than air: " + id);
            return 0;
        }
        return saveBlocks(source, value -> BreakingBlocks.parse(value).edit(id.toString(), add));
    }

    private static int saveBlocks(CommandSourceStack source, java.util.function.UnaryOperator<String> edit) {
        if (!CommandUtil.applied(source, () -> Config.editBreakingBlocks(edit))) {
            return 0;
        }
        CommandUtil.feedback(source, "Allowed blocks: " + blocks().describe(), true);
        return 1;
    }

    private static int setEnabled(CommandSourceStack source, boolean enabled, boolean startNow) {
        if (!enabled) {
            return CommandUtil.turnOff(source, "Zombie block breaking",
                    () -> Config.set(Config.COMMON.enableZombieBlockBreaking, false), null);
        }
        return CommandUtil.turnOn(source, "Zombie block breaking", "blockbreaking",
                () -> FeaturePresets.enableBlockBreaking(startNow),
                () -> CommandUtil.startLine(DifficultyManager.getCurrentDay(source.getLevel()),
                        Config.COMMON.zombieBlockBreakingStartDay.get(), "/za breaking dayone"));
    }

    private static String buildStatusMessage(CommandSourceStack source) {
        long currentDay = DifficultyManager.getCurrentDay(source.getLevel());
        int startDay = Config.COMMON.zombieBlockBreakingStartDay.get();
        boolean enabled = Config.COMMON.enableZombieBlockBreaking.get();
        boolean duringEvents = Config.COMMON.zombieBlockBreakingDuringEvents.get();
        boolean active = HordeManager.isAbilityActive(source.getLevel(), enabled, startDay, duringEvents);

        StringBuilder status = new StringBuilder();
        status.append("Zombie block breaking settings:\n");
        status.append("Enabled: ").append(CommandUtil.onOff(enabled)).append('\n');
        status.append("Active now: ").append(CommandUtil.onOff(active))
                .append(" (current day ").append(currentDay)
                .append(", start day ").append(startDay).append(")\n");
        status.append("Also during hordes and blood moons: ").append(CommandUtil.onOff(duringEvents)).append('\n');
        status.append("Interval: ").append(CommandUtil.ticks(Config.COMMON.zombieBlockBreakingInterval.get())).append('\n');
        status.append("Duration: ").append(duration(Config.COMMON.zombieBlockBreakingDuration.get())).append('\n');
        status.append("Break times by entity (ticks): ").append(profiles().describe()).append('\n');
        status.append("Allowed blocks: ").append(blocks().describe()).append('\n');
        status.append("Chance: ").append(CommandUtil.percent(Config.COMMON.zombieBlockBreakingChance.get())).append('\n');
        status.append("Range: ")
                .append(CommandUtil.count(Config.COMMON.zombieBlockBreakingRange.get(), "block")).append('\n');
        status.append("Max hardness: ")
                .append(CommandUtil.number(Config.COMMON.zombieBlockBreakingMaxHardness.get())).append('\n');
        status.append("Drop broken blocks: ")
                .append(CommandUtil.onOff(Config.COMMON.zombieBlockBreakingDropBlocks.get())).append('\n');
        status.append("Require target: ")
                .append(CommandUtil.onOff(Config.COMMON.zombieBlockBreakingRequireTarget.get())).append('\n');
        status.append("Require obstacle: ")
                .append(CommandUtil.onOff(Config.COMMON.zombieBlockBreakingRequireObstacle.get())).append('\n');
        status.append("Respect mobGriefing: ")
                .append(CommandUtil.onOff(Config.COMMON.zombieBlockBreakingRespectMobGriefing.get())).append('\n');
        status.append("Allow containers/block entities: ")
                .append(CommandUtil.onOff(Config.COMMON.zombieBlockBreakingAllowBlockEntities.get())).append('\n');
        status.append("Allow tool-required blocks: ")
                .append(CommandUtil.onOff(Config.COMMON.zombieBlockBreakingAllowToolRequiredBlocks.get())).append('\n');
        status.append("Allow light-emitting blocks: ")
                .append(CommandUtil.onOff(Config.COMMON.zombieBlockBreakingAllowLightBlocks.get()));
        return status.toString();
    }
}
