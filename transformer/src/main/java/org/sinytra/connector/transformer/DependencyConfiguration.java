package org.sinytra.connector.transformer;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.jetbrains.annotations.Nullable;

import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;

public record DependencyConfiguration(Collection<String> knownMods, Map<String, Collection<String>> aliases,
        Map<String, String> providerAliases) {
    public DependencyConfiguration(Collection<String> knownMods, Map<String, Collection<String>> aliases) {
        this(knownMods, aliases, Map.of());
    }

    public static DependencyConfiguration withProviders(Collection<String> knownMods,
            Map<String, ? extends Collection<String>> aliases, Collection<? extends LoaderModMetadata> selected) {
        return withProviders(knownMods, aliases, selected, Map.of());
    }

    public static DependencyConfiguration withProviders(Collection<String> knownMods,
            Map<String, ? extends Collection<String>> aliases, Collection<? extends LoaderModMetadata> selected,
            Map<String, ? extends Collection<String>> admittedProvides) {
        var installed = new HashSet<>(knownMods);
        var normalizedIds = new HashMap<String, String>();
        var providedIds = new HashMap<String, String>();
        admittedProvides.forEach((id, provided) -> {
            for (String alias : provided) {
                providedIds.merge(alias, id, DependencyConfiguration::firstId);
            }
        });
        for (LoaderModMetadata metadata : selected) {
            String id = metadata.getId();
            String canonical = FabricMetadataTransformer.normalizeModId(id);
            installed.add(canonical);
            if (!id.equals(canonical)) {
                normalizedIds.put(id, canonical);
            }
            for (String alias : metadata.getProvides()) {
                providedIds.merge(alias, canonical, DependencyConfiguration::firstId);
            }
        }

        // A primary ID outranks a declaration of provides, even if its original spelling needs normalization.
        providedIds.putAll(normalizedIds);
        installed.forEach(providedIds::remove);

        var configured = new HashMap<String, Collection<String>>();
        aliases.forEach((id, replacements) -> {
            String provider = installed.contains(id) ? id : normalizedIds.get(id);
            if (provider != null) {
                configured.computeIfAbsent(provider, ignored -> new HashSet<>()).addAll(replacements);
            }
        });
        return new DependencyConfiguration(Set.copyOf(installed), configured, Map.copyOf(providedIds));
    }

    @Nullable
    public String findAlternative(String modId) {
        if (this.knownMods.contains(modId)) {
            return null;
        }

        String provider = this.providerAliases.get(modId);
        if (provider != null) {
            return provider;
        }

        return this.aliases.entrySet().stream()
                .filter(entry -> entry.getValue().contains(modId) && this.knownMods.contains(entry.getKey()))
                .map(Map.Entry::getKey)
                .min(String::compareTo)
                .orElse(null);
    }

    public Map<String, String> activeAliases() {
        var active = activeConfiguredAliases();
        active.putAll(this.providerAliases);
        return active;
    }

    public String cacheKey() {
        var configured = activeConfiguredAliases();
        String aliasesKey = configured.isEmpty() ? "" : ",aliases=" + configured;
        // Configured substitutes may use unrelated versions; genuine aliases retain their predicates.
        String providersKey = this.providerAliases.isEmpty() ? "" : ",providers=" + new TreeMap<>(this.providerAliases);
        return aliasesKey + providersKey;
    }

    private Map<String, String> activeConfiguredAliases() {
        var active = new TreeMap<String, String>();
        this.aliases.forEach((name, replacements) -> {
            if (this.knownMods.contains(name)) {
                for (String alias : replacements) {
                    if (!this.knownMods.contains(alias) && !this.providerAliases.containsKey(alias)) {
                        active.merge(alias, name, DependencyConfiguration::firstId);
                    }
                }
            }
        });
        return active;
    }

    private static String firstId(String left, String right) {
        return left.compareTo(right) <= 0 ? left : right;
    }
}
