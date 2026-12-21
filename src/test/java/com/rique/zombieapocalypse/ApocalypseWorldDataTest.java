package com.rique.zombieapocalypse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.storage.SavedDataStorage;

class ApocalypseWorldDataTest {

    @Test
    void migratesLegacyFileWithoutOverwritingEitherCopy(@TempDir Path folder) throws IOException {
        Identifier id = Identifier.fromNamespaceAndPath("zombieapocalypseaddon", "world_state");
        Path legacy = folder.resolve("zombieapocalypseaddon_world_state.dat");
        assertNull(ApocalypseWorldData.readLegacy(folder, id));

        CompoundTag root = new CompoundTag();
        NbtIo.writeCompressed(root, legacy);
        assertThrows(UncheckedIOException.class, () -> ApocalypseWorldData.readLegacy(folder, id));

        CompoundTag events = new CompoundTag();
        events.putBoolean("hordeActive", true);
        events.putLong("hordeEndGameTime", 98765L);
        root.put("data", events);
        NbtIo.writeCompressed(root, legacy);
        ApocalypseWorldData migrated = ApocalypseWorldData.load(ApocalypseWorldData.readLegacy(folder, id));
        assertTrue(migrated.isHordeActive());
        assertEquals(98765L, migrated.getHordeEndGameTime());
        assertEquals(-1L, migrated.getLastHordeRollDay());
        assertTrue(Files.exists(legacy));

        Path current = Files.createDirectory(folder.resolve("zombieapocalypseaddon")).resolve("world_state.dat");
        Files.createFile(current);
        assertThrows(IllegalStateException.class, () -> ApocalypseWorldData.readLegacy(folder, id));
        assertEquals(0, Files.size(current));
    }

    @Test
    void savesConvertedDataOnceAndPrefersNewStateOnRestart(@TempDir Path folder) throws IOException {
        Path original = folder.resolve("zombieapocalypseaddon_world_state.dat");
        CompoundTag events = new CompoundTag();
        events.putLong("lastHordeRollDay", 21L);
        CompoundTag root = new CompoundTag();
        root.put("data", events);
        NbtIo.writeCompressed(root, original);
        var fixer = DataFixers.getDataFixer();
        try (var storage = new SavedDataStorage(null, folder, fixer, RegistryAccess.EMPTY)) {
            var world = ApocalypseWorldData.getGlobal(storage, folder, ApocalypseWorldData.TYPE, ApocalypseWorldData::load);
            assertEquals(21L, world.getLastHordeRollDay());
            storage.saveAndJoin();
            assertTrue(Files.isRegularFile(folder.resolve("zombieapocalypseaddon/world_state.dat")));
            world.setLastHordeRollDay(45L);
        }
        try (var storage = new SavedDataStorage(null, folder, fixer, RegistryAccess.EMPTY)) {
            var world = ApocalypseWorldData.getGlobal(storage, folder, ApocalypseWorldData.TYPE, ApocalypseWorldData::load);
            assertEquals(45L, world.getLastHordeRollDay());
        }
        assertTrue(Files.isRegularFile(original));
    }

    @Test
    void resetEventScheduleStateClearsActiveAndPendingEventFlags() {
        ApocalypseWorldData data = new ApocalypseWorldData();

        data.setHordeActive(true);
        data.setHordeEndGameTime(1200L);
        data.setLastHordeRollDay(12L);
        data.setBloodMoonActive(true);
        data.setBloodMoonNightDay(12L);
        data.setForcedBloodMoonPending(true);
        data.setLastDayAnnouncementDay(12L);

        data.resetEventScheduleState();

        assertFalse(data.isHordeActive());
        assertEquals(0L, data.getHordeEndGameTime());
        assertEquals(-1L, data.getLastHordeRollDay());
        assertFalse(data.isBloodMoonActive());
        assertEquals(-1L, data.getBloodMoonNightDay());
        assertFalse(data.isForcedBloodMoonPending());
        assertEquals(-1L, data.getLastDayAnnouncementDay());
    }

    @Test
    void saveLoadRoundTripPreservesEventState() {
        ApocalypseWorldData original = new ApocalypseWorldData();
        original.setHordeActive(true);
        original.setHordeEndGameTime(123456L);
        original.setLastHordeRollDay(9L);
        original.setBloodMoonActive(true);
        original.setBloodMoonNightDay(7L);
        original.setForcedBloodMoonPending(true);
        original.setLastDayAnnouncementDay(4L);

        ApocalypseWorldData loaded = ApocalypseWorldData.CODEC.parse(NbtOps.INSTANCE,
                ApocalypseWorldData.CODEC.encodeStart(NbtOps.INSTANCE, original).getOrThrow()).getOrThrow();

        assertTrue(loaded.isHordeActive());
        assertEquals(123456L, loaded.getHordeEndGameTime());
        assertEquals(9L, loaded.getLastHordeRollDay());
        assertTrue(loaded.isBloodMoonActive());
        assertEquals(7L, loaded.getBloodMoonNightDay());
        assertTrue(loaded.isForcedBloodMoonPending());
        assertEquals(4L, loaded.getLastDayAnnouncementDay());
    }

    @Test
    void loadAppliesDefaultsForMissingAndLegacyKeys() {
        ApocalypseWorldData loaded = ApocalypseWorldData.load(new CompoundTag());

        assertFalse(loaded.isHordeActive());
        assertEquals(0L, loaded.getHordeEndGameTime());
        assertEquals(-1L, loaded.getLastHordeRollDay());
        assertFalse(loaded.isBloodMoonActive());
        assertEquals(-1L, loaded.getBloodMoonNightDay());
        assertFalse(loaded.isForcedBloodMoonPending());
        assertEquals(-1L, loaded.getLastDayAnnouncementDay());
    }

    @Test
    void loadToleratesWrongValueTypes() {
        CompoundTag tag = new CompoundTag();
        tag.putString("hordeActive", "yes");
        tag.putString("hordeEndGameTime", "not-a-number");
        tag.putString("lastHordeRollDay", "not-a-number");
        tag.putString("bloodMoonActive", "yes");
        tag.putString("bloodMoonNightDay", "not-a-number");
        tag.putString("forcedBloodMoonPending", "yes");
        tag.putString("lastDayAnnouncementDay", "not-a-number");

        ApocalypseWorldData loaded = ApocalypseWorldData.load(tag);

        assertFalse(loaded.isHordeActive());
        assertEquals(0L, loaded.getHordeEndGameTime());
        assertEquals(0L, loaded.getLastHordeRollDay());
        assertFalse(loaded.isBloodMoonActive());
        assertEquals(0L, loaded.getBloodMoonNightDay());
        assertFalse(loaded.isForcedBloodMoonPending());
        assertEquals(0L, loaded.getLastDayAnnouncementDay());
    }
}
