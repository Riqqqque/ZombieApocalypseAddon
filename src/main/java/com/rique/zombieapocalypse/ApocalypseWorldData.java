package com.rique.zombieapocalypse;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.function.Function;

import com.mojang.serialization.Codec;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.SavedDataStorage;

/**
 * Persistent world state for horde and blood moon systems.
 */
public class ApocalypseWorldData extends SavedData {

    static final Codec<ApocalypseWorldData> CODEC = CompoundTag.CODEC.xmap(ApocalypseWorldData::load, ApocalypseWorldData::save);
    static final SavedDataType<ApocalypseWorldData> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath(ZombieApocalypseAddon.MODID, "world_state"), ApocalypseWorldData::new, CODEC);

    private boolean hordeActive;
    private long hordeEndGameTime;
    private long lastHordeRollDay = -1L;

    private boolean bloodMoonActive;
    private long bloodMoonNightDay = -1L;
    private boolean forcedBloodMoonPending;
    private long lastDayAnnouncementDay = -1L;

    public static ApocalypseWorldData get(MinecraftServer server) {
        return getGlobal(server, TYPE, ApocalypseWorldData::load);
    }

    static <T extends SavedData> T getGlobal(MinecraftServer server, SavedDataType<T> type,
            Function<CompoundTag, T> load) {
        return getGlobal(server.getDataStorage(), server.getWorldPath(LevelResource.DATA), type, load);
    }

    static <T extends SavedData> T getGlobal(SavedDataStorage storage, Path folder, SavedDataType<T> type,
            Function<CompoundTag, T> load) {
        T current = storage.get(type);
        if (current != null) return current;

        CompoundTag legacy = readLegacy(folder, type.id());
        if (legacy == null) return storage.computeIfAbsent(type);

        T migrated = load.apply(legacy);
        storage.set(type, migrated);
        return migrated;
    }

    // The vanilla file fixer moves known vanilla files only. Leave the old mod file intact for rollback.
    static CompoundTag readLegacy(Path folder, Identifier id) {
        Path current = id.withSuffix(".dat").resolveAgainst(folder);
        if (!Files.notExists(current, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("Cannot load existing " + id + " data. Refusing to replace it.");
        }
        Path legacy = folder.resolve(id.getNamespace() + "_" + id.getPath() + ".dat");
        if (Files.notExists(legacy, LinkOption.NOFOLLOW_LINKS)) return null;

        try (var stream = Files.newInputStream(legacy, LinkOption.NOFOLLOW_LINKS)) {
            return NbtIo.readCompressed(stream, NbtAccounter.create(64L * 1024 * 1024))
                    .getCompound("data").orElseThrow(() -> new IOException("Missing saved data for " + id));
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot migrate " + id + " saved data", ex);
        }
    }

    public static ApocalypseWorldData load(CompoundTag tag) {
        ApocalypseWorldData data = new ApocalypseWorldData();
        data.hordeActive = tag.getBooleanOr("hordeActive", false);
        data.hordeEndGameTime = tag.getLongOr("hordeEndGameTime", 0L);
        data.lastHordeRollDay = tag.contains("lastHordeRollDay") ? tag.getLongOr("lastHordeRollDay", 0L) : -1L;

        data.bloodMoonActive = tag.getBooleanOr("bloodMoonActive", false);
        data.bloodMoonNightDay = tag.contains("bloodMoonNightDay") ? tag.getLongOr("bloodMoonNightDay", 0L) : -1L;
        data.forcedBloodMoonPending = tag.getBooleanOr("forcedBloodMoonPending", false);
        data.lastDayAnnouncementDay = tag.contains("lastDayAnnouncementDay") ? tag.getLongOr("lastDayAnnouncementDay", 0L) : -1L;
        return data;
    }

    private CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("hordeActive", hordeActive);
        tag.putLong("hordeEndGameTime", hordeEndGameTime);
        tag.putLong("lastHordeRollDay", lastHordeRollDay);

        tag.putBoolean("bloodMoonActive", bloodMoonActive);
        tag.putLong("bloodMoonNightDay", bloodMoonNightDay);
        tag.putBoolean("forcedBloodMoonPending", forcedBloodMoonPending);
        tag.putLong("lastDayAnnouncementDay", lastDayAnnouncementDay);
        return tag;
    }

    public boolean isHordeActive() {
        return hordeActive;
    }

    public void setHordeActive(boolean hordeActive) {
        if (this.hordeActive == hordeActive) return;
        this.hordeActive = hordeActive;
        setDirty();
    }

    public long getHordeEndGameTime() {
        return hordeEndGameTime;
    }

    public void setHordeEndGameTime(long hordeEndGameTime) {
        if (this.hordeEndGameTime == hordeEndGameTime) return;
        this.hordeEndGameTime = hordeEndGameTime;
        setDirty();
    }

    public long getLastHordeRollDay() {
        return lastHordeRollDay;
    }

    public void setLastHordeRollDay(long lastHordeRollDay) {
        if (this.lastHordeRollDay == lastHordeRollDay) return;
        this.lastHordeRollDay = lastHordeRollDay;
        setDirty();
    }

    public boolean isBloodMoonActive() {
        return bloodMoonActive;
    }

    public void setBloodMoonActive(boolean bloodMoonActive) {
        if (this.bloodMoonActive == bloodMoonActive) return;
        this.bloodMoonActive = bloodMoonActive;
        setDirty();
    }

    public long getBloodMoonNightDay() {
        return bloodMoonNightDay;
    }

    public void setBloodMoonNightDay(long bloodMoonNightDay) {
        if (this.bloodMoonNightDay == bloodMoonNightDay) return;
        this.bloodMoonNightDay = bloodMoonNightDay;
        setDirty();
    }

    public boolean isForcedBloodMoonPending() {
        return forcedBloodMoonPending;
    }

    public void setForcedBloodMoonPending(boolean forcedBloodMoonPending) {
        if (this.forcedBloodMoonPending == forcedBloodMoonPending) return;
        this.forcedBloodMoonPending = forcedBloodMoonPending;
        setDirty();
    }

    public long getLastDayAnnouncementDay() {
        return lastDayAnnouncementDay;
    }

    public void setLastDayAnnouncementDay(long lastDayAnnouncementDay) {
        if (this.lastDayAnnouncementDay == lastDayAnnouncementDay) return;
        this.lastDayAnnouncementDay = lastDayAnnouncementDay;
        setDirty();
    }

    public void resetEventScheduleState() {
        boolean changed = false;

        if (hordeActive) {
            hordeActive = false;
            changed = true;
        }
        if (hordeEndGameTime != 0L) {
            hordeEndGameTime = 0L;
            changed = true;
        }
        if (lastHordeRollDay != -1L) {
            lastHordeRollDay = -1L;
            changed = true;
        }

        if (bloodMoonActive) {
            bloodMoonActive = false;
            changed = true;
        }
        if (bloodMoonNightDay != -1L) {
            bloodMoonNightDay = -1L;
            changed = true;
        }
        if (forcedBloodMoonPending) {
            forcedBloodMoonPending = false;
            changed = true;
        }
        if (lastDayAnnouncementDay != -1L) {
            lastDayAnnouncementDay = -1L;
            changed = true;
        }

        if (changed) {
            setDirty();
        }
    }
}
