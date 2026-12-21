package com.rique.zombieapocalypse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlParser;

class ConfigRepairTest {

    private static final String FILE = String.join("\n",
            "# Zombie Apocalypse",
            "[animalhunting]",
            "\t# Master switch",
            "\tenableAnimalHunting = true",
            "\thuntStartDay = 30",
            "",
            "[blockplacing]",
            "\tenableZombieBlockPlacing = true",
            "\tzombieBlockPlacingBlock = \"minecraft:cobblestone\"",
            "\tzombieBlockPlacingMaxTargetDistance = 64",
            "",
            "[scaling]",
            "\ttier1Gear = [",
            "\t\t\"minecraft:leather_helmet\",",
            "\t\t\"minecraft:wooden_sword\"",
            "\t]",
            "\tmaxScalingDay = 50",
            "");

    @Test
    void aFileThatParsesIsLeftAlone() {
        assertNull(ConfigRepair.repair(FILE));
    }

    @Test
    void missingAndQuotedBlockListsNeedNoStartupRepair() {
        String old = "[blockbreaking]\nenableZombieBlockBreaking = true\n";
        assertNull(ConfigRepair.repair(old));
        assertNull(ConfigRepair.repair(old + "zombieBlockBreakingAllowedBlocks = \"\""));
        assertNull(ConfigRepair.repair(old + "zombieBlockBreakingAllowedBlocks = 'minecraft:glass, pack:planks'"));
        assertNull(ConfigRepair.repair(old + "[other]\nzombieBlockBreakingAllowedBlocks = false"));
    }

    @Test
    void unsafeBlockListsAreRestrictedAndBackedUpAtStartup(@TempDir Path dir) throws Exception {
        Path config = dir.resolve("common.toml");
        String key = "zombieBlockBreakingAllowedBlocks";
        for (String value : List.of("minecraft:glass", "false", "73", "[\r\n 'minecraft:glass'\r\n]", "\"unfinished")) {
            String text = "[blockbreaking] # siege\r\n\tenableZombieBlockBreaking = true\r\n\t" + key + " = " + value
                    + "\r\n\tzombieBlockBreakingDuration = 80\r\n[other]\r\n" + key + " = false\r\n";
            Files.writeString(config, text);
            ConfigRepair.repairBeforeLoad(config);

            assertEquals(text, Files.readString(dir.resolve("common.toml.broken")));
            String saved = Files.readString(config);
            CommentedConfig parsed = new TomlParser().parse(saved);
            assertEquals("minecraft:air", parsed.get("blockbreaking." + key));
            assertEquals(true, parsed.get("blockbreaking.enableZombieBlockBreaking"));
            assertEquals(80, (int) parsed.<Integer>get("blockbreaking.zombieBlockBreakingDuration"));
            assertEquals(false, parsed.get("other." + key));
            assertNull(ConfigRepair.repair(saved));
            String notice = ConfigRepair.takeNotice();
            assertNotNull(notice);
            assertTrue(notice.contains("line 3") && notice.contains("minecraft:air") && notice.contains("common.toml.broken"));
            assertNull(ConfigRepair.takeNotice());
        }
    }

    @Test
    void anUnquotedValueOnlyTurnsOffItsOwnLine() {
        String broken = FILE.replace("\"minecraft:cobblestone\"", "minecraft:cobblestone");
        ConfigRepair.Repair repair = ConfigRepair.repair(broken);

        assertNotNull(repair);
        assertEquals(List.of(9), repair.disabledLines());
        CommentedConfig parsed = new TomlParser().parse(repair.text());
        assertEquals(true, parsed.get("animalhunting.enableAnimalHunting"));
        assertEquals(30, (int) parsed.<Integer>get("animalhunting.huntStartDay"));
        assertEquals(true, parsed.get("blockplacing.enableZombieBlockPlacing"));
        assertEquals(64, (int) parsed.<Integer>get("blockplacing.zombieBlockPlacingMaxTargetDistance"));
        assertNull(parsed.get("blockplacing.zombieBlockPlacingBlock"));
        assertEquals(2, parsed.<List<?>>get("scaling.tier1Gear").size());
        assertTrue(repair.text().contains(ConfigRepair.MARKER + "\tzombieBlockPlacingBlock = minecraft:cobblestone"));
    }

