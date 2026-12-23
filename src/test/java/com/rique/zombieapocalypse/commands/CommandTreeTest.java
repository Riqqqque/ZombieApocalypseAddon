package com.rique.zombieapocalypse.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import com.rique.zombieapocalypse.ConfigLimits;

class CommandTreeTest {

    private static final Set<String> ROOT_COMMANDS = Set.of(
            "za", "zombieapocalypse", "zhelp", "zcompat", "zburn", "zkill", "zcleanup",
            "zday", "zhorde", "zbloodmoon", "zstats", "zscaling", "zdayspawn",
            "zblockbreak", "zblockplace", "ztower", "zattr", "zhunt", "zgear");

    private static final Map<String, String> ZA_REDIRECTS = Map.ofEntries(
            Map.entry("spawn", "zdayspawn"),
            Map.entry("events", "zhorde"),
            Map.entry("bloodmoon", "zbloodmoon"),
            Map.entry("day", "zday"),
            Map.entry("scaling", "zscaling"),
            Map.entry("gear", "zgear"),
            Map.entry("stats", "zstats"),
            Map.entry("breaking", "zblockbreak"),
            Map.entry("placing", "zblockplace"),
            Map.entry("towering", "ztower"),
            Map.entry("attributes", "zattr"),
            Map.entry("compatibility", "zcompat"),
            Map.entry("burn", "zburn"),
            Map.entry("kill", "zkill"),
            Map.entry("hunt", "zhunt"),
            Map.entry("cleanup", "zcleanup"));

    private CommandDispatcher<CommandSourceStack> dispatcher;

    @BeforeEach
    void registerCommands() {
        dispatcher = new CommandDispatcher<>();
        CommandRegistrar.registerAll(dispatcher);
    }

    @Test
    void managementRequiresGameMasterAndReadOnlyCommandsStayPublic() {
        var guest = new CommandSourceStack(CommandSource.NULL, Vec3.ZERO, Vec2.ZERO, null,
                PermissionSet.NO_PERMISSIONS, "guest", Component.literal("guest"), null, null);
        var moderator = guest.withPermission(LevelBasedPermissionSet.MODERATOR);
        var operator = guest.withPermission(LevelBasedPermissionSet.GAMEMASTER);
        int protectedNodes = 0;
        for (var node : allNodes(dispatcher.getRoot())) {
            boolean gated = !node.getRequirement().test(null);
            if (gated) protectedNodes++;
            assertEquals(!gated, node.canUse(guest), node.getName());
            assertEquals(!gated, node.canUse(moderator), node.getName());
            assertTrue(node.canUse(operator), node.getName());
        }
        assertTrue(protectedNodes > 0);
    }

    @Test
    void registersEveryDocumentedRoot() {
        Set<String> actual = dispatcher.getRoot().getChildren().stream()
                .map(CommandNode::getName)
                .collect(java.util.stream.Collectors.toSet());
        assertEquals(ROOT_COMMANDS, actual);
    }

    @Test
    void unifiedCommandRedirectsToEveryLegacyFamily() {
        CommandNode<CommandSourceStack> za = required(dispatcher.getRoot(), "za");
        for (Map.Entry<String, String> entry : ZA_REDIRECTS.entrySet()) {
            CommandNode<CommandSourceStack> alias = required(za, entry.getKey());
            CommandNode<CommandSourceStack> target = required(dispatcher.getRoot(), entry.getValue());
            assertSame(target, alias.getRedirect(), "/za " + entry.getKey());
            assertEquals(target.getRequirement().test(null), alias.getRequirement().test(null),
                    "/za " + entry.getKey() + " must preserve the target permission requirement");
        }

        assertSame(za, required(dispatcher.getRoot(), "zombieapocalypse").getRedirect());
    }

