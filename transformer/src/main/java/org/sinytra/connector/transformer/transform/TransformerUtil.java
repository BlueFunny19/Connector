package org.sinytra.connector.transformer.transform;

import java.io.IOException;
import java.lang.module.InvalidModuleDescriptorException;
import java.lang.module.ModuleDescriptor;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Set;
import java.util.concurrent.Callable;

import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.jarmoduleinfo.JarModuleInfo;

public final class TransformerUtil {
    public static final String FABRIC_MOD_JSON = "fabric.mod.json";
    public static final long ZIP_TIME = 318211200000L;
    public static final String METADATA_MARKER = "connector:active";
    public static final String LAUNCHPAD_MARKER = "launchpad:compatible";

    public static Collection<String> getPackages(JarContents contents) {
        try {
            if (contents.containsFile("module-info.class")) {
                return JarModuleInfo.from(contents).createDescriptor(contents).packages();
            }
            // A Fabric filename need not be a legal automatic module name.
            var builder = ModuleDescriptor.newAutomaticModule("connector.scan");
            JarModuleInfo.scanAutomaticModule(contents, builder);
            return builder.build().packages();
        } catch (InvalidModuleDescriptorException e) {
            return Set.of();
        }
    }

    public static void replace(Path temporary, Path output) throws IOException {
        try {
            Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static <T> T uncheck(Callable<T> task) {
        try {
            return task.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private TransformerUtil() {
    }
}
