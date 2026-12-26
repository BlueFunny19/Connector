package org.sinytra.connector.transformer.plugin;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.ServiceLoader;
import java.util.UUID;
import java.util.function.Consumer;

import com.google.common.hash.Hashing;
import com.google.common.io.MoreFiles;
import com.mojang.logging.LogUtils;
import cpw.mods.niofs.union.UnionFileSystem;
import org.slf4j.Logger;

import net.neoforged.art.api.Transformer;

import org.sinytra.adapter.api.MethodPatch;
import org.sinytra.connector.transformer.api.PatchRegistrar;
import org.sinytra.connector.transformer.api.TransformerContext;
import org.sinytra.connector.transformer.api.TransformerPlugin;
import org.sinytra.connector.transformer.api.TransformerRegistrar;

public final class PluginManager {
    private static final Logger LOGGER = LogUtils.getLogger();

    private final List<TransformerPlugin> plugins;
    private final String cacheVersion;

    public static PluginManager load(String cacheVersion) {
        // ModLauncher discovers Connector in its service layer before the game class loader exists.
        Class<TransformerPlugin> type = TransformerPlugin.class;
        ModuleLayer layer = type.getModule().getLayer();
        var services = layer == null
                ? ServiceLoader.load(type, type.getClassLoader())
                : ServiceLoader.load(layer, type);
        var plugins = services.stream().map(ServiceLoader.Provider::get).toList();
        if (plugins.stream().noneMatch(BuiltinConnectorPlugin.class::isInstance)) {
            throw new IllegalStateException("Connector's built-in transformer plugin is missing");
        }

        return new PluginManager(plugins, cacheVersion);
    }

    PluginManager(List<TransformerPlugin> plugins, String cacheVersion) {
        this.plugins = List.copyOf(plugins);
        var version = new StringBuilder(cacheVersion);
        var names = new HashSet<String>();

        for (TransformerPlugin plugin : this.plugins) {
            String name = plugin.name();
            if (!names.add(name)) {
                throw new IllegalStateException("Duplicate transformer plugin " + name);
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

    public List<MethodPatch> gatherMethodPatches(TransformerContext context, List<MethodPatch> redirects) {
        PatchRegistrarImpl registrar = new PatchRegistrarImpl();
        registrar.add(PatchRegistrar.HIGHER_SYSTEM_PRIORITY, redirects);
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
                if (path.getFileSystem() instanceof UnionFileSystem union) {
                    path = union.getPrimaryPath();
                }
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
