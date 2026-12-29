package org.sinytra.connector.transformer.plugin;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.UUID;
import java.util.function.Consumer;

import com.google.common.hash.Hashing;
import com.google.common.io.MoreFiles;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import net.neoforged.art.api.Transformer;

import org.sinytra.adapter.api.MethodPatch;
import org.sinytra.connector.transformer.api.TransformerContext;
import org.sinytra.connector.transformer.api.TransformerPlugin;
import org.sinytra.connector.transformer.api.TransformerRegistrar;

public final class PluginManager {
    private static final Logger LOGGER = LogUtils.getLogger();

    private final List<TransformerPlugin> plugins;
    private final String cacheVersion;

    public static PluginManager load(String cacheVersion) {
        // FML discovers plugins in the early service loader, before the game loader exists.
        return load(cacheVersion, TransformerPlugin.class.getClassLoader());
    }

    static PluginManager load(String cacheVersion, ClassLoader loader) {
        var plugins = new ArrayList<TransformerPlugin>();
        var providers = ServiceLoader.load(TransformerPlugin.class, loader).stream().iterator();
        while (providers.hasNext()) {
            var provider = providers.next();
            try {
                plugins.add(provider.get());
            } catch (ServiceConfigurationError e) {
                LOGGER.warn("Unable to instantiate transformer plugin {}; skipping it", provider.type().getName(), e);
            }
        }

        if (plugins.stream().noneMatch(BuiltinConnectorPlugin.class::isInstance)) {
            throw new IllegalStateException("Connector's built-in transformer plugin is missing: "
                    + BuiltinConnectorPlugin.class.getName());
        }

        return new PluginManager(plugins, cacheVersion);
    }

    private PluginManager(List<TransformerPlugin> plugins, String cacheVersion) {
        this.plugins = List.copyOf(plugins);
        var version = new StringBuilder(cacheVersion);
        var byName = new HashMap<String, TransformerPlugin>();

        for (TransformerPlugin plugin : this.plugins) {
            String name = plugin.name();
            TransformerPlugin previous = byName.putIfAbsent(name, plugin);
            if (previous != null) {
                throw new IllegalStateException("Duplicate transformer plugin " + name + ": "
                        + previous.getClass().getName() + " and " + plugin.getClass().getName());
            }

            LOGGER.debug("Loaded transformer plugin {} ({})", name, plugin.getClass().getName());
            if (!(plugin instanceof BuiltinConnectorPlugin)) {
                version.append(',').append(name).append('=').append(pluginVersion(plugin));
            }
        }

        this.cacheVersion = version.toString();
    }

    public String cacheVersion() {
        return this.cacheVersion;
    }

    public List<MethodPatch> gatherMethodPatches(TransformerContext context) {
        PatchRegistrarImpl registrar = new PatchRegistrarImpl();
        for (TransformerPlugin plugin : this.plugins) {
            plugin.registerPatches(registrar, context);
        }
        return registrar.getSortedPatches();
    }

    public List<Transformer> gatherJarTransformers(TransformerContext context, Consumer<TransformerRegistrar> extras) {
        TransformerRegistrarImpl registrar = new TransformerRegistrarImpl();
        extras.accept(registrar);
        for (TransformerPlugin plugin : this.plugins) {
            plugin.registerJarTransformers(registrar, context);
        }
        return registrar.getSortedTransformers();
    }

    private static String pluginVersion(TransformerPlugin plugin) {
        // A plugin can ship new patch resources without changing the provider class or its version.
        var source = plugin.getClass().getProtectionDomain().getCodeSource();
        if (source != null && source.getLocation() != null) {
            try {
                var uri = source.getLocation().toURI();
                Path path = Path.of(uri);
                if (Files.isRegularFile(path)) {
                    return MoreFiles.asByteSource(path).hash(Hashing.sha256()).toString();
                }
            } catch (URISyntaxException | IOException | java.nio.file.FileSystemNotFoundException e) {
                LOGGER.warn("Unable to fingerprint transformer plugin {}", plugin.name(), e);
            }
        }

        // Never reuse a previous run's transformations for a plugin loaded from an exploded directory.
        return UUID.randomUUID().toString();
    }
}
