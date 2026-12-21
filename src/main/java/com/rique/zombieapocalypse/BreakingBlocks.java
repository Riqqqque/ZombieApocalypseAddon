package com.rique.zombieapocalypse;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Only an empty setting removes the filter. Unknown IDs survive pack changes. */
public record BreakingBlocks(boolean unrestricted, Set<String> ids) {

    public static BreakingBlocks parse(String value) {
        Set<String> ids = new LinkedHashSet<>();
        for (String part : value.split(",")) {
            String id = part.strip();
            if (!id.isEmpty()) {
                ids.add(id);
            }
        }
        return new BreakingBlocks(value.isBlank(), Collections.unmodifiableSet(ids));
    }

    public boolean allows(String registeredId) {
        return unrestricted || ids.contains(registeredId);
    }

    public String edit(String id, boolean add) {
        Set<String> updated = new LinkedHashSet<>(ids);
        if (add ? !updated.add(id) : !updated.remove(id)) {
            throw new IllegalArgumentException(id + (add ? " is already listed." : " is not listed."));
        }
        return String.join(",", updated);
    }

    public String describe() {
        if (unrestricted) {
            return "all eligible blocks";
        }
        return ids.isEmpty() ? "none (check the block IDs)" : String.join(", ", ids);
    }
}
