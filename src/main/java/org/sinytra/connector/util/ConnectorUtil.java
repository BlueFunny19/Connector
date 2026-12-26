package org.sinytra.connector.util;

import static cpw.mods.modlauncher.api.LambdaExceptionUtils.uncheck;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Set;

import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.Multimap;
import cpw.mods.modlauncher.api.ServiceRunner;
import org.jetbrains.annotations.Nullable;
import sun.misc.Unsafe;

import net.neoforged.fml.loading.FMLPaths;

import org.sinytra.connector.locator.EmbeddedDependencies;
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

    // NeoForge already supplies MixinExtras. Loading Fabric API alongside FFAPI duplicates its modules.
    public static final Collection<String> DISABLED_MODS = Set.of("fabric_api", "mixinextras");

    public static final Multimap<String, String> DEFAULT_GLOBAL_MOD_ALIASES = ImmutableMultimap.of(
            "cloth_config", "cloth-config2",
            "playeranimator", "player-animator",
            "trinkets_updated", "trinkets");

    public static void cache(@Nullable Path input, Path output, ServiceRunner action) {
        TransformerUtil.cache(input, output, action, EmbeddedDependencies.getJarCacheVersion());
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
