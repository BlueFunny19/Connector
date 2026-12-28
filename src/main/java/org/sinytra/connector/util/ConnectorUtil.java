package org.sinytra.connector.util;

import static cpw.mods.modlauncher.api.LambdaExceptionUtils.uncheck;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collection;
import java.util.Set;

import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.Multimap;
import sun.misc.Unsafe;

import net.neoforged.fml.loading.FMLPaths;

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
    // FML keeps reading the mapped files after discovery. Hold the lease for the JVM lifetime.
    private static final CacheDirectory CACHE = uncheck(() -> reserveCache(FMLPaths.GAMEDIR.get().resolve(".cache")));
    public static final Path CONNECTOR_FOLDER = CACHE.path();
    public static final String CONNECTOR_MODID = "connector";

    // NeoForge already supplies MixinExtras. Loading Fabric API alongside FFAPI duplicates its modules.
    public static final Collection<String> DISABLED_MODS = Set.of("fabric_api", "mixinextras");

    public static final Multimap<String, String> DEFAULT_GLOBAL_MOD_ALIASES = ImmutableMultimap.of(
            "cloth_config", "cloth-config2",
            "playeranimator", "player-animator",
            "trinkets_updated", "trinkets");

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

    private record CacheDirectory(Path path, FileLock lock) {
    }

    private static CacheDirectory reserveCache(Path root) throws IOException {
        for (int slot = 1;; slot++) {
            Path path = root.resolve(slot == 1 ? "connector" : "connector-" + slot);
            Files.createDirectories(path);
            var channel = FileChannel.open(path.resolve("cache.lock"), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE);
            FileLock lock = null;
            try {
                lock = channel.tryLock();
                if (lock != null) {
                    return new CacheDirectory(path, lock);
                }
            } finally {
                if (lock == null) {
                    channel.close();
                }
            }
        }
    }

    private ConnectorUtil() {
    }
}
