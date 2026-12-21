package com.rique.zombieapocalypse.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;

import com.rique.zombieapocalypse.ApocalypseWorldData;
import com.rique.zombieapocalypse.ConfigLimits;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.clock.WorldClocks;

public final class WorldCommands {

    private WorldCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("zday")
                .executes(context -> {
                    CommandUtil.feedback(context.getSource(), buildStatusMessage(context.getSource().getServer()), false);
                    return 1;
                })
                .then(Commands.literal("status")
                        .executes(context -> {
                            CommandUtil.feedback(context.getSource(), buildStatusMessage(context.getSource().getServer()), false);
                            return 1;
                        }))
                .then(CommandUtil.admin(Commands.literal("set")
                        .then(Commands.argument("day", LongArgumentType.longArg(0L, ConfigLimits.MAX_APOCALYPSE_DAY))
                                .suggests(CommandSuggestions.fixed(CommandSuggestions.DAYS))
                                .executes(context -> {
                                    long day = LongArgumentType.getLong(context, "day");
                                    boolean resetEvents = setDayCounter(context.getSource().getServer(), day);
                                    CommandUtil.feedback(
                                            context.getSource(),
                                            resetEvents
                                                    ? "Set world day counter to " + day
                                                            + " and reset active apocalypse event scheduling state."
                                                    : "Set world day counter to " + day + ".",
                                            true);
                                    return 1;
                                })))));
    }

    private static String buildStatusMessage(MinecraftServer server) {
        long ticks = server.overworld().getOverworldClockTime();
        long dayCounter = ticks / 24000L;
        long timeOfDay = floorDayTime(ticks);
        return "World day counter: " + dayCounter + " | Time: " + describeTime(timeOfDay) + "\n"
                + "/za day set <day> changes the day without changing the time.\n"
                + "Use /time of minecraft:overworld add <ticks> to skip ahead without resetting the day.";
    }

    /** Clock time and phase for a time of day in ticks, for example "13:30 (night)". */
    static String describeTime(long timeOfDay) {
        long ticks = floorDayTime(timeOfDay);
        long hours = (ticks / 1000L + 6L) % 24L;
        long minutes = (ticks % 1000L) * 60L / 1000L;
        String phase = ticks < 12000L ? "day" : ticks < 13000L ? "dusk" : ticks < 23000L ? "night" : "dawn";
        return String.format(java.util.Locale.ROOT, "%02d:%02d (%s)", hours, minutes, phase);
    }

    private static boolean setDayCounter(MinecraftServer server, long dayCounter) {
        long ticks = server.overworld().getOverworldClockTime();
        long currentDayCounter = ticks / 24000L;
        long timeOfDay = floorDayTime(ticks);
        long absoluteDayTime = (dayCounter * 24000L) + timeOfDay;
        var clock = server.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
        server.clockManager().setTotalTicks(clock, absoluteDayTime);

        if (currentDayCounter == dayCounter) {
            return false;
        }

        ApocalypseWorldData.get(server).resetEventScheduleState();
        return true;
    }

    private static long floorDayTime(long dayTime) {
        long result = dayTime % 24000L;
        return result < 0 ? result + 24000L : result;
    }
}
