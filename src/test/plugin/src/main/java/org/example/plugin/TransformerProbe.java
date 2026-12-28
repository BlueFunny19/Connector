package org.example.plugin;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import net.neoforged.art.api.Transformer;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;

import org.sinytra.connector.transformer.api.TransformerContext;
import org.sinytra.connector.transformer.api.TransformerIds;
import org.sinytra.connector.transformer.api.TransformerPlugin;
import org.sinytra.connector.transformer.api.TransformerRegistrar;

public final class TransformerProbe implements TransformerPlugin, IModFileCandidateLocator {
    @Override
    public void findCandidates(ILaunchContext context, IDiscoveryPipeline pipeline) {
        if (getClass().getModule().getLayer() != TransformerPlugin.class.getModule().getLayer()) {
            throw new AssertionError("Plugin and Connector must share the early service layer");
        }
    }

    @Override
    public String name() {
        return "test:external";
    }

    @Override
    public void registerJarTransformers(TransformerRegistrar registrar, TransformerContext context) {
        var metadata = context.candidateJar();
        String id = metadata.modMetadata().getId();
        int compatibility = context.patchEnvironment().fabricLVTCompatibility();
        var source = getClass().getProtectionDomain().getCodeSource().getLocation();
        System.out.println("PROBE transform " + id + " from " + source);

        registrar.registerAfter("test:probe", Set.of(TransformerIds.MOD_METADATA), new Transformer() {
            @Override
            public ResourceEntry process(ResourceEntry entry) {
                if (entry.getName().equals("fabric.mod.json")) {
                    String json = new String(entry.getData(), StandardCharsets.UTF_8);
                    if (!json.contains("connector:active")) {
                        throw new AssertionError("Plugin ran before metadata transformation");
                    }
                }
                return entry;
            }

            @Override
            public List<ResourceEntry> getExtras() {
                String summary = id + " " + metadata.mixinConfigs() + " LVT=" + compatibility;
                return List.of(ResourceEntry.create("connector-probe.txt", 1600000000000L,
                        summary.getBytes(StandardCharsets.UTF_8)));
            }
        });
    }
}
