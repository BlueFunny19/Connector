package org.sinytra.connectortest;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.piglin.PiglinAi;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.world.BiomeModifier;
import net.neoforged.neoforge.common.world.ModifiableBiomeInfo;

public final class ConnectorGameTests {
    private static final String ROOT_ID = "connector_test";
    private static final String NESTED_ID = "connector_test_nested";
    private static final String ORIGIN_RESOURCE = "assets/connector_test/fixture-origin.txt";

    @GameTest
    public void fabricServerLifecycle(GameTestHelper helper) {
        LifecycleProbe.assertStarted(helper);
        helper.succeed();
    }

    @GameTest
    public void transformedMetadataKeepsAliases(GameTestHelper helper) {
        FabricLoader loader = FabricLoader.getInstance();
        ModContainer root = requireMod(ROOT_ID);
        ModContainer nested = requireMod(NESTED_ID);

        var marker = root.getMetadata().getCustomValue("connector:active");
        helper.assertTrue(marker != null && marker.getAsBoolean(), "Connector did not mark the installed Fabric jar");
        helper.assertTrue(NESTED_ID.equals(nested.getMetadata().getId()) && ModList.get().isLoaded(NESTED_ID),
                "The nested Fabric ID was not normalized for NeoForge");
        helper.assertTrue(loader.getModContainer("connector-test-nested").orElse(null) == nested,
                "Normalizing the nested ID lost the original Fabric ID");
        helper.assertTrue(loader.getModContainer("connector-test-nested-api").orElse(null) == nested,
                "Adding the original Fabric ID replaced a declared provides alias");
        helper.succeed();
    }

    @GameTest
    public void nestedJarHasIndependentResources(GameTestHelper helper) throws IOException {
        ModContainer nested = requireMod(NESTED_ID);
        var marker = nested.getMetadata().getCustomValue("connector:active");
        helper.assertTrue(marker != null && marker.getAsBoolean(),
                "Connector did not transform the embedded Fabric jar");
        helper.assertTrue("nested-server".equals(readOrigin(nested)), "Nested mod resolved its parent's resource");
        helper.assertTrue("root".equals(readOrigin(requireMod(ROOT_ID))), "Nested mod shadowed its parent's resource");
        helper.succeed();
    }

    @GameTest
    public void clientOnlyNestedJarIsFiltered(GameTestHelper helper) {
        helper.assertTrue(requireMod(ROOT_ID).findPath("META-INF/jars/nested-client.jar").isPresent(),
                "The client-only fixture was not included in the test jar");
        FabricLoader loader = FabricLoader.getInstance();
        helper.assertFalse(loader.isModLoaded("connector-test-client") || loader.isModLoaded("connector_test_client")
                || ModList.get().isLoaded("connector_test_client"),
                "The embedded client-only mod leaked into the server");
        helper.succeed();
    }

    @GameTest
    public void itemUseRetargetKeepsPlacementUpdates(GameTestHelper helper) {
        BlockPos customSupport = new BlockPos(1, 1, 1);
        BlockPos lamp = customSupport.above().east();
        helper.setBlock(customSupport, Blocks.POLISHED_ANDESITE);
        helper.setBlock(lamp, Blocks.REDSTONE_LAMP);

        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        ItemStack overridden = new ItemStack(Items.COBBLESTONE, 2);
        InteractionResult result = useOnTop(helper, player, overridden, customSupport);
        helper.assertTrue(result == InteractionResult.CONSUME, "The retargeted mixin result was lost on the server");
        helper.assertBlockPresent(Blocks.REDSTONE_BLOCK, customSupport.above());
        helper.assertTrue(helper.getBlockState(lamp).getValue(RedstoneLampBlock.LIT),
                "The retargeted placement did not notify its redstone neighbor");
        helper.assertTrue(overridden.getCount() == 2, "Vanilla placement consumed the stack after mixin cancellation");

        BlockPos vanillaSupport = new BlockPos(4, 1, 1);
        helper.setBlock(vanillaSupport, Blocks.STONE);
        ItemStack vanilla = new ItemStack(Items.COBBLESTONE, 2);
        helper.assertTrue(useOnTop(helper, player, vanilla, vanillaSupport).consumesAction(),
                "The retargeted mixin blocked an unrelated placement");
        helper.assertBlockPresent(Blocks.COBBLESTONE, vanillaSupport.above());
        helper.assertTrue(vanilla.getCount() == 1, "Unrelated placement did not consume exactly one block");
        helper.succeed();
    }

