package com.rique.zombieapocalypse;

import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLPaths;

@Mod(ZombieApocalypseAddon.MODID)
public class ZombieApocalypseAddon {
    public static final String MODID = "zombieapocalypseaddon";

    @SuppressWarnings({"deprecation", "removal"})
    public ZombieApocalypseAddon() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        modEventBus.addListener(this::onConfigLoading);
        modEventBus.addListener(this::onConfigReloading);
        // Runs before the loader reads the file, so one broken line cannot stop the game from starting.
        ConfigRepair.repairBeforeLoad(FMLPaths.CONFIGDIR.get().resolve(MODID + "-common.toml"));
        // This is the config-registration API shared by Forge and NeoForge 1.20.1.
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, Config.COMMON_SPEC);
    }

    private void onConfigLoading(ModConfigEvent.Loading event) {
        Config.bind(event.getConfig());
        if (event.getConfig().getSpec() == Config.COMMON_SPEC) {
            Config.startWatching(event.getConfig());
            Config.normalizeLoaded(event.getConfig());
            ConfigGuard.loaded(event.getConfig().getFullPath());
        }
    }

    private void onConfigReloading(ModConfigEvent.Reloading event) {
        Config.reloaded(event.getConfig());
        if (event.getConfig().getSpec() == Config.COMMON_SPEC) {
            ConfigGuard.reloaded(event.getConfig().getFullPath());
        }
    }
}
