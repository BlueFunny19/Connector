package org.sinytra.connector.mod.compat;

import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;

import it.unimi.dsi.fastutil.ints.AbstractInt2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import org.jetbrains.annotations.Nullable;

import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

public final class ParticleProviderMap extends AbstractInt2ObjectMap<ParticleProvider<?>> {
    private final Map<Identifier, ParticleProvider<?>> providers;
    private final ObjectSet<Entry<ParticleProvider<?>>> entries = new BasicEntrySet<>(this) {
        @Override
        public ObjectIterator<Entry<ParticleProvider<?>>> iterator() {
            return new ProviderIterator();
        }

        @Override
        public void clear() {
            ParticleProviderMap.this.clear();
        }
    };

    public ParticleProviderMap(Map<Identifier, ParticleProvider<?>> providers) {
        this.providers = providers;
    }

    private static @Nullable Identifier keyForId(int id) {
        // The holder lookup handles gaps in NeoForge's registry ID mappings.
        var holder = BuiltInRegistries.PARTICLE_TYPE.get(id).orElse(null);
        return holder == null ? null : holder.key().identifier();
    }

    private static boolean hasId(Identifier key) {
        var registry = BuiltInRegistries.PARTICLE_TYPE;
        var type = registry.getValue(key);
        // getValue resolves registry aliases, but only the canonical key belongs to the ID view.
        return type != null && key.equals(registry.getKey(type)) && registry.getId(type) >= 0;
    }

    @Override
    public ParticleProvider<?> get(int id) {
        return getOrDefault(id, defRetValue);
    }

    @Override
    public ParticleProvider<?> getOrDefault(int id, ParticleProvider<?> defaultValue) {
        var key = keyForId(id);
        return key == null ? defaultValue : providers.getOrDefault(key, defaultValue);
    }

    @Override
    public boolean containsKey(int id) {
        var key = keyForId(id);
        return key != null && providers.containsKey(key);
    }

    @Override
    public boolean containsValue(Object value) {
        for (var entry : providers.entrySet()) {
            if (Objects.equals(value, entry.getValue()) && hasId(entry.getKey())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public ParticleProvider<?> put(int id, ParticleProvider<?> value) {
        var key = keyForId(id);
        if (key == null) {
            throw new IllegalArgumentException("Unknown particle type ID: " + id);
        }
        if (defRetValue == null) {
            return providers.put(key, value);
        }
        var previous = providers.getOrDefault(key, defRetValue);
        providers.put(key, value);
        return previous;
    }

    @Override
    public ParticleProvider<?> remove(int id) {
        var key = keyForId(id);
        if (key == null) {
            return defRetValue;
        }
        if (defRetValue == null) {
            return providers.remove(key);
        }
        var previous = providers.getOrDefault(key, defRetValue);
        providers.remove(key);
        return previous;
    }

    @Override
    public boolean remove(int id, Object value) {
        var key = keyForId(id);
        return key != null && providers.remove(key, value);
    }

    @Override
    public boolean isEmpty() {
        for (var key : providers.keySet()) {
            if (hasId(key)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int size() {
        var size = 0;
        for (var key : providers.keySet()) {
            if (hasId(key)) {
                size++;
            }
        }
        return size;
    }

    @Override
    public void clear() {
        providers.keySet().removeIf(ParticleProviderMap::hasId);
    }

    @Override
    public ObjectSet<Entry<ParticleProvider<?>>> int2ObjectEntrySet() {
        return entries;
    }

    private final class ProviderIterator implements ObjectIterator<Entry<ParticleProvider<?>>> {
        // Walk the registry so looking ahead doesn't interfere with removal from the provider map.
        private final Iterator<Holder.Reference<ParticleType<?>>> particles = BuiltInRegistries.PARTICLE_TYPE
                .listElements().iterator();
        private @Nullable Holder.Reference<ParticleType<?>> next;
        private @Nullable Identifier currentKey;

        @Override
        public boolean hasNext() {
            while (next == null && particles.hasNext()) {
                var particle = particles.next();
                if (particle != null && providers.containsKey(particle.key().identifier())) {
                    next = particle;
                }
            }
            return next != null;
        }

        @Override
        public Entry<ParticleProvider<?>> next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            var particle = next;
            next = null;
            currentKey = particle.key().identifier();
            return new ProviderEntry(BuiltInRegistries.PARTICLE_TYPE.getId(particle.value()), currentKey);
        }

        @Override
        public void remove() {
            if (currentKey == null) {
                throw new IllegalStateException();
            }
            providers.remove(currentKey);
            currentKey = null;
        }
    }

    private final class ProviderEntry implements Entry<ParticleProvider<?>> {
        private final int id;
        private final Identifier key;

        private ProviderEntry(int id, Identifier key) {
            this.id = id;
            this.key = key;
        }

        @Override
        public int getIntKey() {
            return id;
        }

        @Override
        public ParticleProvider<?> getValue() {
            return providers.get(key);
        }

        @Override
        public ParticleProvider<?> setValue(ParticleProvider<?> value) {
            return providers.put(key, value);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Map.Entry<?, ?> entry && entry.getKey() instanceof Integer otherId
                    && id == otherId && Objects.equals(getValue(), entry.getValue());
        }

        @Override
        public int hashCode() {
            return id ^ Objects.hashCode(getValue());
        }

        @Override
        public String toString() {
            return id + "=>" + getValue();
        }
    }
}
