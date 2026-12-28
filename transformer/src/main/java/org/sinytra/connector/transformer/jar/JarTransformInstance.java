package org.sinytra.connector.transformer.jar;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.common.base.Stopwatch;
import com.mojang.logging.LogUtils;
import cpw.mods.jarhandling.JarContents;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.MappingResolverImpl;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.art.api.ClassProvider;
import net.neoforged.art.api.Renamer;
import net.neoforged.srgutils.IMappingFile;

import org.sinytra.adapter.api.AuditTrail;
import org.sinytra.adapter.api.ClassLookup;
import org.sinytra.adapter.api.MixinClassLookup;
import org.sinytra.adapter.api.PatchEnvironment;
import org.sinytra.adapter.util.AdapterUtil;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.api.TransformerIds;
import org.sinytra.connector.transformer.api.TransformerRegistrar.OrderingHint;
import org.sinytra.connector.transformer.patch.ClassNodeTransformer;
import org.sinytra.connector.transformer.patch.ConnectorRefmapHolder;
import org.sinytra.connector.transformer.plugin.PluginManager;
import org.sinytra.connector.transformer.plugin.TransformerContextImpl;
import org.sinytra.connector.transformer.transform.AccessWidenerTransformer;
import org.sinytra.connector.transformer.transform.AccessorRedirectTransformer;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;
import org.sinytra.connector.transformer.transform.JarSignatureStripper;
import org.sinytra.connector.transformer.transform.MappingAwareReferenceMapper;
import org.sinytra.connector.transformer.transform.MixinPatchTransformer;
import org.sinytra.connector.transformer.transform.OptimizedRenamingTransformer;
import org.sinytra.connector.transformer.transform.OptimizedRenamingTransformer.MixinAwareEnhancedRemapper;
import org.sinytra.connector.transformer.transform.RefmapRemapper;
import org.sinytra.connector.transformer.transform.TransformerUtil;

public class JarTransformInstance {
    private static final String FABRIC_MAPPING_NAMESPACE = "Fabric-Mapping-Namespace";
    private static final Logger LOGGER = LogUtils.getLogger();

    private final MappingAwareReferenceMapper remapper;
    private final BytecodeFixerUpperFrontend bfu;
    private final MixinAwareEnhancedRemapper enhancedRemapper;
    private final ClassLookup cleanClassLookup;
    private final Map<String, String> externalRefmaps;
    private final Set<String> namespaces;
    private final AuditTrail auditTrail;
    private final TransformerEnvironment environment;
    private final PluginManager plugins;
    private final int workers;

    JarTransformInstance(TransformerEnvironment environment, ClassProvider classProvider,
            ClassLookup cleanClassLookup, List<Path> libs, PluginManager plugins,
            TransformerUtil.CacheFile generated, Map<String, String> externalRefmaps, Stream<File> inputs, int workers)
            throws IOException {
        this.workers = workers;
        this.plugins = plugins;
        this.environment = environment;

        MappingResolverImpl resolver = FabricLoaderImpl.INSTANCE.getMappingResolver();
        resolver.getMap(JarTransformer.OBF_NAMESPACE, JarTransformer.SOURCE_NAMESPACE);
        resolver.getMap(JarTransformer.SOURCE_NAMESPACE, JarTransformer.OBF_NAMESPACE);
        IMappingFile mappingFile = resolver.getCurrentMap(JarTransformer.SOURCE_NAMESPACE);
        var flatMappings = IntermediateMapping.get(JarTransformer.SOURCE_NAMESPACE);
        this.remapper = new MappingAwareReferenceMapper(mappingFile, flatMappings);

        ClassProvider intermediaryClassProvider = new OptimizedRenamingTransformer.IntermediaryClassProvider(
                classProvider, mappingFile, mappingFile.reverse(), s -> {
                });
        this.enhancedRemapper = new MixinAwareEnhancedRemapper(intermediaryClassProvider, mappingFile,
                flatMappings, s -> {
                });
        prepareHierarchy(this.enhancedRemapper, inputs);
        this.cleanClassLookup = cleanClassLookup;
        this.bfu = new BytecodeFixerUpperFrontend(this.cleanClassLookup, MixinClassLookup.INSTANCE, this.environment,
                generated);
        this.externalRefmaps = externalRefmaps;
        this.namespaces = findNamespaces(libs);
        this.auditTrail = AuditTrail.create();
    }