    @Test
    void bareAliasesRunTheirTargetDashboard() {
        CommandNode<CommandSourceStack> za = required(dispatcher.getRoot(), "za");
        for (Map.Entry<String, String> entry : ZA_REDIRECTS.entrySet()) {
            CommandNode<CommandSourceStack> target = required(dispatcher.getRoot(), entry.getValue());
            assertNotNull(target.getCommand(), "/" + entry.getValue());
            if (entry.getKey().equals("bloodmoon")) {
                // Bare /zbloodmoon starts a blood moon for old scripts; /za bloodmoon only shows status.
                assertNotNull(required(za, entry.getKey()).getCommand());
                assertNotSame(target.getCommand(), required(za, entry.getKey()).getCommand());
                assertTrue(required(za, entry.getKey()).getRequirement().test(null));
                continue;
            }
            assertSame(target.getCommand(), required(za, entry.getKey()).getCommand(), "/za " + entry.getKey());

            if (target.getRequirement().test(null)) {
                assertNotNull(dispatcher.parse("za " + entry.getKey(), null).getContext().getCommand(),
                        "/za " + entry.getKey() + " must run without arguments");
            }
        }
        assertSame(za.getCommand(), required(dispatcher.getRoot(), "zombieapocalypse").getCommand());
        assertNotNull(dispatcher.parse("zombieapocalypse", null).getContext().getCommand());
    }

