package com.rique.zombieapocalypse;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.resources.Identifier;

class ZombieClassMobsTest {

    @Test
    void includesConfiguredZombieVariantsOnly() {
        assertTrue(ZombieClassMobs.isZombieClass(Identifier.fromNamespaceAndPath("minecraft", "zombie")));
        assertTrue(ZombieClassMobs.isZombieClass(Identifier.fromNamespaceAndPath("minecraft", "husk")));
        assertTrue(ZombieClassMobs.isZombieClass(Identifier.fromNamespaceAndPath("minecraft", "drowned")));
        assertTrue(ZombieClassMobs.isZombieClass(Identifier.fromNamespaceAndPath("minecraft", "zombie_villager")));

        assertFalse(ZombieClassMobs.isZombieClass(Identifier.fromNamespaceAndPath("minecraft", "zombified_piglin")));
        assertFalse(ZombieClassMobs.isZombieClass(Identifier.fromNamespaceAndPath("minecraft", "skeleton")));
        assertFalse(ZombieClassMobs.isZombieClass(Identifier.fromNamespaceAndPath("example", "zombie")));
    }
}
