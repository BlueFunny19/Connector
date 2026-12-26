package org.sinytra.connector.transformer.plugin;

import java.util.List;
import java.util.Set;

import net.fabricmc.loader.impl.FabricLoaderImpl;

import org.sinytra.adapter.api.MethodPatch;
import org.sinytra.connector.transformer.api.PatchRegistrar;
import org.sinytra.connector.transformer.api.TransformerContext;
import org.sinytra.connector.transformer.api.TransformerIds;
import org.sinytra.connector.transformer.api.TransformerPlugin;
import org.sinytra.connector.transformer.api.TransformerRegistrar;
import org.sinytra.connector.transformer.api.TransformerRegistrar.OrderingHint;
import org.sinytra.connector.transformer.jar.IntermediateMapping;
import org.sinytra.connector.transformer.jar.JarTransformer;
import org.sinytra.connector.transformer.patch.ClassAnalysingTransformer;
import org.sinytra.connector.transformer.patch.ClassNodeTransformer;
import org.sinytra.connector.transformer.patch.ReflectionRenamingTransformer;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;
import org.sinytra.connector.transformer.transform.FieldToMethodTransformer;
import org.sinytra.connector.transformer.transform.JarSignatureStripper;
import org.sinytra.connector.transformer.transform.MixinPatches;

public final class BuiltinConnectorPlugin implements TransformerPlugin {
    private final List<MethodPatch> priorityPatches = MixinPatches.getPriorityPatches();
    private final List<MethodPatch> patches = MixinPatches.getPatches();

    @Override
    public String name() {
        return "connector:builtin";
    }

    @Override
    public void registerPatches(PatchRegistrar registrar, TransformerContext context) {
        registrar.add(PatchRegistrar.HIGHEST_SYSTEM_PRIORITY, this.priorityPatches);
        registrar.add(this.patches);
    }

    @Override
    public void registerJarTransformers(TransformerRegistrar registrar, TransformerContext context) {
        registrar.register(TransformerIds.SIGNATURE_STRIPPER, new JarSignatureStripper());
        registrar.register(TransformerIds.MOD_METADATA,
                new FabricMetadataTransformer(context.environment().getDependencyConfiguration()));

        // Field replacements and reflection arguments still use intermediary names at this point.
        var resolver = FabricLoaderImpl.INSTANCE.getMappingResolver();
        var fields = resolver.getMap(JarTransformer.OBF_NAMESPACE, JarTransformer.SOURCE_NAMESPACE);
        var methods = resolver.getCurrentMap(JarTransformer.SOURCE_NAMESPACE);
        var flat = IntermediateMapping.get(JarTransformer.SOURCE_NAMESPACE);
        String classTweaker = context.candidateJar().modMetadata().getClassTweaker();

        var analysis = new ClassNodeTransformer(
                new FieldToMethodTransformer(classTweaker, fields),
                new ReflectionRenamingTransformer(methods, flat),
                new ClassAnalysingTransformer());
        registrar.register(TransformerIds.CLASS_ANALYSIS, Set.of(TransformerIds.REMAP), null, OrderingHint.EARLY,
                analysis);
    }
}
