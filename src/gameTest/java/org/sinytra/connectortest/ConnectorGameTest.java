package org.sinytra.connectortest;

import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;

import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder
@PrefixGameTestTemplate(false)
public class ConnectorGameTest implements ModInitializer, DedicatedServerModInitializer {
    private static int commonCalls;
    private static int serverCalls;
    private static MinecraftServer startedServer;

    @Override
    public void onInitialize() {
        commonCalls++;
        ServerLifecycleEvents.SERVER_STARTED.register(server -> startedServer = server);
    }

    @Override
    public void onInitializeServer() {
        serverCalls++;
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void fabricEntrypoints(GameTestHelper helper) {
        helper.assertTrue(commonCalls == 1, "Expected exactly one Fabric main entrypoint call");
        helper.assertTrue(serverCalls == 1, "Expected exactly one dedicated server entrypoint call");
        helper.assertTrue(startedServer == helper.getLevel().getServer(), "Missing Fabric server lifecycle event");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void intermediaryMapping(GameTestHelper helper) {
        var loader = FabricLoader.getInstance();
        helper.assertTrue(loader.isModLoaded("connector_test"), "Fabric did not register the test mod");

        String itemStack = loader.getMappingResolver().mapClassName("intermediary", "net.minecraft.class_1799");
        helper.assertTrue(itemStack.equals(ItemStack.class.getName()), "Unexpected runtime name " + itemStack);
        helper.succeed();
    }
}