    @GameTest
    public void redirectedBiomeFieldIsWritable(GameTestHelper helper) {
        Biome biome = new Biome.BiomeBuilder()
                .hasPrecipitation(false)
                .temperature(0.5F)
                .downfall(0.5F)
                .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).build())
                .generationSettings(new BiomeGenerationSettings.PlainBuilder().build())
                .build();
        var replacement = EnvironmentAttributeMap.builder().set(EnvironmentAttributes.FOG_END_DISTANCE, 64.0F).build();
        BiomeFieldFixture.write(biome, replacement);
        helper.assertTrue(BiomeFieldFixture.read(biome) == replacement, "Translated field read missed the first write");
        helper.assertTrue(biome.getAttributes() == replacement, "Biome.getAttributes() missed the first write");

        // Run NeoForge's real modifier pipeline without changing the level's biome registry.
        var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
        var key = ResourceKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath(ROOT_ID, "attribute_write"));
        var holder = Registry.registerForHolder(registry, key, biome);
        registry.freeze();
        var info = biome.modifiableBiomeInfo();
        var original = info.getOriginalBiomeInfo();
        info.applyBiomeModifiers(holder, List.of(new BiomeModifier() {
            @Override
            public void modify(RegistryAccess registries, Holder<Biome> target, Phase phase,
                    ModifiableBiomeInfo.BiomeInfo.Builder builder) {
                if (phase == Phase.MODIFY) {
                    builder.getSpecialEffects().waterColor(0x13579b);
                }
            }

            @Override
            public MapCodec<? extends BiomeModifier> codec() {
                return MapCodec.unit(this);
            }
        }), helper.getLevel().registryAccess());
        helper.assertTrue(biome.getWaterColor() == 0x13579b,
                "The early write prevented the native modifier from running");
        helper.assertTrue(biome.getAttributes().applyModifier(EnvironmentAttributes.FOG_END_DISTANCE, 0.0F) == 64.0F,
                "Native modifiers did not retain the early attribute write");

        var modified = info.get();
        BiomeFieldFixture.write(biome, EnvironmentAttributeMap.EMPTY);
        helper.assertTrue(BiomeFieldFixture.read(biome) == EnvironmentAttributeMap.EMPTY,
                "Translated field read missed the second write");
        helper.assertTrue(biome.getAttributes() == EnvironmentAttributeMap.EMPTY,
                "Biome.getAttributes() missed the second write");
        helper.assertTrue(
                biome.getWaterColor() == 0x13579b && info.get().climateSettings() == modified.climateSettings()
                        && biome.getGenerationSettings() == modified.generationSettings(),
                "The second write replaced unrelated biome settings");
        helper.assertTrue(info.getOriginalBiomeInfo() == original,
                "The second write changed NeoForge's original snapshot");
        helper.succeed();
    }

    @GameTest
    public void piglinBarterKeepsCurrencyHooks(GameTestHelper helper) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        assertPiglinOffer(helper, player, new ItemStack(Items.GOLD_INGOT), true);
        assertPiglinOffer(helper, player, new ItemStack(Items.COBBLESTONE), false);
        assertPiglinOffer(helper, player, new ItemStack(Items.STICK), true);
        assertPiglinOffer(helper, player, new ItemStack(Items.COPPER_INGOT), true);
        assertPiglinOffer(helper, player, new ItemStack(Items.SNOWBALL, 2), true);
        assertPiglinOffer(helper, player, new ItemStack(Items.SNOWBALL), false);
        helper.succeed();
    }

    private static InteractionResult useOnTop(GameTestHelper helper, Player player, ItemStack stack, BlockPos support) {
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        BlockPos absoluteSupport = helper.absolutePos(support);
        Vec3 hit = Vec3.atCenterOf(absoluteSupport).add(0, 0.5, 0);
        return stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(hit, Direction.UP, absoluteSupport, false)));
    }

    private static void assertPiglinOffer(GameTestHelper helper, Player player, ItemStack stack, boolean accepted) {
        var piglin = helper.spawnWithNoFreeWill(EntityTypes.PIGLIN, new BlockPos(1, 1, 1));
        piglin.setBaby(false);
        var item = stack.getItem();
        int originalCount = stack.getCount();
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);

        var result = PiglinAi.mobInteract(helper.getLevel(), piglin, player, InteractionHand.MAIN_HAND);

        String offer = originalCount + " " + item;
        helper.assertTrue(result.consumesAction() == accepted, "Unexpected barter interaction for " + offer);
        helper.assertTrue(
                player.getItemInHand(InteractionHand.MAIN_HAND).getCount() == originalCount - (accepted ? 1 : 0),
                "Unexpected player stack count after offering " + offer);
        var offhand = piglin.getItemInHand(InteractionHand.OFF_HAND);
        helper.assertTrue(accepted ? offhand.is(item) && offhand.getCount() == 1 : offhand.isEmpty(),
                "Unexpected piglin offhand after offering " + offer);
        helper.discard(piglin);
    }

    private static ModContainer requireMod(String id) {
        return FabricLoader.getInstance().getModContainer(id)
                .orElseThrow(() -> new IllegalStateException("Missing Fabric mod " + id));
    }

    private static String readOrigin(ModContainer mod) throws IOException {
        return Files.readString(mod.findPath(ORIGIN_RESOURCE)
                .orElseThrow(
                        () -> new IllegalStateException("Missing fixture resource for " + mod.getMetadata().getId())))
                .strip();
    }
}
