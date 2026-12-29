package org.sinytra.connectortest;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.List;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;

import net.minecraft.gametest.framework.GameTestHelper;

import net.neoforged.fml.classloading.transformation.TransformingClassLoader;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.transformation.ClassProcessorIds;
import net.neoforged.neoforgespi.transformation.ProcessorName;

import org.sinytra.connector.locator.ConnectorTransformerEnvironment;

@SuppressWarnings("UnstableApiUsage")
public final class EarlyCoremodStageTest {
    private static final String BIOME = "net/minecraft/world/level/biome/Biome";
    private static final String PIGLIN_AI = "net/minecraft/world/entity/monster/piglin/PiglinAi";

    @GameTest
    public void biomeFieldAnchorMatchesMixinStage(GameTestHelper helper) throws ReflectiveOperationException,
            IOException {
        var fml = FMLLoader.getCurrent();
        var modFiles = fml.getLoadingModList().getAllModFiles();
        var coremods = modFiles.stream().filter(file -> file.getId().equals("neoforge.coremods"))
                .findFirst().orElseThrow(() -> new AssertionError("Missing NeoForge coremod providers"));
        var libraries = modFiles.stream().map(IModFile::getFilePath).distinct().toList();
        var environment = new ConnectorTransformerEnvironment(fml.getVersionInfo().mcVersion(), coremods,
                List.of(), List.of());

        // The Mixin service's public bytecode lookup stops at MIXIN_FRAME_CONTEXT, not at MIXIN.
        // Ask the running FML class loader for the same cutoff where its actual Mixin processor starts.
        var getStagedBytes = TransformingClassLoader.class.getDeclaredMethod(
                "buildTransformedClassNodeFor", String.class, ProcessorName.class);
        getStagedBytes.setAccessible(true);
        var runtime = (TransformingClassLoader) fml.getCurrentClassLoader();
        try (var adapter = environment.getRuntimeClassProvider(libraries)) {
            int mixinFields = countClimateFieldReads(atMixin(getStagedBytes, runtime, BIOME));
            int adapterFields = countClimateFieldReads(parse(adapter.getClassBytes(BIOME).orElseThrow()));
            helper.assertTrue(mixinFields == 1, "Expected one climateSettings GETFIELD at Mixin time");
            helper.assertTrue(adapterFields == mixinFields, "Adapter lost the Mixin-time climateSettings GETFIELD");

            // This processor runs after COMPUTING_FRAMES but before MIXIN. Stopping at frame capture is too early.
            helper.assertTrue(hasBarterHook(atMixin(getStagedBytes, runtime, PIGLIN_AI)),
                    "The barter hook is missing at Mixin time");
            helper.assertTrue(hasBarterHook(parse(adapter.getClassBytes(PIGLIN_AI).orElseThrow())),
                    "Adapter stopped before the pre-Mixin barter processor");
        }
        helper.succeed();
    }

    private static ClassNode atMixin(Method getStagedBytes, TransformingClassLoader loader, String name)
            throws ReflectiveOperationException {
        return parse((byte[]) getStagedBytes.invoke(loader, name.replace('/', '.'), ClassProcessorIds.MIXIN));
    }

    private static ClassNode parse(byte[] bytes) {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return node;
    }

    private static int countClimateFieldReads(ClassNode biome) {
        var method = biome.methods.stream().filter(node -> node.name.equals("getBaseTemperature")
                && node.desc.equals("()F")).findFirst().orElseThrow();
        int reads = 0;
        for (var instruction : method.instructions) {
            if (instruction instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETFIELD
                    && field.owner.equals(BIOME) && field.name.equals("climateSettings")
                    && field.desc.equals("L" + BIOME + "$ClimateSettings;")) {
                reads++;
            }
        }
        return reads;
    }

    private static boolean hasBarterHook(ClassNode piglinAi) {
        return piglinAi.methods.stream().anyMatch(method -> method.name.equals("connector$isBarterCurrency")
                && method.desc.equals("(Lnet/minecraft/world/item/ItemStack;)Z"));
    }
}
