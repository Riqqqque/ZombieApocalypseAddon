package com.rique.zombieapocalypse;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLPaths;

@Mod(ZombieApocalypseAddon.MODID)
public class ZombieApocalypseAddon {
    public static final String MODID = "zombieapocalypseaddon";

    public ZombieApocalypseAddon(IEventBus modEventBus, ModContainer modContainer) {
        modEventBus.addListener(this::onConfigLoading);
        modEventBus.addListener(this::onConfigReloading);
        // Runs before the loader reads the file, so one broken line cannot reset every setting.
        ConfigRepair.repairBeforeLoad(FMLPaths.CONFIGDIR.get().resolve(MODID + "-common.toml"));
        modContainer.registerConfig(ModConfig.Type.LOCAL, Config.COMMON_SPEC, MODID + "-common.toml");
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
