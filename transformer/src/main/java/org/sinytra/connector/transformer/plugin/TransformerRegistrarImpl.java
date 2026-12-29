package org.sinytra.connector.transformer.plugin;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.google.common.graph.GraphBuilder;
import com.google.common.graph.MutableGraph;
import org.jetbrains.annotations.Nullable;

import net.neoforged.art.api.Transformer;
import net.neoforged.fml.loading.toposort.TopologicalSort;

import org.sinytra.connector.transformer.api.TransformerRegistrar;

final class TransformerRegistrarImpl implements TransformerRegistrar {
    private final Map<String, Registration> registrations = new LinkedHashMap<>();

    @Override
    public void registerBefore(String name, Set<String> runsBefore, Transformer transformer) {
        register(name, runsBefore, null, transformer);
    }

    @Override
    public void registerAfter(String name, Set<String> runsAfter, Transformer transformer) {
        register(name, null, runsAfter, transformer);
    }

    @Override
    public void register(String name, @Nullable Set<String> runsBefore, @Nullable Set<String> runsAfter,
            OrderingHint ordering, Transformer transformer) {
        var registration = new Registration(
                runsBefore == null ? Set.of() : Set.copyOf(runsBefore),
                runsAfter == null ? Set.of() : Set.copyOf(runsAfter),
                Objects.requireNonNull(ordering),
                Objects.requireNonNull(transformer));

        if (this.registrations.putIfAbsent(Objects.requireNonNull(name), registration) != null) {
            throw new IllegalStateException("Duplicate transformer " + name);
        }
    }

    @SuppressWarnings("UnstableApiUsage")
    List<Transformer> getSortedTransformers() {
        MutableGraph<String> graph = GraphBuilder.directed().build();
        this.registrations.keySet().forEach(graph::addNode);

        // Dependencies on optional plugins only constrain the order if both ends are present.
        this.registrations.forEach((name, registration) -> {
            for (String other : registration.runsBefore()) {
                if (!name.equals(other) && this.registrations.containsKey(other)) {
                    graph.putEdge(name, other);
                }
            }
            for (String other : registration.runsAfter()) {
                if (!name.equals(other) && this.registrations.containsKey(other)) {
                    graph.putEdge(other, name);
                }
            }
        });

        Comparator<String> order = Comparator.comparing((String name) -> this.registrations.get(name).ordering())
                .thenComparing(Comparator.naturalOrder());
        return TopologicalSort.topologicalSort(graph, order).stream()
                .map(name -> this.registrations.get(name).transformer())
                .toList();
    }

    private record Registration(Set<String> runsBefore, Set<String> runsAfter, OrderingHint ordering,
            Transformer transformer) {
    }
}
