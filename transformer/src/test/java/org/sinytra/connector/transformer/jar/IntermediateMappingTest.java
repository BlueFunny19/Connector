package org.sinytra.connector.transformer.jar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.spongepowered.asm.mixin.Mixin;

import net.neoforged.art.api.ClassProvider;
import net.neoforged.art.api.Renamer;
import net.neoforged.art.api.Transformer;
import net.neoforged.art.api.Transformer.ClassEntry;
import net.neoforged.srgutils.IMappingFile;

import org.sinytra.connector.transformer.transform.OptimizedRenamingTransformer;

public class IntermediateMappingTest {
    @Test
    void conflictingOverloadsNeverReinstateTheBareName() throws IOException {
        var methods = List.of("(I)V first", "(J)V first", "(D)V second", "(F)V third");
        for (int offset = 0; offset < methods.size(); offset++) {
            var text = new StringBuilder("example/One example/One\n");
            for (int index = 0; index < methods.size(); index++) {
                text.append("\tmethod_1 ").append(methods.get((index + offset) % methods.size())).append('\n');
            }
            text.append("example/Two example/Two\n\tmethod_1 (F)V other\n");
            var lookup = IntermediateMapping.create(load(text.toString()), "intermediary");
            assertNull(lookup.map("method_1"));
            assertEquals("first", lookup.mapMethod("method_1", "(I)V"));
            assertEquals("first", lookup.mapMethod("method_1", "(J)V"));
            assertEquals("second", lookup.mapMethod("method_1", "(D)V"));
            assertNull(lookup.mapMethod("method_1", "(F)V"));
            assertEquals("method_1", lookup.mapMethodOrDefault("method_1", "(B)V"));
        }
    }

    public interface Contract {
        int method_1();
    }

    public static class Implementation {
        public int method_1() {
            return 42;
        }
    }

