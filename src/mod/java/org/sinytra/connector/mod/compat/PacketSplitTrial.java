package org.sinytra.connector.mod.compat;

import java.util.IdentityHashMap;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.RegistryFriendlyByteBuf;

/** Records the first read position of each payload until the complete trial packet has been encoded. */
public final class PacketSplitTrial implements AutoCloseable {
    private static final ThreadLocal<PacketSplitTrial> CURRENT = new ThreadLocal<>();

    private final PacketSplitTrial previous;
    @Nullable
    private Map<RegistryFriendlyByteBuf, Integer> positions;

    public PacketSplitTrial() {
        this.previous = CURRENT.get();
        CURRENT.set(this);
    }

    public static void track(RegistryFriendlyByteBuf payload) {
        var trial = CURRENT.get();
        if (trial != null) {
            if (trial.positions == null) {
                trial.positions = new IdentityHashMap<>(1);
            }
            trial.positions.putIfAbsent(payload, payload.readerIndex());
        }
    }

    @Override
    public void close() {
        if (this.previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(this.previous);
        }
        if (this.positions != null) {
            this.positions.forEach(RegistryFriendlyByteBuf::readerIndex);
        }
    }
}
