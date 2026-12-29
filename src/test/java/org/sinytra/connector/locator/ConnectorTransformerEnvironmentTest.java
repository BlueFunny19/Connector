package org.sinytra.connector.locator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.MixinService;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.mixin.FMLMixinService;
import net.neoforged.fml.loading.mixin.FMLMixinServiceBootstrap;

@Isolated
class ConnectorTransformerEnvironmentTest {
    @Test
    void restoresThePreviousProviderWhenAnEarlyLookupThrows(@TempDir Path directory) throws Exception {
        // Start just the FML context that exists during discovery, without discovering or loading game classes.
        var constructor = FMLLoader.class.getDeclaredConstructor(
                ClassLoader.class, String[].class, Dist.class, boolean.class, Path.class);
        constructor.setAccessible(true);
        String oldService = System.setProperty("mixin.service", FMLMixinService.class.getName());
        String oldBootstrap = System.setProperty("mixin.bootstrapService", FMLMixinServiceBootstrap.class.getName());
        try (var fml = constructor.newInstance(getClass().getClassLoader(), new String[0],
                Dist.DEDICATED_SERVER, false, directory)) {
            var service = (FMLMixinService) MixinService.getService();
            var previous = new ExistingProvider(classBytes("fixture/Existing"));
            service.setBytecodeProvider(previous);
            try {
                var environment = new ConnectorTransformerEnvironment("26.3", null, List.of(), List.of());
                byte[] transformed = classBytes("fixture/Transforming");
                assertThrows(ClassNotFoundException.class, () -> {
                    try {
                        environment.setGlobalBytecodeLoader(name -> {
                            if (!name.equals("fixture.Transforming")) {
                                throw new ClassNotFoundException(name);
                            }
                            return transformed;
                        });
                        assertEquals("fixture/Transforming",
                                service.getBytecodeProvider().getClassNode("fixture.Transforming").name);
                        service.getBytecodeProvider().getClassNode("fixture.Missing");
                    } finally {
                        environment.setGlobalBytecodeLoader(null);
                    }
                });
                assertSame(previous, service.getBytecodeProvider());
                assertEquals("fixture/Existing", service.getBytecodeProvider().getClassNode("fixture.Existing").name);
            } finally {
                service.setBytecodeProvider(null);
            }
        } finally {
            restoreProperty("mixin.service", oldService);
            restoreProperty("mixin.bootstrapService", oldBootstrap);
        }
    }

    private static byte[] classBytes(String name) {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void restoreProperty(String property, String previous) {
        if (previous == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, previous);
        }
    }

    private record ExistingProvider(byte[] bytes) implements IClassBytecodeProvider {
        @Override
        public ClassNode getClassNode(String name) {
            return getClassNode(name, true);
        }

        @Override
        public ClassNode getClassNode(String name, boolean runTransformers) {
            return getClassNode(name, runTransformers, 0);
        }

        @Override
        public ClassNode getClassNode(String name, boolean runTransformers, int readerFlags) {
            var node = new ClassNode();
            new ClassReader(this.bytes).accept(node, readerFlags);
            return node;
        }
    }
}