    public static class Inherited extends Implementation implements Contract {
        public int call() {
            return ((Contract) this).method_1();
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Related {
        Class<?>[] value();
    }

    public static class UnrelatedBase {
        public int method_1() {
            return 42;
        }

        public int value() {
            return 7;
        }
    }

    @Related(Contract.class)
    public static class Annotated extends UnrelatedBase {
    }

    @Mixin(Contract.class)
    public abstract static class TargetingMixin {
        public abstract int method_1();
    }

    @Test
    void optimizedPathPreparesInheritedImplementationsBeforeParallelWrites(@TempDir Path directory) throws Exception {
        String contract = Type.getInternalName(Contract.class);
        var mappings = load(contract + " " + contract + "\n\tmethod_1 ()I value\n"
                + "example/Other example/Other\n\tmethod_1 ()I unrelated\n");
        var flat = IntermediateMapping.create(mappings, "intermediary");
        assertNull(flat.mapMethod("method_1", "()I"));

        var entries = new ArrayList<Transformer.Entry>();
        for (var type : List.of(Implementation.class, Contract.class, Inherited.class,
                UnrelatedBase.class, Annotated.class, TargetingMixin.class)) {
            entries.add(ClassEntry.create(Type.getInternalName(type) + ".class", 0, bytes(type)));
        }
        for (int threads : List.of(1, 4)) {
            for (int order = 0; order < 2; order++) {
                var files = new ArrayList<Path>();
                for (var entry : entries) {
                    var file = Files.createTempFile(directory, "input-", ".jar");
                    try (var jar = new JarOutputStream(Files.newOutputStream(file))) {
                        jar.putNextEntry(new JarEntry(entry.getName()));
                        jar.write(entry.getData());
                    }
                    files.add(file);
                }
                try (var provider = ClassProvider.fromPaths(files.toArray(Path[]::new))) {
                    var intermediary = new OptimizedRenamingTransformer.IntermediaryClassProvider(provider,
                            mappings, mappings.reverse(), ignored -> {
                            });
                    var remapper = new OptimizedRenamingTransformer.MixinAwareEnhancedRemapper(intermediary, mappings,
                            flat, ignored -> {
                            });
                    JarTransformInstance.prepareHierarchy(remapper, files.stream().map(Path::toFile));
                    var output = new HashMap<String, byte[]>();
                    try (var renamer = Renamer.builder().threads(threads)
                            .add(new OptimizedRenamingTransformer(remapper, true)).build()) {
                        for (var input : entries) {
                            var entry = renamer.run(List.of(input)).getFirst();
                            output.put(entry.getName(), entry.getData());
                        }
                    }
                    var loader = new ClassLoader(null) {
                        @Override
                        protected Class<?> findClass(String name) throws ClassNotFoundException {
                            byte[] data = output.get(name.replace('.', '/') + ".class");
                            if (data == null) {
                                throw new ClassNotFoundException(name);
                            }
                            return defineClass(name, data, 0, data.length);
                        }
                    };
                    var child = loader.loadClass(Inherited.class.getName());
                    assertEquals(42, child.getMethod("call").invoke(child.getConstructor().newInstance()));
                    var annotated = loader.loadClass(Annotated.class.getName());
                    var instance = annotated.getConstructor().newInstance();
                    assertEquals(7, annotated.getMethod("value").invoke(instance));
                    assertEquals(42, annotated.getMethod("method_1").invoke(instance));
                    var mixin = loader.loadClass(TargetingMixin.class.getName());
                    assertEquals(int.class, mixin.getDeclaredMethod("value").getReturnType());
                }
                Collections.reverse(entries);
            }
        }
    }

    @Test
    void retainsRealRecursionAndRedirectsOnlyTheCollidingParentCall() throws Exception {
        var mappings = load(Type.getInternalName(Parent.class) + " " + Type.getInternalName(RuntimeParent.class)
                + "\n\tmethod_1 (I)I count\n\tmethod_2 (I)I count\n");
        var flat = IntermediateMapping.create(mappings, "intermediary");
        byte[] original = bytes(Child.class);
        try (var provider = ClassProvider.builder()
                .addClass(Type.getInternalName(Parent.class), bytes(Parent.class))
                .addClass(Type.getInternalName(Child.class), original).build()) {
            var remapper = new OptimizedRenamingTransformer.MixinAwareEnhancedRemapper(provider, mappings, flat,
                    message -> {
                    });
            var input = ClassEntry.create(Type.getInternalName(Child.class) + ".class", 0, original);
            byte[] data = new OptimizedRenamingTransformer(remapper, true).process(input).getData();
            var result = new ClassNode();
            new ClassReader(data).accept(result, 0);
            var method = result.methods.stream().filter(m -> m.name.equals("count")).findFirst().orElseThrow();
            var calls = new java.util.ArrayList<String>();
            for (var insn : method.instructions) {
                if (insn instanceof MethodInsnNode call) {
                    calls.add(call.owner);
                }
            }
            assertEquals(List.of(result.name, result.superName, result.name), calls);
            var transformed = new ClassLoader(getClass().getClassLoader()) {
                Class<?> loadResult() {
                    return defineClass(null, data, 0, data.length);
                }
            }.loadResult();
            var instance = transformed.getConstructor().newInstance();
            assertEquals(7, transformed.getMethod("count", int.class).invoke(instance, 3));
        }
    }

    private static byte[] bytes(Class<?> type) throws IOException {
        try (var input = type.getResourceAsStream("/" + Type.getInternalName(type) + ".class")) {
            return input.readAllBytes();
        }
    }

    private static IMappingFile load(String text) throws IOException {
        return IMappingFile
                .load(new ByteArrayInputStream(("tsrg2 source target\n" + text).getBytes(StandardCharsets.UTF_8)));
    }

    public static class Parent {
        public int method_1(int value) {
            return value;
        }

        public int method_2(int value) {
            return value + 1;
        }
    }

    public static class RuntimeParent {
        public int count(int value) {
            return value + 1;
        }
    }

    public static class Child extends Parent {
        public Child peer;

        @Override
        public int method_1(int value) {
            if (value < 0) {
                return peer.method_2(0);
            }
            if (value == 0) {
                return method_2(0);
            }
            return method_1(value - 1) + 2;
        }
    }
}
