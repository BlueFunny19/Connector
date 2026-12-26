package org.sinytra.connector.transformer;

import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;

import org.jetbrains.annotations.Nullable;

public record DependencyConfiguration(Collection<String> knownMods, Map<String, Collection<String>> aliases) {
    @Nullable
    public String findAlternative(String modId) {
        if (this.knownMods.contains(modId)) {
            return null;
        }

        return this.aliases.entrySet().stream()
                .filter(entry -> entry.getValue().contains(modId) && this.knownMods.contains(entry.getKey()))
                .map(Map.Entry::getKey)
                .min(String::compareTo)
                .orElse(null);
    }

    public Map<String, String> activeAliases() {
        var active = new TreeMap<String, String>();
        this.aliases.forEach((name, replacements) -> {
            if (this.knownMods.contains(name)) {
                for (String alias : replacements) {
                    if (!this.knownMods.contains(alias)) {
                        active.put(alias, findAlternative(alias));
                    }
                }
            }
        });

        return active;
    }

    public String cacheKey() {
        var active = activeAliases();
        return active.isEmpty() ? "" : ",aliases=" + active;
    }
}
