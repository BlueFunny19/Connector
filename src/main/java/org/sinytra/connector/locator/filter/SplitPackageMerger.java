package org.sinytra.connector.locator.filter;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.jarcontents.JarContents.FilteredPath;
import net.neoforged.fml.jarcontents.JarContents.PathFilter;
import net.neoforged.fml.jarmoduleinfo.JarModuleInfo;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFile.Type;

import org.sinytra.connector.transformer.transform.TransformerUtil;

public final class SplitPackageMerger {
    private SplitPackageMerger() {
    }

    public static MergeResult mergeSplitPackages(List<SplitInputPath> inputs, Iterable<IModFile> existing,
            Path supplementPath) throws IOException {
        return merge(inputs, existing, FMLLoader.getCurrent().getCurrentClassLoader(), supplementPath);
    }

    static MergeResult merge(List<SplitInputPath> inputs, Iterable<IModFile> existing, ClassLoader parentLoader,
            Path supplementPath) throws IOException {
        Set<String> gamePackages = new HashSet<>();
        List<JarContents> pluginLibraries = new ArrayList<>();
        for (IModFile file : existing) {
            if (file.getType() == Type.LIBRARY) {
                pluginLibraries.add(file.getContents());
            } else {
                gamePackages.addAll(TransformerUtil.getPackages(file.getContents()));
            }
        }
        Set<String> classpathPackages = new HashSet<>();
        for (ClassLoader loader = parentLoader; loader != null; loader = loader.getParent()) {
            classpathPackages.addAll(loader.getUnnamedModule().getPackages());
        }

        // Among Fabric game modules, the first selected mod owns each package without absorbing mod metadata.
        Map<String, Merge> owners = new HashMap<>();
        List<Merge> merges = new ArrayList<>(inputs.size());
        try (var supplement = new PackageSupplement(supplementPath, pluginLibraries, parentLoader)) {
            for (SplitInputPath input : inputs) {
                var current = new Merge(input);
                merges.add(current);
                if (input.type() == Type.LIBRARY) {
                    continue;
                }
                try (JarContents contents = JarContents.ofPath(input.path())) {
                    boolean extendsPlugin = false;
                    for (String pkg : JarModuleInfo.scanModulePackages(contents)) {
                        if (gamePackages.contains(pkg)) {
                            current.excluded.add(pkg);
                        } else if (supplement.hasPackage(pkg)) {
                            current.excluded.add(pkg);
                            extendsPlugin = true;
                        } else if (classpathPackages.contains(pkg)) {
                            current.excluded.add(pkg);
                        } else {
                            Merge owner = owners.putIfAbsent(pkg, current);
                            if (owner != null) {
                                current.excluded.add(pkg);
                                owner.additional.computeIfAbsent(input.path(), _ -> new HashSet<>()).add(pkg);
                            }
                        }
                    }
                    if (extendsPlugin) {
                        supplement.addMissingClasses(contents, gamePackages);
                    }
                }
            }
            return new MergeResult(merges.stream().map(Merge::finish).toList(), supplement.publish());
        }
    }

    private static final class Merge {
        private final SplitInputPath input;
        private final Set<String> excluded = new HashSet<>();
        private final Map<Path, Set<String>> additional = new LinkedHashMap<>();

        private Merge(SplitInputPath input) {
            this.input = input;
        }

        private FilteredPaths finish() {
            PathFilter filter = this.input.type() == Type.LIBRARY
                    ? null
                    : path -> !path.startsWith("META-INF/versions/")
                            && (path.endsWith("/") || this.excluded.isEmpty()
                                    || !this.excluded.contains(packageName(path)));
            List<FilteredPath> paths = new ArrayList<>(1 + this.additional.size());
            paths.add(new FilteredPath(this.input.path(), filter));
            this.additional.forEach((path, packages) -> paths.add(new FilteredPath(path,
                    resource -> resource.endsWith("/") || packages.contains(packageName(resource)))));
            return new FilteredPaths(paths, this.input.type());
        }
    }

    static String packageName(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash).replace('/', '.');
    }

    public record MergeResult(List<FilteredPaths> jars, boolean hasPluginSupplement) {
    }

    public record SplitInputPath(Path path, Type type) {
    }

    public record FilteredPaths(Collection<FilteredPath> paths, Type type) {
    }
}