    // The optimized transformer bypasses ART's built-in renaming transformer. Prepare the whole
    // input hierarchy once before any of the per-jar workers can write an implementation.
    static void prepareHierarchy(MixinAwareEnhancedRemapper remapper, Stream<File> inputs) throws IOException {
        var classes = new ArrayList<String>();
        for (var files = inputs.iterator(); files.hasNext();) {
            try (var jar = new JarFile(files.next(), false)) {
                var entries = jar.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (name.endsWith(".class") && !name.startsWith("META-INF/")
                            && !name.startsWith("assets/") && !name.startsWith("data/")) {
                        classes.add(name.substring(0, name.length() - ".class".length()));
                    }
                }
            }
        }
        remapper.prepare(classes.stream());
    }

    private static Set<String> findNamespaces(List<Path> libraries) {
        Set<String> namespaces = new HashSet<>();
        for (Path library : libraries) {
            // FML lists virtual modules alongside real jars. They have no packages on disk.
            if (Files.notExists(library)) {
                continue;
            }

            try (JarContents contents = JarContents.of(library)) {
                for (String pkg : contents.getPackages()) {
                    namespaces.add(AdapterUtil.shortenPackage(pkg));
                }
            } catch (IOException e) {
                LOGGER.warn("Cannot read packages in {}", library, e);
            }
        }
        return Set.copyOf(namespaces);
    }

    public BytecodeFixerUpperFrontend getBfu() {
        return bfu;
    }

    @Nullable
    public AuditTrail transformJar(File input, Path output, FabricModFileMetadata metadata) throws IOException {
        Stopwatch stopwatch = Stopwatch.createStarted();

        if (metadata.generated()) {
            processGeneratedJar(input, output, stopwatch);
            return null;
        }

        String jarMapping = metadata.manifestAttributes().getValue(FABRIC_MAPPING_NAMESPACE);
        if (jarMapping != null && !jarMapping.equals(JarTransformer.SOURCE_NAMESPACE)) {
            // Cross-version libraries can declare a namespace even when they never reference the game.
            LOGGER.warn("{} declares {} mappings. Only {} game references can be remapped on this version.",
                    input.getName(), jarMapping, JarTransformer.SOURCE_NAMESPACE);
        }

        MappingResolverImpl resolver = FabricLoaderImpl.INSTANCE.getMappingResolver();
        RefmapRemapper.RefmapFiles refmap = RefmapRemapper.processRefmaps(input.toPath(), metadata.refmaps(),
                this.remapper, this.externalRefmaps);

        AuditTrail jarTrail = AuditTrail.create();
        ConnectorRefmapHolder refmapHolder = new ConnectorRefmapHolder(refmap.merged(), refmap.files());
        int fabricLVTCompatibility = this.environment.getFabricMixinCompatibility(metadata.modMetadata());
        PatchEnvironment environment = PatchEnvironment.create(refmapHolder, this.cleanClassLookup, this.bfu.unwrap(),
                fabricLVTCompatibility, jarTrail, this.namespaces);
        var context = new TransformerContextImpl(metadata, environment, this.environment);
        var patches = this.plugins.gatherMethodPatches(context);
        MixinPatchTransformer patchTransformer = new MixinPatchTransformer(this.environment, environment,
                patches, metadata.transformMixinClasses());

        var transformers = this.plugins.gatherJarTransformers(context, registrar -> {
            var renamer = new OptimizedRenamingTransformer(this.enhancedRemapper, metadata.refmaps().isEmpty());
            registrar.register(TransformerIds.REMAP, Set.of(TransformerIds.METHOD_PATCHES), null,
                    OrderingHint.EARLY, renamer);
            registrar.register(TransformerIds.METHOD_PATCHES, null, null, OrderingHint.LATE, patchTransformer);
            registrar.registerAfter(TransformerIds.ACCESS_REDIRECT, Set.of(TransformerIds.METHOD_PATCHES),
                    new ClassNodeTransformer(new AccessorRedirectTransformer(refmapHolder)));
        });

        Renamer.Builder builder = Renamer.builder()
                .threads(this.workers)
                .logger(s -> LOGGER.trace(JarTransformer.TRANSFORM_MARKER, s))
                .debug(s -> LOGGER.trace(JarTransformer.TRANSFORM_MARKER, s))
                .ignoreJarPathPrefix("assets/", "data/");
        transformers.forEach(builder::add);
        if (!metadata.containsAT()) {
            builder.add(new AccessWidenerTransformer(metadata.modMetadata().getClassTweaker(), resolver,
                    IntermediateMapping.get(JarTransformer.SOURCE_NAMESPACE)));
        }

        try (Renamer renamer = builder.build()) {
            renamer.run(input, output.toFile());

            try (FileSystem zipFile = FileSystems.newFileSystem(output)) {
                patchTransformer.finalize(zipFile.getPath("/"), metadata.mixinConfigs(), refmap.files());
            }
        } catch (Throwable t) {
            LOGGER.error("Encountered error while transforming jar file {}", input.getAbsolutePath(), t);
            throw t;
        }

        stopwatch.stop();
        LOGGER.debug(JarTransformer.TRANSFORM_MARKER, "Jar {} transformed in {} ms", input.getName(),
                stopwatch.elapsed(TimeUnit.MILLISECONDS));

        // Silence transformation errors from mixins not present in any config file
        Set<String> ignore = jarTrail.getFailingMixins().stream()
                .map(c -> c.classNode().name)
                .filter(s -> !metadata.mixinClasses().contains(s))
                .collect(Collectors.toSet());
        jarTrail.silenceClasses(ignore);

        this.auditTrail.merge(jarTrail);
        return jarTrail;
    }

    private void processGeneratedJar(File input, Path output, Stopwatch stopwatch) throws IOException {
        Renamer.Builder builder = Renamer.builder()
                .threads(this.workers)
                .logger(s -> LOGGER.trace(JarTransformer.TRANSFORM_MARKER, s))
                .debug(s -> LOGGER.trace(JarTransformer.TRANSFORM_MARKER, s))
                .ignoreJarPathPrefix("assets/", "data/");

        builder.add(new JarSignatureStripper());
        builder.add(new FabricMetadataTransformer(this.environment.getDependencyConfiguration()));

        try (Renamer renamer = builder.build()) {
            renamer.run(input, output.toFile());
        } catch (Throwable t) {
            LOGGER.error("Encountered error while transforming jar file {}", input.getAbsolutePath(), t);
            throw t;
        }

        stopwatch.stop();
        LOGGER.debug(JarTransformer.TRANSFORM_MARKER,
                "Skipping transformation of jar {} after {} ms as it contains generated metadata, assuming it's a java library",
                input.getName(), stopwatch.elapsed(TimeUnit.MILLISECONDS));
    }

    public void saveAuditReport() {
        try {
            Path path = this.environment.getAuditReportPath();

            Files.deleteIfExists(path);
            String log = this.auditTrail.getCompleteReport();
            Files.writeString(path, log);
        } catch (IOException e) {
            LOGGER.error("Error writing patch audit report", e);
        }
    }
}