    @Test
    void readOnlyCommandsStayPublicAndMutationsStayAdminOnly() {
        assertPublic("zdayspawn");
        assertPublic("zday");
        assertPublic("zhorde");
        assertPublic("zstats");
        assertPublic("zscaling");
        assertPublic("zblockbreak");
        assertPublic("zblockbreak", "blocks");
        assertPublic("zblockbreak", "blocks", "list");
        assertPublic("zblockbreak", "profiles");
        assertPublic("zblockbreak", "profiles", "list");
        assertPublic("zblockbreak", "duration");
        assertPublic("zblockplace");
        assertPublic("ztower");
        assertPublic("zattr");
        assertPublic("zcompat");
        assertPublic("zburn");
        assertPublic("zhunt");
        assertPublic("zhunt", "status");
        assertPublic("zhunt", "enabled");
        assertPublic("zhunt", "daycap");
        assertPublic("zdayspawn", "chance");
        assertPublic("zdayspawn", "daytime");
        assertPublic("zblockplace", "block");
        assertPublic("zcompat", "modded");
        assertPublic("zgear");
        assertPublic("zgear", "status");
        assertPublic("zgear", "list");
        assertPublic("zgear", "list", "tier");
        assertPublic("zgear", "dropchance");

        assertAdmin("zkill");
        assertAdmin("zcleanup");
        assertAdmin("zbloodmoon", "start");
        assertAdmin("zbloodmoon", "on");
        assertAdmin("zbloodmoon", "off");
        assertAdmin("zbloodmoon", "startday", "day");
        assertPublic("zbloodmoon", "startday");
        assertAdmin("zdayspawn", "nightmax", "zombies");
        assertPublic("zdayspawn", "nightmax");
        assertAdmin("zdayspawn", "bloodmoonmax", "zombies");
        assertPublic("zdayspawn", "bloodmoonmax");
        assertAdmin("zdayspawn", "on");
        assertAdmin("zdayspawn", "off");
        assertAdmin("zdayspawn", "daytime", "state");
        assertAdmin("zdayspawn", "chance", "chance");
        assertAdmin("zday", "set");
        assertAdmin("zhorde", "start");
        assertAdmin("zhorde", "stop");
        assertAdmin("zhorde", "interval", "days");
        assertAdmin("zhorde", "duration", "minutes");
        assertAdmin("zbloodmoon", "multiplier", "multiplier");
        assertAdmin("zscaling", "startday", "day");
        assertAdmin("zscaling", "maxday", "day");
        assertAdmin("zscaling", "steps", "days");
        assertAdmin("zscaling", "extrazombies", "count");
        assertAdmin("zscaling", "endless", "percent");
        assertPublic("zscaling", "endless");
        assertAdmin("zblockbreak", "events", "state");
        assertAdmin("zblockplace", "events", "state");
        assertAdmin("ztower", "events", "state");
        assertAdmin("zstats", "clear");
        assertAdmin("zblockbreak", "dayone");
        assertAdmin("zblockbreak", "blocks", "add");
        assertAdmin("zblockbreak", "blocks", "remove");
        assertAdmin("zblockbreak", "blocks", "clear");
        assertAdmin("zblockbreak", "profiles", "set");
        assertAdmin("zblockbreak", "profiles", "remove");
        assertAdmin("zblockbreak", "profiles", "clear");
        assertIntegerRange(0, 72000, "zblockbreak", "profiles", "set", "entity", "ticks");
        assertNotNull(find("zblockbreak", "profiles", "set", "entity", "ticks").getCommand());
        assertNotNull(find("zblockbreak", "profiles", "remove", "entity").getCommand());
        assertAdmin("zblockbreak", "duration", "ticks");
        assertIntegerRange(0, 72000, "zblockbreak", "duration", "ticks");
        assertAdmin("zblockplace", "block", "id");
        assertAdmin("ztower", "enabled", "state");
        assertAdmin("ztower", "unlimited");
        assertAdmin("ztower", "pose", "sit");
        assertAdmin("ztower", "pose", "stand");
        assertAdmin("ztower", "stacksize", "zombies");
        assertAdmin("ztower", "maxperplayer", "towers");
        assertAdmin("ztower", "dynamic", "state");
        assertAdmin("ztower", "offset", "blocks");
        assertAdmin("ztower", "smartdismount", "state");
        assertAdmin("ztower", "jumping", "state");
        assertAdmin("ztower", "jumpcooldown", "ticks");
        assertAdmin("ztower", "pace", "ticks");
        assertAdmin("ztower", "height", "blocks");
        assertAdmin("zattr", "set");
        assertAdmin("zattr", "toggle");
        assertAdmin("zburn", "state");
        assertAdmin("za", "preset", "casual");
        assertAdmin("za", "config", "reset");
        assertAdmin("zhunt", "on");
        assertAdmin("zhunt", "off");
        assertAdmin("zhunt", "enabled", "state");
        assertAdmin("zhunt", "babies", "state");
        assertAdmin("zhunt", "always", "state");
        assertAdmin("zhunt", "berserker", "state");
        assertAdmin("zhunt", "startday", "day");
        assertAdmin("zhunt", "cooldown", "ticks");
        assertAdmin("zhunt", "daycap", "kills");
        assertAdmin("zhunt", "totalcap", "kills");
        assertAdmin("zhunt", "followrange", "multiplier");
        assertAdmin("zhunt", "eat", "state");
        assertAdmin("zhunt", "eatcooldown", "ticks");
        assertAdmin("zhunt", "recovery", "half-hearts");
        assertAdmin("zhunt", "boostcap", "half-hearts");
        assertAdmin("zhunt", "hardbonus", "half-hearts");
        assertAdmin("zhunt", "fleshresist", "state");
        assertAdmin("zhunt", "lockticks", "ticks");
        assertAdmin("zhunt", "lockdist", "blocks");
        assertAdmin("zhunt", "persistent", "state");
        assertAdmin("zhunt", "loot", "state");
        assertAdmin("zhunt", "lootratio", "ratio");
        assertAdmin("zhunt", "leaders", "state");
        assertAdmin("zhunt", "zombifyhorses", "state");
        assertAdmin("zhunt", "zombifytamed", "state");
        assertAdmin("zhunt", "ridehorses", "state");
        assertAdmin("zhunt", "sparehorses", "state");
        assertAdmin("zgear", "add");
        assertAdmin("zgear", "remove");
        assertAdmin("zgear", "clear");
        assertAdmin("zgear", "reset");
        assertAdmin("zgear", "preview");
        assertAdmin("zgear", "dropchance", "chance");

        for (String command : List.of(
                "zdayspawn", "zhorde", "zbloodmoon", "zstats", "zscaling",
                "zblockbreak", "zblockplace", "ztower", "zattr", "zcompat")) {
            assertAdmin(command, "on");
            assertAdmin(command, "off");
        }
    }

