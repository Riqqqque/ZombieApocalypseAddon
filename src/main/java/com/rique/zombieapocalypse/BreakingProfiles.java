package com.rique.zombieapocalypse;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/** Exact entity IDs only. Keep profiles for mods that are temporarily absent. */
public final class BreakingProfiles {
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Pattern TICKS = Pattern.compile("[0-9]{1,5}");
    private static final int MAX_TICKS = 72000;

    private final Map<String, Integer> durations;
    private final boolean hasInvalidEntries;

    private BreakingProfiles(Map<String, Integer> durations, boolean hasInvalidEntries) {
        this.durations = Collections.unmodifiableMap(durations);
        this.hasInvalidEntries = hasInvalidEntries;
    }

    public static BreakingProfiles parse(String value) {
        Map<String, Integer> durations = new LinkedHashMap<>();
        boolean invalid = false;
        for (String entry : value.split(",")) {
            if (entry.isBlank()) {
                continue;
            }
            int separator = entry.indexOf('=');
            String id = separator < 0 ? "" : entry.substring(0, separator).strip();
            String ticks = entry.substring(separator + 1).strip();
            if (!ID.matcher(id).matches() || !TICKS.matcher(ticks).matches()) {
                invalid = true;
                continue;
            }
            int duration = Integer.parseInt(ticks);
            if (duration > MAX_TICKS) {
                invalid = true;
                continue;
            }
            durations.put(id, duration);
        }
        return new BreakingProfiles(durations, invalid);
    }

    public int duration(String id, int fallback) {
        return durations.getOrDefault(id, fallback);
    }

    public Set<String> ids() {
        return durations.keySet();
    }

    public String edit(String id, Integer ticks) {
        if (hasInvalidEntries) {
            throw new IllegalArgumentException("Fix invalid entries in zombieBlockBreakingProfiles or clear the profiles first.");
        }
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Use an exact entity ID such as minecraft:zombie.");
        }
        Map<String, Integer> updated = new LinkedHashMap<>(durations);
        if (ticks == null) {
            if (updated.remove(id) == null) {
                throw new IllegalArgumentException(id + " has no breaking profile.");
            }
        } else {
            if (ticks < 0 || ticks > MAX_TICKS) {
                throw new IllegalArgumentException("Duration must be between 0 and 72000 ticks.");
            }
            updated.put(id, ticks);
        }
        StringJoiner result = new StringJoiner(",");
        updated.forEach((key, value) -> result.add(key + "=" + value));
        return result.toString();
    }

    public String describe() {
        StringJoiner result = new StringJoiner(", ").setEmptyValue("none");
        durations.forEach((id, ticks) -> result.add(id + " = " + ticks + " ticks"));
        return result + (hasInvalidEntries ? " (invalid entries ignored)" : "");
    }
}
