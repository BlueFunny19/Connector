package org.sinytra.connector.transformer.jar;

import static org.sinytra.connector.transformer.transform.TransformerUtil.uncheck;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.ServiceLoader.Provider;

import org.jetbrains.annotations.Nullable;

import net.neoforged.art.api.ClassProvider;
import net.neoforged.fml.classloading.transformation.ClassHierarchyRecomputationContext;
import net.neoforged.fml.classloading.transformation.ClassProcessorAuditLog;
import net.neoforged.fml.classloading.transformation.ClassProcessorSet;
import net.neoforged.fml.classloading.transformation.ClassTransformer;
import net.neoforged.fml.common.asm.SimpleProcessorsGroup;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.transformation.ClassProcessor;
import net.neoforged.neoforgespi.transformation.ClassProcessorIds;
import net.neoforged.neoforgespi.transformation.ClassProcessorProvider;
import net.neoforged.neoforgespi.transformation.ProcessorName;

@SuppressWarnings("UnstableApiUsage")
public class EarlyCoremodTransformer implements ClassProvider {
    // Match FMLMixinClassProcessor's EARLY hint and inherited runsAfter(COMPUTING_FRAMES)
    // without bootstrapping or applying Mixin. FML only stops at a processor present in the set.
    private static final ClassProcessor MIXIN_BOUNDARY = new ClassProcessor() {
        @Override
        public ProcessorName name() {
            return ClassProcessorIds.MIXIN;
        }

        @Override
        public OrderingHint orderingHint() {
            return OrderingHint.EARLY;
        }

        @Override
        public boolean handlesClass(SelectionContext context) {
            return false;
        }

        @Override
        public ComputeFlags processClass(TransformationContext context) {
            return ComputeFlags.NO_REWRITE;
        }
    };

    private final ClassProvider provider;
    private final ClassProcessorSet processors;
    private final URLClassLoader loader;

    public static EarlyCoremodTransformer create(ClassProvider classProvider, IModFile library) {
        try {
            return loadCoremods(classProvider, library);
        } catch (RuntimeException | Error e) {
            try {
                classProvider.close();
            } catch (IOException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    private static EarlyCoremodTransformer loadCoremods(ClassProvider classProvider, IModFile library) {
        ClassLoader parent = FMLLoader.getCurrentOrNull() != null
                ? FMLLoader.getCurrent().getCurrentClassLoader()
                : Thread.currentThread().getContextClassLoader();
        URL[] sources = new URL[]{uncheck(() -> library.getFilePath().toUri().toURL())};
        URLClassLoader loader = new URLClassLoader("Connector Early Coremods", sources, parent);
        try {
            List<ClassProcessorProvider> providers = ServiceLoader.load(ClassProcessorProvider.class, loader).stream()
                    .filter(p -> p.type().getPackageName().equals("net.neoforged.neoforge.coremods"))
                    .map(Provider::get)
                    .toList();
            ClassProcessorSet processors = ClassProcessorSet.builder()
                    .addProcessor(MIXIN_BOUNDARY)
                    .addProcessor(new SimpleProcessorsGroup())
                    .addProcessorProviders(providers)
                    .addProcessor(new PiglinBarterClassProcessor())
                    .build();
            return new EarlyCoremodTransformer(classProvider, processors, loader);
        } catch (RuntimeException | Error e) {
            try {
                loader.close();
            } catch (IOException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    private EarlyCoremodTransformer(ClassProvider provider, ClassProcessorSet processors, URLClassLoader loader) {
        this.provider = provider;
        this.processors = processors;
        this.loader = loader;
    }

    @Override
    public Optional<? extends IClassInfo> getClass(String s) {
        return this.provider.getClass(s);
    }

    @Override
    public Optional<byte[]> getClassBytes(String name) {
        return this.provider.getClassBytes(name).map(bytes -> {
            // Workers can request the same class concurrently. FML's per-class audit list is mutable.
            var context = new FrameContext();
            return context.transformer.transform(bytes, name.replace('/', '.'), ClassProcessorIds.MIXIN, context);
        });
    }

    @Override
    public void close() throws IOException {
        try (this.loader) {
            this.provider.close();
        }
    }

    // The game class loader does not exist yet. Let FML resolve hierarchy edges from the
    // patched class path, applying only processors that precede frame computation.
    private final class FrameContext implements ClassHierarchyRecomputationContext {
        private final ClassTransformer transformer = new ClassTransformer(processors, new ClassProcessorAuditLog());

        @Override
        public @Nullable Class<?> findLoadedClass(String name) {
            return null;
        }

        @Override
        public byte[] upToFrames(String name) throws ClassNotFoundException {
            byte[] bytes = provider.getClassBytes(name.replace('.', '/'))
                    .orElseThrow(() -> new ClassNotFoundException(name));
            return this.transformer.transform(bytes, name, ClassProcessorIds.COMPUTING_FRAMES, this);
        }

        @Override
        public Class<?> locateParentClass(String name) throws ClassNotFoundException {
            return Class.forName(name, false, loader.getParent());
        }
    }
}
