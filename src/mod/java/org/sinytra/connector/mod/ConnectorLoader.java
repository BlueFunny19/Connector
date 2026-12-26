package org.sinytra.connector.mod;

import com.mojang.logging.LogUtils;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.progress.ProgressMeter;
import net.neoforged.fml.loading.progress.StartupNotificationManager;

import org.sinytra.connector.ConnectorEarlyLoader;
import org.sinytra.connector.mod.mixin.registries.NeoForgeRegistriesSetupAccessor;

public class ConnectorLoader {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static boolean loading;
    private static boolean finishedLoading;

    public static boolean hasFinishedLoading() {
        return finishedLoading;
    }

    public static boolean isLoading() {
        return loading;
    }

    /**
     * Run Fabric entrypoints before NeoForge finishes registry setup. Report failures through
     * the FML loading screen, including the mod responsible for a failed entrypoint.
     */
    public static void load() {
        if (ConnectorEarlyLoader.hasEncounteredException()) {
            LOGGER.error("Skipping early mod loading due to previous error");
            return;
        }

        ProgressMeter progress = StartupNotificationManager.prependProgressBar("[Connector] Loading mods", 0);
        try {
            NeoForgeRegistriesSetupAccessor.invokeModifyRegistries(null);
            loading = true;

            FabricLoader loader = FabricLoader.getInstance();
            loader.invokeEntrypoints("main", ModInitializer.class, ModInitializer::onInitialize);
            if (FMLEnvironment.dist == Dist.CLIENT) {
                loader.invokeEntrypoints("client", ClientModInitializer.class,
                        ClientModInitializer::onInitializeClient);
            } else {
                loader.invokeEntrypoints("server", DedicatedServerModInitializer.class,
                        DedicatedServerModInitializer::onInitializeServer);
            }
            finishedLoading = true;
        } catch (Throwable t) {
            ConnectorEarlyLoader.addGenericLoadingException(t, "Encountered error during early mod loading");
        } finally {
            loading = false;
            progress.complete();
        }
    }
}
