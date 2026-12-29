package org.sinytra.connector.locator.filter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.jarcontents.JarResource;

import org.sinytra.connector.transformer.transform.TransformerUtil;

final class PackageSupplement implements AutoCloseable {
    private final Path output;
    private final List<JarContents> nativeLibraries;
    private final ClassLoader parentLoader;
    private final Set<String> pluginPackages = new HashSet<>();
    private final Set<String> copied = new HashSet<>();
    private Path temporary;
    private JarOutputStream jar;

    PackageSupplement(Path output, List<JarContents> nativeLibraries, ClassLoader parentLoader) throws IOException {
        this.output = output;
        this.nativeLibraries = nativeLibraries;
        this.parentLoader = parentLoader;
        Files.deleteIfExists(output);
        for (JarContents library : nativeLibraries) {
            this.pluginPackages.addAll(TransformerUtil.getPackages(library));
        }
    }

    boolean hasPackage(String name) {
        return this.pluginPackages.contains(name);
    }

    void addMissingClasses(JarContents donor, Set<String> gamePackages) throws IOException {
        // FML loads plugins through one URL loader that rejects filtered jars. Only fill class holes there;
        // claiming the package in a game module would prevent the fallback loader from supplying native classes.
        try {
            donor.visitContent((path, resource) -> {
                if (!path.endsWith(".class")) {
                    return;
                }
                String pkg = SplitPackageMerger.packageName(path);
                if (hasPackage(pkg) && !gamePackages.contains(pkg) && !this.copied.contains(path)
                        && !hasNativeClass(path)) {
                    try {
                        copyClass(path, resource);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private boolean hasNativeClass(String path) {
        for (JarContents library : this.nativeLibraries) {
            if (library.containsFile(path)) {
                return true;
            }
        }
        return this.parentLoader.getResource(path) != null;
    }

    private void copyClass(String path, JarResource resource) throws IOException {
        if (this.jar == null) {
            this.temporary = Files.createTempFile(this.output.toAbsolutePath().getParent(), "package-supplement-",
                    ".jar");
            this.jar = new JarOutputStream(Files.newOutputStream(this.temporary));
        }
        var entry = new JarEntry(path);
        entry.setTime(TransformerUtil.ZIP_TIME);
        this.jar.putNextEntry(entry);
        try (var input = resource.open()) {
            input.transferTo(this.jar);
        }
        this.jar.closeEntry();
        this.copied.add(path);
    }

    boolean publish() throws IOException {
        if (this.jar == null) {
            return false;
        }
        this.jar.close();
        this.jar = null;
        TransformerUtil.replace(this.temporary, this.output);
        this.temporary = null;
        return true;
    }

    @Override
    public void close() throws IOException {
        try {
            if (this.jar != null) {
                this.jar.close();
            }
        } finally {
            if (this.temporary != null) {
                Files.deleteIfExists(this.temporary);
            }
        }
    }
}
