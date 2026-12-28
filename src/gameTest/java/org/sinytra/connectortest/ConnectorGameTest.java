package org.sinytra.connectortest;

import java.util.function.Supplier;

import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforgespi.locating.ForgeFeature;

import org.sinytra.connectortest.mixin.FlowerPotAccessor;

@GameTestHolder
@PrefixGameTestTemplate(false)
public class ConnectorGameTest implements ModInitializer, DedicatedServerModInitializer {
    private static int commonCalls;
    private static int serverCalls;
    private static MinecraftServer startedServer;

    @Override
    public void onInitialize() {
        if (!Boolean.TRUE.equals(FabricLoader.getInstance().getObjectShare().get("connector_test:prelaunch"))) {
            throw new IllegalStateException("Fabric main ran before preLaunch");
        }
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
    public static void minecraftVersionBoundary(GameTestHelper helper) {
        var connector = ModList.get().getModContainerById("connector").orElseThrow().getModInfo();
        var minecraft = connector.getDependencies().stream()
                .filter(dep -> dep.getModId().equals("minecraft"))
                .findFirst().orElseThrow().getVersionRange();
        helper.assertTrue(minecraft.containsVersion(new DefaultArtifactVersion("1.21.1")), "Rejected Minecraft 1.21.1");
        helper.assertFalse(minecraft.containsVersion(new DefaultArtifactVersion("1.21")), "Accepted Minecraft 1.21");
        helper.assertFalse(minecraft.containsVersion(new DefaultArtifactVersion("1.21.2")),
                "Accepted Minecraft 1.21.2");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void loaderMetadata(GameTestHelper helper) {
        var loader = FabricLoaderImpl.INSTANCE;
        loader.setup();
        var mod = loader.getModContainer("connector_test").orElseThrow();
        var metadata = mod.getMetadata();
        helper.assertTrue(metadata.getCustomValue("connector:active").getAsBoolean(), "Missing Connector marker");
        helper.assertTrue(mod.findPath("fabric.mod.json").isPresent(), "Missing Fabric metadata resource");
        helper.assertTrue(metadata.getDependencies().stream().anyMatch(dep -> dep.getModId().equals("fabricloader")),
                "The Fabric Loader version requirement was dropped");

        var owner = ModList.get().getModContainerById("connector_test").orElseThrow().getModInfo();
        var requirement = new ForgeFeature.Bound("fabricLoader", "[0.19.5,)", owner);
        helper.assertTrue(ForgeFeature.testFeature(Dist.DEDICATED_SERVER, requirement),
                "Missing Fabric Loader feature");
        helper.assertTrue(loader.getEntrypointContainers("main", ModInitializer.class).stream()
                .filter(entry -> entry.getProvider() == mod)
                .count() == 1, "Repeated setup duplicated the Fabric entrypoint");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void nestedOrigins(GameTestHelper helper) {
        var loader = FabricLoader.getInstance();
        var parent = loader.getModContainer("connector_test").orElseThrow();
        var child = loader.getModContainer("connector-test-child").orElseThrow();

        helper.assertTrue(parent.getOrigin().getKind() == ModOrigin.Kind.PATH, "Wrong root origin");
        helper.assertTrue(child.getMetadata().getVersion().getFriendlyString().equals("1.0.0"),
                "The newer nested copy should replace the older top-level mod");
        helper.assertTrue(parent.getContainedMods().contains(child), "Missing Fabric child");
        helper.assertTrue(child.getContainingMod().orElseThrow() == parent, "Incorrect Fabric parent");
        helper.assertTrue(child.getOrigin().getParentSubLocation().equals("META-INF/jars/fabric-child.jar"),
                "Lost the original nested jar location");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void splitPackages(GameTestHelper helper) {
        var loader = FabricLoader.getInstance();
        var parent = loader.getModContainer("connector_test").orElseThrow();
        var child = loader.getModContainer("connector-test-child").orElseThrow();

        helper.assertTrue(NestedMarker.class.getModule() == ConnectorGameTest.class.getModule(),
                "The parent and child must share the same Java package owner");
        helper.assertTrue(child.findPath("child-only.txt").isPresent(), "Missing child resource");
        helper.assertTrue(parent.findPath("child-only.txt").isEmpty(), "Child resource leaked into the parent");
        helper.assertTrue(child.findPath("connector-test.mixins.json").isEmpty(),
                "Parent mixins leaked into the child");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void nativeProviders(GameTestHelper helper) {
        var loader = FabricLoader.getInstance();
        var parent = loader.getModContainer("connector_test").orElseThrow();
        var child = loader.getModContainer("connector_test_native").orElseThrow();

        helper.assertTrue(child.getContainedMods().isEmpty(), "Inherited children from the replaced Fabric mod");
        helper.assertTrue(loader.getModContainer("native-provider").orElseThrow() == child, "Lost fabric:provides");
        helper.assertTrue(loader.getModContainer("legacy-provider").orElseThrow() == child, "Lost legacy provides");
        helper.assertTrue(parent.getContainedMods().contains(child), "Missing native child");
        helper.assertTrue(child.getContainingMod().orElseThrow() == parent, "Incorrect native parent");
        helper.assertTrue(child.getOrigin().getParentSubLocation().equals("META-INF/jars/native-child.jar"),
                "Lost the native jar location");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void restoredChildren(GameTestHelper helper) {
        var loader = FabricLoader.getInstance();
        var bundle = loader.getModContainer("playeranimator").orElseThrow();
        var leaf = loader.getModContainer("connector-test-leaf").orElseThrow();

        helper.assertTrue(leaf.getContainingMod().orElseThrow() == bundle, "Lost the restored bundle's child");
        helper.assertFalse(loader.isModLoaded("connector-client"), "A client-only dependency loaded on the server");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void nativeAliasPrecedence(GameTestHelper helper) {
        var loader = FabricLoader.getInstance();
        var provider = loader.getModContainer("player_animator").orElseThrow();
        var owner = loader.getModContainer("connector_test").orElseThrow();

        helper.assertTrue(loader.getModContainer("player-animator").orElseThrow() == provider,
                "The configured fallback displaced the native provider");
        helper.assertTrue(provider.getContainingMod().orElseThrow() == owner,
                "The second mod in the newer native jar lost its owner");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void developmentTranslations(GameTestHelper helper) {
        var id = ResourceLocation.fromNamespaceAndPath("connector_test", "argument");
        var component = Component.translatableWithFallback("connector_test.missing", "%s %s", id, null);

        helper.assertTrue(component.getString().equals("connector_test:argument null"),
                "Non-primitive translation arguments must format as they do in production");
        helper.assertFalse(TranslatableContents.isAllowedPrimitiveArgument(id),
                "Displaying the argument must not change the serialization rules");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void vanillaCreativeTab(GameTestHelper helper) throws ReflectiveOperationException {
        // Connector adds this vanilla constructor at runtime. It is absent from the NeoForge compile classpath.
        var constructor = CreativeModeTab.class.getConstructor(CreativeModeTab.Row.class, int.class,
                CreativeModeTab.Type.class, Component.class, Supplier.class,
                CreativeModeTab.DisplayItemsGenerator.class);
        Supplier<ItemStack> icon = () -> Items.STICK.getDefaultInstance();
        CreativeModeTab.DisplayItemsGenerator generator = (parameters, output) -> output.accept(Items.STICK);
        var title = Component.literal("Example");
        var tab = constructor.newInstance(CreativeModeTab.Row.TOP, 0, CreativeModeTab.Type.CATEGORY, title, icon,
                generator);
        var defaults = CreativeModeTab.builder().title(title).icon(icon).displayItems(generator).build();

        helper.assertTrue(tab.getIconItem().is(Items.STICK), "Lost the icon supplier");
        helper.assertTrue(tab.getTabsImage().equals(defaults.getTabsImage()), "Incorrect tabs image");
        helper.assertTrue(tab.getSearchBarWidth() == defaults.getSearchBarWidth(), "Wrong search bar width");
        helper.assertTrue(tab.getSlotColor() == defaults.getSlotColor(), "Wrong slot color");
        helper.assertTrue(tab.getLabelColor() == defaults.getLabelColor(), "Wrong label color");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void isolatedLaunchArguments(GameTestHelper helper) {
        var loader = FabricLoader.getInstance();
        String[] arguments = loader.getLaunchArguments(false);
        helper.assertTrue(arguments != loader.getLaunchArguments(false), "Launch arguments were shared");
        helper.assertTrue(arguments != loader.getLaunchArguments(true), "Sanitization reused the original array");
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void redirectedFlowerPotAccessor(GameTestHelper helper) {
        // NeoForge stores the plant in a supplier. The original potted field is always null.
        var pot = (FlowerPotAccessor) Blocks.POTTED_DANDELION;
        helper.assertTrue(pot.connector$getPlant() == Blocks.DANDELION, "Expected the potted dandelion");
        helper.assertTrue(pot.getPotted() == Blocks.DANDELION, "Accessor replaced the NeoForge getter");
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

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void stripsClientOnlyMixinMembers(GameTestHelper helper) {
        for (var method : ItemStack.class.getDeclaredMethods()) {
            helper.assertFalse(method.getName().endsWith("connector$clientLevel"),
                    "Client method leaked onto the server");
        }
        helper.succeed();
    }

    @GameTest(batch = "connector", template = "bastion/mobs/empty")
    public static void redirectedItemUse(GameTestHelper helper) {
        var player = helper.makeMockPlayer(GameType.CREATIVE);
        var stack = new ItemStack(Items.STICK);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);

        BlockPos position = helper.absolutePos(BlockPos.ZERO);
        var hit = new BlockHitResult(Vec3.atCenterOf(position), Direction.UP, position, false);
        var context = new UseOnContext(player, InteractionHand.MAIN_HAND, hit);

        helper.assertTrue(stack.useOn(context) == InteractionResult.CONSUME, "The Fabric useOn injection did not run");
        helper.succeed();
    }
}
