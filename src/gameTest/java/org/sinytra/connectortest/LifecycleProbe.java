package org.sinytra.connectortest;

import java.util.ArrayList;
import java.util.List;

import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;

public final class LifecycleProbe implements ModInitializer, DedicatedServerModInitializer {
    private static final String PRELAUNCH_COUNT = "connector_test:prelaunch_count";
    private static final List<String> CALLS = new ArrayList<>();
    private static Object prelaunchCallsAtMain;
    private static MinecraftServer startedServer;

    @Override
    public void onInitialize() {
        prelaunchCallsAtMain = FabricLoader.getInstance().getObjectShare().get(PRELAUNCH_COUNT);
        CALLS.add("main");
    }

    @Override
    public void onInitializeServer() {
        CALLS.add("server");
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            startedServer = server;
            CALLS.add("server started");
        });
    }

    static void assertStarted(GameTestHelper helper) {
        helper.assertTrue(Integer.valueOf(1).equals(prelaunchCallsAtMain),
                "Fabric preLaunch must run exactly once before main");
        helper.assertTrue(CALLS.equals(List.of("main", "server", "server started")),
                "Fabric startup callbacks were missing, repeated, or out of order: " + CALLS);
        helper.assertTrue(startedServer == helper.getLevel().getServer(),
                "Fabric SERVER_STARTED delivered a different server from the test level");
    }

    public static final class PreLaunch implements PreLaunchEntrypoint {
        @Override
        public void onPreLaunch() {
            // Keep Minecraft classes out of preLaunch while Launchpad is still preparing mixins.
            var share = FabricLoader.getInstance().getObjectShare();
            var count = share.get(PRELAUNCH_COUNT);
            share.put(PRELAUNCH_COUNT, count instanceof Integer calls ? calls + 1 : 1);
        }
    }
}