    @Test
    void towerAndDayArgumentsExposeTheReviewedRanges() {
        assertIntegerRange(1, 72_000, "ztower", "interval", "ticks");
        assertIntegerRange(0, ConfigLimits.MAX_TOWER_STACK_SIZE, "ztower", "stacksize", "zombies");
        assertIntegerRange(0, ConfigLimits.MAX_TOWERS_PER_PLAYER, "ztower", "maxperplayer", "towers");
        assertIntegerRange(0, ConfigLimits.MAX_TOWER_HEIGHT_OFFSET, "ztower", "offset", "blocks");
        assertIntegerRange(0, ConfigLimits.MAX_TOWER_HEIGHT_LIMIT, "ztower", "height", "blocks");
        assertIntegerRange(1, 1_200, "ztower", "jumpcooldown", "ticks");
        assertIntegerRange(1, 1_200, "ztower", "pace", "ticks");
        assertIntegerRange(0, ConfigLimits.MAX_APOCALYPSE_DAY, "ztower", "startday", "day");
        assertIntegerRange(0, ConfigLimits.MAX_APOCALYPSE_DAY, "zblockbreak", "startday", "day");
        assertIntegerRange(0, ConfigLimits.MAX_APOCALYPSE_DAY, "zblockplace", "startday", "day");
        assertIntegerRange(0, ConfigLimits.MAX_APOCALYPSE_DAY, "zdayspawn", "daylightstart", "day");
        assertIntegerRange(1, ConfigLimits.MAX_APOCALYPSE_DAY, "zhorde", "interval", "days");
        assertIntegerRange(1, 10_080, "zhorde", "duration", "minutes");
        assertIntegerRange(0, ConfigLimits.MAX_APOCALYPSE_DAY, "zscaling", "startday", "day");
        assertIntegerRange(1, ConfigLimits.MAX_APOCALYPSE_DAY, "zscaling", "maxday", "day");
        assertIntegerRange(0, ConfigLimits.MAX_APOCALYPSE_DAY, "zscaling", "steps", "days");
        assertIntegerRange(0, 50, "zscaling", "extrazombies", "count");
        assertIntegerRange(1, 4, "zgear", "add", "tier");
        assertIntegerRange(1, 4, "zgear", "remove", "tier");
        assertIntegerRange(1, 4, "zgear", "preview", "tier");
        assertIntegerRange(1, 4, "zgear", "reset", "tier");
    }

    @Test
    void everyTypedArgumentProvidesTabCompletion() {
        int argumentCount = 0;
        for (CommandNode<CommandSourceStack> node : allNodes(dispatcher.getRoot())) {
            if (!(node instanceof ArgumentCommandNode<CommandSourceStack, ?> argument)) {
                continue;
            }
            argumentCount++;
            boolean hasBuiltInPlayerSuggestions = argument.getType() instanceof EntityArgument;
            assertTrue(hasBuiltInPlayerSuggestions || argument.getCustomSuggestions() != null,
                    () -> "Missing Tab completion for argument: " + argument.getName());
        }
        assertTrue(argumentCount > 0);
    }

    private void assertPublic(String... path) {
        assertTrue(find(path).getRequirement().test(null), String.join(" ", path));
    }

    private void assertAdmin(String... path) {
        assertFalse(find(path).getRequirement().test(null), String.join(" ", path));
    }

    private void assertIntegerRange(int minimum, int maximum, String... path) {
        CommandNode<CommandSourceStack> node = find(path);
        assertTrue(node instanceof ArgumentCommandNode<?, ?>, String.join(" ", path));
        Object type = ((ArgumentCommandNode<?, ?>) node).getType();
        assertTrue(type instanceof IntegerArgumentType, String.join(" ", path));
        IntegerArgumentType integer = (IntegerArgumentType) type;
        assertEquals(minimum, integer.getMinimum(), String.join(" ", path));
        assertEquals(maximum, integer.getMaximum(), String.join(" ", path));
    }

    private CommandNode<CommandSourceStack> find(String... path) {
        CommandNode<CommandSourceStack> node = dispatcher.getRoot();
        for (String part : path) {
            node = required(node, part);
        }
        return node;
    }

    private static CommandNode<CommandSourceStack> required(CommandNode<CommandSourceStack> parent, String child) {
        CommandNode<CommandSourceStack> result = parent.getChild(child);
        assertNotNull(result, () -> "Missing command node " + child + " below " + parent.getName());
        return result;
    }

    private static List<CommandNode<CommandSourceStack>> allNodes(CommandNode<CommandSourceStack> root) {
        List<CommandNode<CommandSourceStack>> nodes = new java.util.ArrayList<>();
        collect(root, nodes);
        return nodes;
    }

    private static void collect(
            CommandNode<CommandSourceStack> node,
            List<CommandNode<CommandSourceStack>> nodes) {
        for (CommandNode<CommandSourceStack> child : node.getChildren()) {
            nodes.add(child);
            collect(child, nodes);
        }
    }

}
