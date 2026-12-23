package com.rique.zombieapocalypse.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

public final class HelpCommands {

    private HelpCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(buildNode("zhelp"));
    }

    static LiteralArgumentBuilder<CommandSourceStack> buildNode(String name) {
        LiteralArgumentBuilder<CommandSourceStack> help = Commands.literal(name)
                .executes(context -> showQuickHelp(context.getSource()));

        help.then(topic("start", HelpCommands::showStartHelp));
        help.then(topic("spawning", HelpCommands::showSpawningHelp));
        help.then(topic("events", HelpCommands::showEventHelp));
        help.then(topic("difficulty", HelpCommands::showDifficultyHelp));
        help.then(topic("gear", HelpCommands::showGearHelp));
        help.then(topic("bases", HelpCommands::showBaseHelp));
        help.then(topic("hunt", HelpCommands::showHuntHelp));
        help.then(topic("admin", HelpCommands::showAdminHelp));
        help.then(topic("advanced", HelpCommands::showAdvancedHelp));
        help.then(topic("all", HelpCommands::showAllHelp));
        help.then(topic("commands", HelpCommands::showAllHelp));
        return help;
    }

    static int showQuickHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "Zombie Apocalypse quick help:\n"
                        + "/za - show the main dashboard\n"
                        + "/za preset - compare the three gameplay presets\n"
                        + "/za spawn - show the main spawn settings\n"
                        + "/za events - show horde and blood moon status\n"
                        + "/za stats - show your zombie kills\n"
                        + "/za help <topic> - focused examples for one system\n"
                        + "Press Tab after /za to see every command family. Existing /z... commands still work.",
                false);
        return 1;
    }

    private static int showStartHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "First setup:\n"
                        + "1. Run /za status to see what is active.\n"
                        + "2. An admin can run /za preset standard for the recommended balance.\n"
                        + "3. Use casual for a slower start or hardcore for more pressure.\n"
                        + "4. Run /za spawn if you only want to tune spawning.\n"
                        + "5. Run /za config to find the config and beginner sections.\n"
                        + "Presets never enable block breaking, block placing, or towering. Press Tab at any step for choices.",
                false);
        return 1;
    }

    private static int showSpawningHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "Spawning commands:\n"
                        + "/za spawn - show the important spawn settings; /za spawn status all lists every spawn toggle\n"
                        + "/za spawn on|off - enable or pause custom waves\n"
                        + "/za spawn daytime on|off - off makes custom spawning night-only\n"
                        + "/za spawn chance <0.0-1.0> - wave chance; 0.25 means 25%\n"
                        + "/za spawn interval <ticks> - time between checks; 20 ticks = 1 second\n"
                        + "/za spawn amount <1-50> - zombies attempted per wave\n"
                        + "/za spawn max <1-500> - nearby cap per player\n"
                        + "/za spawn nightmax <0-500> - nearby cap at night; 0 uses the normal cap\n"
                        + "/za spawn bloodmoonmax <0-500> - nearby cap in blood moons; 0 uses the night cap\n"
                        + "/za spawn daylightstart <day> - temporary daytime grace period\n"
                        + "/za spawn range|mindist <blocks> - how far from players waves appear\n"
                        + "/za spawn sky on|off - require open sky for overworld waves\n"
                        + "/za spawn nightboost on|off, nightmultiplier <x> - extra wave chance at night\n"
                        + "/za spawn maxlight <-1-15> - 0 protects lit bases (default); -1 ignores lights\n"
                        + "/za spawn babychance <0.0-1.0> - use 0 to disable baby zombies\n"
                        + "Run a setting without a value to see its current value. Tab suggests useful values.",
                false);
        return 1;
    }

    private static int showEventHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "Event commands:\n"
                        + "/za events - show horde and blood moon status; /za bloodmoon shows the same\n"
                        + "/za events on|off - turn scheduled hordes on or off (your horde settings are kept)\n"
                        + "/za events start|stop - control a horde\n"
                        + "/za events interval <days>|chance|duration <minutes> - tune the schedule\n"
                        + "/za events dusk on|off - start scheduled hordes at dusk instead of dawn\n"
                        + "/za events multiplier|amount|spawninterval - tune event pressure\n"
                        + "/za events notifications on|off - event title messages\n"
                        + "/za bloodmoon on|off - turn random blood moons on or off (your settings are kept)\n"
                        + "/za bloodmoon start - start one now or queue it for tonight\n"
                        + "/za bloodmoon chance|multiplier|amount - tune blood moons\n"
                        + "/za bloodmoon startday <day> - no random blood moons before this day\n"
                        + "/za spawn daycounter on|off - toggle morning day titles\n"
                        + "Hordes and blood moons need custom waves to be on. Night-only mode pauses scheduled dawn hordes.",
                false);
        return 1;
    }

    private static int showDifficultyHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "Difficulty commands:\n"
                        + "/za scaling - show current day-based scaling\n"
                        + "/za day - show the apocalypse day\n"
                        + "/za day set <day> - change the apocalypse day safely\n"
                        + "/za scaling on|off - toggle day-based scaling\n"
                        + "/za scaling startday|maxday - set the progression window\n"
                        + "/za scaling steps <days> - raise strength in jumps every few days; 0 climbs daily\n"
                        + "/za scaling extrazombies <count> - bigger waves as strength rises, events included\n"
                        + "/za scaling endless <percent> - keep getting stronger every day after maxday; 0 is off\n"
                        + "/za scaling speed|health|armorchance|weaponchance - tune full-strength bonuses\n"
                        + "/za gear - choose which armor and weapons zombies get, including modded items\n"
                        + "/za attributes on|off - toggle advanced attribute tuning\n"
                        + "Use /za help gear for gear setup or /za help advanced for exact stat profiles.",
                false);
        return 1;
    }

    private static int showGearHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "Zombie gear commands:\n"
                        + "/za gear - show tiers, today's odds, and the drop chance\n"
                        + "/za gear list <tier> - show every item in a tier by slot\n"
                        + "/za gear add <tier> - add the item in your main hand\n"
                        + "/za gear add <tier> <item> - add an item by ID, including modded items\n"
                        + "/za gear remove <tier> <item> - remove an item from a tier\n"
                        + "/za gear clear <tier> - empty a tier so it uses vanilla gear until you add items\n"
                        + "/za gear reset <tier|all> - restore the vanilla items\n"
                        + "/za gear dropchance <0.0-1.0> - chance each piece drops on a player kill; 0.085 is vanilla\n"
                        + "/za gear preview <tier> - spawn a zombie wearing that tier\n"
                        + "Tier 1 is most common early; later days favor tiers 3 and 4. Slots are detected automatically and shields are never used.",
                false);
        return 1;
    }

    private static int showBaseHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "Base-pressure commands (all OFF by default):\n"
                        + "/za breaking [on|off|status] - let zombies damage allowed blocks\n"
                        + "/za breaking blocks add|remove <id> - choose exact IDs such as minecraft:glass\n"
                        + "/za breaking blocks list|clear - an empty list allows all eligible blocks\n"
                        + "/za breaking duration <ticks> - time on one block after a successful roll (0 = instant)\n"
                        + "/za breaking profiles set <entity> <ticks> - override the duration for one zombie type\n"
                        + "/za breaking profiles remove <entity> | list | clear - unlisted types use the default duration\n"
                        + "Check /za compatibility for modded zombies. Profiles do not enable addon AI.\n"
                        + "/za placing [on|off|status] - let zombies build limited steps and bridges\n"
                        + "/za towering [on|off|status] - let zombie crowds form smart moving stacks\n"
                        + "/za towering unlimited - remove the count and height caps and turn off smart dismount and jumping (use carefully)\n"
                        + "/za towering pose sit|stand - tower zombies sit on each other (default) or stand on heads\n"
                        + "/za towering stacksize <count> - zombie cap; 0 is unlimited\n"
                        + "/za towering maxperplayer <count> - tower cap per target; 0 is unlimited\n"
                        + "/za towering dynamic on|off - follow the target's block height\n"
                        + "/za towering offset <blocks> - extra levels above the target in dynamic mode\n"
                        + "/za towering smartdismount on|off - safely collapse towers on reachable ground\n"
                        + "/za towering jumping on|off - control whether top zombies leap to attack\n"
                        + "/za towering pace <ticks> - delay between tower growth, dismounts, and jumps\n"
                        + "/za placing block <id> - block zombies build with; /za placing resetcounts refills their budget\n"
                        + "Each on command keeps your settings and only fixes a value that would stop the feature from working.\n"
                        + "Use <command> startday <day> to delay a feature.\n"
                        + "Each feature waits for its start day. Use <command> dayone to start it today.\n"
                        + "Use <command> events on to also allow it during hordes and blood moons before the start day.\n"
                        + "Block breaking and placing respect mobGriefing by default.",
                false);
        return 1;
    }

    private static int showHuntHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "Animal hunting commands (all OFF by default):\n"
                        + "/za hunt [on|off|status] - let zombies hunt animals, eat meat, and grow stronger\n"
                        + "/za hunt startday <day> - delay hunting until a chosen day\n"
                        + "/za hunt always|berserker on|off - hunt even when fully fed; berserker also ignores cooldown and caps\n"
                        + "/za hunt babies on|off - allow hunting baby animals\n"
                        + "/za hunt daycap|totalcap <kills> - per-zombie and per-dimension daily kill caps\n"
                        + "/za hunt cooldown <ticks> - rest between kills per zombie\n"
                        + "/za hunt eat on|off - zombies seek dropped meat and heal or bulk up\n"
                        + "/za hunt recovery|boostcap|hardbonus - tune healing and max-health growth\n"
                        + "/za hunt persistent|loot|leaders on|off - eaten zombies persist, drop extra loot, or become leaders\n"
                        + "/za hunt zombifyhorses|zombifytamed|ridehorses on|off - horses rise as zombie horses and zombies ride them\n"
                        + "Fed zombies keep permanent bonus health. Extra loot and leaders reward the investment.",
                false);
        return 1;
    }

    private static int showAdminHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "Stats and maintenance commands:\n"
                        + "/za stats [player|all] - view kill totals\n"
                        + "/za stats clear - admin-only reset for stats, cooldowns, and milestones\n"
                        + "/za stats on|off - turn kill tracking on or off\n"
                        + "/za kill - remove loaded zombie-class mobs\n"
                        + "/za cleanup - remove loaded zombies and reset event state\n"
                        + "/za cleanup uninstall - disable gameplay systems before removing the mod\n"
                        + "/za burn [on|off|status] - view or change daylight burning\n"
                        + "/za compatibility - show mod compatibility safeguards\n"
                        + "/za config - where the config file is; /za config reset <section|all> restores defaults\n"
                        + "/za status - everything that is active right now",
                false);
        return 1;
    }

    private static int showAdvancedHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "Advanced tuning:\n"
                        + "/za attributes - show attribute system state\n"
                        + "/za attributes keys [all] - explain or list keys\n"
                        + "/za attributes get <key> - read one value\n"
                        + "/za attributes set <key> <value> - change one numeric value\n"
                        + "/za attributes toggle <key> <on|off> - change an attribute toggle\n"
                        + "/za compatibility - inspect mixed-mod safeguards\n"
                        + "Most servers should leave advanced attributes and compatibility at their defaults.",
                false);
        return 1;
    }

    static int showAllHelp(CommandSourceStack source) {
        CommandUtil.feedback(source,
                "Command families:\n"
                        + "/za status - what is active right now\n"
                        + "/za preset casual|standard|hardcore - apply a tested balance\n"
                        + "/za config - config file location and section resets\n"
                        + "/za spawn - spawning and main feature toggles\n"
                        + "/za events, /za bloodmoon - event controls\n"
                        + "/za day, /za scaling - day counter and difficulty\n"
                        + "/za gear - zombie armor and weapons, including modded items\n"
                        + "/za breaking, /za placing, /za towering - optional base pressure\n"
                        + "/za hunt - optional animal hunting and growth\n"
                        + "/za stats - kill totals and milestone reset\n"
                        + "/za attributes, /za compatibility - advanced controls\n"
                        + "/za burn, /za kill, /za cleanup - utilities and removal\n"
                        + "Existing /z... roots remain compatible. Press Tab after /za or use /za help <topic>.",
                false);
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> topic(
            String name,
            java.util.function.ToIntFunction<CommandSourceStack> handler) {
        return Commands.literal(name)
                .executes(context -> handler.applyAsInt(context.getSource()));
    }
}