    @Test
    void fullWidthCharactersAndDuplicateKeysAreFound() {
        String broken = FILE.replace("huntStartDay = 30", "huntStartDay ＝ 30")
                + "[animalhunting]\n\tenableAnimalHunting = false\n";
        ConfigRepair.Repair repair = ConfigRepair.repair(broken);

        assertNotNull(repair);
        CommentedConfig parsed = new TomlParser().parse(repair.text());
        assertEquals(true, parsed.get("animalhunting.enableAnimalHunting"));
        assertEquals(true, parsed.get("blockplacing.enableZombieBlockPlacing"));
        assertEquals(50, (int) parsed.<Integer>get("scaling.maxScalingDay"));
    }

    @Test
    void aListThatNeverClosesStopsAtTheNextSetting() {
        String broken = FILE.replace("\t\t\"minecraft:wooden_sword\"\n\t]", "\t\t\"minecraft:wooden_sword\"");
        ConfigRepair.Repair repair = ConfigRepair.repair(broken);

        assertNotNull(repair);
        CommentedConfig parsed = new TomlParser().parse(repair.text());
        assertEquals(50, (int) parsed.<Integer>get("scaling.maxScalingDay"));
        assertEquals(true, parsed.get("animalhunting.enableAnimalHunting"));
    }

    @Test
    void windowsLineEndingsAreKept() {
        String broken = FILE.replace("\"minecraft:cobblestone\"", "minecraft:cobblestone").replace("\n", "\r\n");
        ConfigRepair.Repair repair = ConfigRepair.repair(broken);

        assertNotNull(repair);
        assertEquals(broken.split("\r\n", -1).length, repair.text().split("\r\n", -1).length);
    }

    @Test
    void repairBeforeLoadKeepsTheOriginalAndExplainsWhatChanged(@TempDir Path dir) throws Exception {
        Path config = dir.resolve("zombieapocalypseaddon-common.toml");
        String broken = FILE.replace("\"minecraft:cobblestone\"", "minecraft:cobblestone");
        Files.writeString(config, broken, StandardCharsets.UTF_8);

        ConfigRepair.repairBeforeLoad(config);

        assertEquals(broken, Files.readString(dir.resolve("zombieapocalypseaddon-common.toml.broken")));
        assertTrue(ConfigRepair.parses(Files.readString(config)));
        String notice = ConfigRepair.takeNotice();
        assertNotNull(notice);
        assertTrue(notice.contains("line 9 (zombieBlockPlacingBlock = minecraft:cobblestone)"), notice);
        assertNull(ConfigRepair.takeNotice());
    }

    @Test
    void aByteOrderMarkIsRemovedWithoutTurningAnyLineOff(@TempDir Path dir) throws Exception {
        Path config = dir.resolve("zombieapocalypseaddon-common.toml");
        byte[] text = FILE.getBytes(StandardCharsets.UTF_8);
        byte[] withMark = new byte[text.length + 3];
        withMark[0] = (byte) 0xEF;
        withMark[1] = (byte) 0xBB;
        withMark[2] = (byte) 0xBF;
        System.arraycopy(text, 0, withMark, 3, text.length);
        Files.write(config, withMark);
        ConfigRepair.takeNotice();

        ConfigRepair.repairBeforeLoad(config);

        assertEquals(FILE, Files.readString(config));
        assertTrue(Files.notExists(dir.resolve("zombieapocalypseaddon-common.toml.broken")));
        assertNull(ConfigRepair.takeNotice());
        assertEquals(false, ConfigRepair.stripByteOrderMark(config));
    }

    @Test
    void brokenLinesNamesTheLineWithoutChangingTheFile(@TempDir Path dir) throws Exception {
        Path config = dir.resolve("zombieapocalypseaddon-common.toml");
        String broken = FILE.replace("huntStartDay = 30", "huntStartDay = 30 days");
        Files.writeString(config, broken, StandardCharsets.UTF_8);

        assertEquals("line 5 (huntStartDay = 30 days)", ConfigRepair.brokenLines(config));
        assertEquals(broken, Files.readString(config));
        Files.writeString(config, FILE, StandardCharsets.UTF_8);
        assertNull(ConfigRepair.brokenLines(config));
    }

    @Test
    void repairBeforeLoadIgnoresMissingAndHealthyFiles(@TempDir Path dir) throws Exception {
        ConfigRepair.repairBeforeLoad(dir.resolve("missing.toml"));
        Path healthy = dir.resolve("healthy.toml");
        Files.writeString(healthy, FILE, StandardCharsets.UTF_8);

        ConfigRepair.repairBeforeLoad(healthy);

        assertEquals(FILE, Files.readString(healthy));
        assertTrue(Files.notExists(dir.resolve("healthy.toml.broken")));
    }
}
