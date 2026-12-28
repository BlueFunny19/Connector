package org.sinytra.connector.locator;

import static cpw.mods.modlauncher.api.LambdaExceptionUtils.uncheck;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.metadata.ContactInformation;
import net.fabricmc.loader.api.metadata.CustomValue;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.api.metadata.ModEnvironment;
import net.fabricmc.loader.api.metadata.Person;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.metadata.EntrypointMetadata;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.ModDependencyImpl;
import net.fabricmc.loader.impl.metadata.NestedJarEntry;

import org.sinytra.connector.transformer.DependencyConfiguration;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;

/**
 * A wrapper around {@link LoaderModMetadata} allowing us to tweak certain properties
 * to accommodate FML constraints, such as the modid and mod version.
 */
public class ConnectorFabricModMetadata implements LoaderModMetadata {
    private final LoaderModMetadata wrapped;
    private final String normalModid;
    private final Set<String> provides;

    public ConnectorFabricModMetadata(LoaderModMetadata wrapped, DependencyConfiguration dependencies,
            Map<String, String> providers) {
        this.wrapped = wrapped;
        this.normalModid = FabricMetadataTransformer.normalizeModId(wrapped.getId());
        var aliases = new HashSet<>(wrapped.getProvides());
        aliases.add(wrapped.getId());
        aliases.addAll(FabricLoaderImpl.INSTANCE.getModAliases(this.normalModid));
        // Never enter the solver as a second provider of an installed real ID.
        aliases.removeIf(id -> id.equals(providers.get(id)));
        this.provides = Set.copyOf(aliases);
        applyAliases(dependencies);
    }

    private void applyAliases(DependencyConfiguration configuration) {
        // Only now do we know every installed mod, including nested Fabric and native providers.
        var required = new HashSet<String>();
        for (var dependency : getDependencies()) {
            if (dependency.getKind() == ModDependency.Kind.DEPENDS) {
                required.add(dependency.getModId());
            }
        }

        var result = new ArrayList<ModDependency>();
        for (var dependency : getDependencies()) {
            var alternative = dependency.getKind() == ModDependency.Kind.DEPENDS
                    ? configuration.findAlternative(dependency.getModId())
                    : null;
            if (alternative == null) {
                result.add(dependency);
            } else if (required.add(alternative)) {
                result.add(uncheck(() -> new ModDependencyImpl(ModDependency.Kind.DEPENDS, alternative, List.of("*"))));
            }
        }
        setDependencies(result);
    }

    /**
     * Adjust version to accommodate Java Module System requirements
     */
    private static String normalizeVersion(String version) {
        return version.replace("+", "_");
    }

    public String getNormalizedVersion() {
        return normalizeVersion(getVersion().getFriendlyString());
    }

    @Override
    public String getId() {
        return this.normalModid;
    }

    @Override
    public int getSchemaVersion() {
        return this.wrapped.getSchemaVersion();
    }

    @Override
    public Map<String, String> getLanguageAdapterDefinitions() {
        return this.wrapped.getLanguageAdapterDefinitions();
    }

    @Override
    public Collection<NestedJarEntry> getJars() {
        return this.wrapped.getJars();
    }

    @Override
    public Collection<String> getMixinConfigs(EnvType type) {
        return this.wrapped.getMixinConfigs(type);
    }

    @Override
    public String getClassTweaker() {
        return this.wrapped.getClassTweaker();
    }

    @Override
    public boolean loadsInEnvironment(EnvType type) {
        return this.wrapped.loadsInEnvironment(type);
    }

    @Override
    public Collection<String> getOldInitializers() {
        return this.wrapped.getOldInitializers();
    }

    @Override
    public List<EntrypointMetadata> getEntrypoints(String type) {
        return this.wrapped.getEntrypoints(type);
    }

    @Override
    public Collection<String> getEntrypointKeys() {
        return this.wrapped.getEntrypointKeys();
    }

    @Override
    public void emitFormatWarnings() {
        this.wrapped.emitFormatWarnings();
    }

    @Override
    public void setVersion(Version version) {
        this.wrapped.setVersion(version);
    }

    @Override
    public void setDependencies(Collection<ModDependency> dependencies) {
        this.wrapped.setDependencies(dependencies);
    }

    @Override
    public String getType() {
        return this.wrapped.getType();
    }

    @Override
    public Collection<String> getProvides() {
        return this.provides;
    }

    @Override
    public Version getVersion() {
        return this.wrapped.getVersion();
    }

    @Override
    public ModEnvironment getEnvironment() {
        return this.wrapped.getEnvironment();
    }

    @Override
    public Collection<ModDependency> getDependencies() {
        return this.wrapped.getDependencies();
    }

    @Override
    public String getName() {
        return this.wrapped.getName();
    }

    @Override
    public String getDescription() {
        return this.wrapped.getDescription();
    }

    @Override
    public Collection<Person> getAuthors() {
        return this.wrapped.getAuthors();
    }

    @Override
    public Collection<Person> getContributors() {
        return this.wrapped.getContributors();
    }

    @Override
    public ContactInformation getContact() {
        return this.wrapped.getContact();
    }

    @Override
    public Collection<String> getLicense() {
        return this.wrapped.getLicense();
    }

    @Override
    public Optional<String> getIconPath(int size) {
        return this.wrapped.getIconPath(size);
    }

    @Override
    public boolean containsCustomValue(String key) {
        return this.wrapped.containsCustomValue(key);
    }

    @Override
    public CustomValue getCustomValue(String key) {
        return this.wrapped.getCustomValue(key);
    }

    @Override
    public Map<String, CustomValue> getCustomValues() {
        return this.wrapped.getCustomValues();
    }

    @Override
    public boolean containsCustomElement(String key) {
        return this.wrapped.containsCustomValue(key);
    }
}
