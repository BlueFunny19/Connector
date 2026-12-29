package org.sinytra.connector.transformer.jar;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import com.google.common.base.Stopwatch;
import com.mojang.logging.LogUtils;
import net.fabricmc.api.EnvType;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.art.api.Renamer;
import net.neoforged.art.api.Transformer;

import org.sinytra.adapter.api.*;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.api.TransformerContext;
import org.sinytra.connector.transformer.api.TransformerIds;
import org.sinytra.connector.transformer.api.TransformerRegistrar.OrderingHint;
import org.sinytra.connector.transformer.patch.ConnectorRefmapHolder;
import org.sinytra.connector.transformer.patch.RefmapStorage;
import org.sinytra.connector.transformer.patch.RefmapStorage.RefmapFiles;
import org.sinytra.connector.transformer.plugin.PluginManager;
import org.sinytra.connector.transformer.plugin.TransformerContextImpl;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;
import org.sinytra.connector.transformer.transform.JarSignatureStripper;
import org.sinytra.connector.transformer.transform.MixinPatchTransformer;

public class JarTransformInstance {
    private static final Logger LOGGER = LogUtils.getLogger();

    private final BytecodeFixerUpperFrontend bfu;
    private final ClassLookup cleanClassLookup;
    private final AuditTrail auditTrail;
    private final TransformerEnvironment environment;
    private final Collection<String> pkgNamespaces;

    private final PluginManager plugins;
    private final int workers;

    public JarTransformInstance(TransformerEnvironment environment, Collection<String> pkgNamespaces,
            ClassLookup cleanClassLookup,
            PluginManager plugins, int workers) {
        this.environment = environment;
        this.pkgNamespaces = pkgNamespaces;

        this.plugins = plugins;
        this.workers = workers;
        this.cleanClassLookup = cleanClassLookup;
        this.bfu = new BytecodeFixerUpperFrontend(this.cleanClassLookup, MixinClassLookup.INSTANCE, this.environment);
        this.auditTrail = AuditTrail.create();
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

        RefmapFiles refmap = RefmapStorage.processRefmaps(input.toPath(), metadata.refmaps());
        AuditTrail jarTrail = AuditTrail.create();
        ConnectorRefmapHolder refmapHolder = new ConnectorRefmapHolder(refmap.merged(), refmap.files());
        int fabricLVTCompatibility = this.environment.getFabricMixinCompatibility(metadata.modMetadata());
        PatchEnvironment environment = PatchEnvironment.create(refmapHolder, this.cleanClassLookup, this.bfu.unwrap(),
                fabricLVTCompatibility, jarTrail, this.pkgNamespaces);

        TransformerContext context = new TransformerContextImpl(metadata, environment, this.environment);
        List<MethodPatch> patches = this.plugins.gatherMethodPatches(context);

        MixinPatchTransformer patchTransformer = new MixinPatchTransformer(this.environment, environment, patches);
        List<Transformer> transformers = this.plugins.gatherJarTransformers(context,
                r -> r.register(TransformerIds.METHOD_PATCHES, null, null, OrderingHint.LATE, patchTransformer));

        Renamer.Builder builder = newRenamer();
        transformers.forEach(builder::add);

        try (Renamer renamer = builder.build()) {
            renamer.run(input, output.toFile());

            try (FileSystem zipFile = FileSystems.newFileSystem(output)) {
                EnvType oppositeSide = this.environment.getEnvType() == EnvType.CLIENT
                        ? EnvType.SERVER
                        : EnvType.CLIENT;
                patchTransformer.finalize(zipFile.getPath("/"), metadata.mixinConfigs(),
                        metadata.modMetadata().getMixinConfigs(oppositeSide), refmap.files(),
                        refmapHolder.getDirtyRefmaps());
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

    private Renamer.Builder newRenamer() {
        return Renamer.builder()
                .threads(this.workers)
                .logger(s -> LOGGER.trace(JarTransformer.TRANSFORM_MARKER, s))
                .debug(s -> LOGGER.trace(JarTransformer.TRANSFORM_MARKER, s))
                .ignoreJarPathPrefix("assets/", "data/");
    }

    private void processGeneratedJar(File input, Path output, Stopwatch stopwatch) throws IOException {
        Renamer.Builder builder = newRenamer();
        builder.add(new FabricMetadataTransformer(this.environment.getDependencyConfiguration()));
        builder.add(new JarSignatureStripper());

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
