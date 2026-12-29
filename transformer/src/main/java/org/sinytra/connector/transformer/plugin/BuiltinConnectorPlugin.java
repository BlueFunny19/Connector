package org.sinytra.connector.transformer.plugin;

import java.util.List;
import java.util.Set;

import org.sinytra.adapter.api.MethodPatch;
import org.sinytra.connector.transformer.api.*;
import org.sinytra.connector.transformer.patch.ClassAnalysingTransformer;
import org.sinytra.connector.transformer.patch.ClassNodeTransformer;
import org.sinytra.connector.transformer.transform.*;

public class BuiltinConnectorPlugin implements TransformerPlugin {
    private static final List<MethodPatch> PRIORITY_PATCHES = MixinPatches.getPriorityPatches();
    private static final List<MethodPatch> PATCHES = MixinPatches.getPatches();

    @Override
    public String name() {
        return "connector:builtin";
    }

    @Override
    public void registerPatches(PatchRegistrar registrar, TransformerContext context) {
        registrar.add(PatchRegistrar.HIGHEST_SYSTEM_PRIORITY, PRIORITY_PATCHES);
        registrar.add(PatchRegistrar.DEFAULT_PRIORITY, PATCHES);
    }

    @Override
    public void registerJarTransformers(TransformerRegistrar registrar, TransformerContext context) {
        registrar.register(TransformerIds.SIGNATURE_STRIPPER, new JarSignatureStripper());
        registrar.register(TransformerIds.MOD_METADATA,
                new FabricMetadataTransformer(context.environment().getDependencyConfiguration()));

        registrar.registerBefore(TransformerIds.CLASS_ANALYSIS,
                Set.of(TransformerIds.METHOD_PATCHES),
                new ClassNodeTransformer(
                        new FieldToMethodTransformer(),
                        new ClassAnalysingTransformer()));

        registrar.registerBefore(
                TransformerIds.ACCESS_REDIRECT,
                Set.of(TransformerIds.METHOD_PATCHES),
                new ClassNodeTransformer(new AccessorRedirectTransformer(context.patchEnvironment().refmapHolder())));
    }
}
