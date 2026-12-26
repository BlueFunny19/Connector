package org.sinytra.connector.util;

import static cpw.mods.modlauncher.api.LambdaExceptionUtils.uncheck;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.Multimap;
import cpw.mods.modlauncher.api.ServiceRunner;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.impl.metadata.EntrypointMetadata;
import org.jetbrains.annotations.Nullable;
import sun.misc.Unsafe;

import net.neoforged.fml.loading.FMLPaths;

import org.sinytra.connector.locator.EmbeddedDependencies;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;
import org.sinytra.connector.transformer.transform.TransformerUtil;

public final class ConnectorUtil {
    public static final Unsafe UNSAFE = uncheck(() -> {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        return (Unsafe) theUnsafe.get(null);
    });
    public static final MethodHandles.Lookup TRUSTED_LOOKUP = uncheck(() -> {
        Field hackfield = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
        return (MethodHandles.Lookup) ConnectorUtil.UNSAFE.getObject(ConnectorUtil.UNSAFE.staticFieldBase(hackfield),
                ConnectorUtil.UNSAFE.staticFieldOffset(hackfield));
    });
    public static final String FABRIC_MOD_JSON = TransformerUtil.FABRIC_MOD_JSON;
    public static final String MODS_TOML = TransformerUtil.MODS_TOML;
    public static final String CONNECTOR_MARKER = "connector_transformed";
    public static final Path CONNECTOR_FOLDER = FMLPaths.GAMEDIR.get().resolve(".cache/connector");
    public static final String CONNECTOR_MODID = "connector";
    public static final String CONNECTOR_ISSUE_TRACKER_URL = "https://github.com/Sinytra/Connector/issues";

    // Ugly hardcoded values
    // Never load fabric mods of these mod ids
    public static final Collection<String> DISABLED_MODS = Set.of(
            // No matter what, we remove upstream fabric api from loading to prevent it from conflicting with FFAPI
            // The unique mod filter isn't enough to handle api modules that have been left behind and not ported
            // I'm sorry for hardcoding this, but it seems to be the best way around
            "fabric_api",
            // Mixinextras is included by NeoForge
            "mixinextras");
    private static final String MIXINEXTRAS_MODID = "com_github_llamalad7_mixinextras";
    private static final Version MIXINEXTRAS_ENTRYPOINT_VERSION = uncheck(() -> Version.parse("0.2.0-beta.6"));
    // Common aliased mod dependencies that don't work with forge ports, which use a different modid.
    // They're too annoying to override individually in each mod, so we provide this small QoL feature for the user's
    // comfort
    public static final Multimap<String, String> DEFAULT_GLOBAL_MOD_ALIASES = ImmutableMultimap.of(
            "cloth_config", "cloth-config2",
            "playeranimator", "player-animator");

    public static void cache(@Nullable Path input, Path output, ServiceRunner action) {
        TransformerUtil.cache(input, output, action, EmbeddedDependencies.getJarCacheVersion());
    }

    public static List<EntrypointMetadata> filterMixinExtrasEntrypoints(List<EntrypointMetadata> entrypoints) {
        return FabricLoader.getInstance().getModContainer(MIXINEXTRAS_MODID)
                .filter(mod -> mod.getMetadata().getVersion().compareTo(MIXINEXTRAS_ENTRYPOINT_VERSION) >= 0)
                .map(mod -> entrypoints.stream()
                        .filter(metadata -> !FabricMetadataTransformer.DISABLED_MIXINEXTRAS_ENTRYPOINTS
                                .contains(metadata.getValue()))
                        .toList())
                .orElse(entrypoints);
    }

    public static boolean isValidURL(String str) {
        if (str == null) {
            return false;
        }
        try {
            new URL(str);
            return true;
        } catch (MalformedURLException e) {
            return false;
        }
    }

    private ConnectorUtil() {
    }
}
