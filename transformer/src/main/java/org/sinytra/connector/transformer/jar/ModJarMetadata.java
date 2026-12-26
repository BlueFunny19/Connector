package org.sinytra.connector.transformer.jar;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarFile;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.toml.TomlFormat;

import org.sinytra.connector.transformer.transform.TransformerUtil;

/**
 * Reads the discovery markers shared by the loader and the standalone transformer.
 * A multi-loader mod with real NeoForge metadata must stay on NeoForge's class path.
 */
public record ModJarMetadata(boolean fabric, boolean neoForge, Set<String> nativeIds) {
    public static final String PLACEHOLDER = "connector:placeholder";

    public static ModJarMetadata read(Path path) throws IOException {
        try (var jar = new JarFile(path.toFile(), false)) {
            var manifest = jar.getManifest();
            boolean nativeType = manifest != null
                    && manifest.getMainAttributes().getValue("FMLModType") != null;
            boolean fabric = jar.getEntry(TransformerUtil.FABRIC_MOD_JSON) != null;
            var toml = jar.getEntry(TransformerUtil.MODS_TOML);
            if (toml == null) {
                return new ModJarMetadata(fabric && !nativeType, nativeType, Set.of());
            }

            try (var reader = new InputStreamReader(jar.getInputStream(toml), StandardCharsets.UTF_8)) {
                var config = TomlFormat.instance().createParser().parse(reader);
                if (!nativeType && config.contains(List.of("properties", PLACEHOLDER))) {
                    return new ModJarMetadata(fabric, false, Set.of());
                }

                return new ModJarMetadata(false, true, readModIds(config));
            }
        }
    }

    private static Set<String> readModIds(UnmodifiableConfig config) {
        Set<String> ids = new HashSet<>();
        List<UnmodifiableConfig> mods = config.getOrElse("mods", List.of());
        for (UnmodifiableConfig mod : mods) {
            String id = mod.get("modId");
            if (id == null) {
                continue;
            }
            ids.add(id);

            // FFAPI on 1.21.1 uses [[mods]].provides. Newer providers use a mod property.
            addAliases(ids, mod.get("provides"));
            addAliases(ids, config.get(List.of("modproperties", id, "fabric:provides")));
        }
        return Set.copyOf(ids);
    }

    private static void addAliases(Set<String> ids, Object value) {
        if (value instanceof List<?> aliases) {
            for (Object alias : aliases) {
                if (alias instanceof String name) {
                    ids.add(name);
                }
            }
        }
    }
}
