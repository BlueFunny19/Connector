package org.sinytra.connector.transformer.jar;

import java.io.Closeable;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import net.neoforged.art.api.ClassProvider;

import org.sinytra.adapter.api.ClassLookup;

public final class SimpleClassLookup implements ClassLookup, Closeable {
    private final ClassProvider upstream;

    private final Map<String, Optional<ClassNode>> classCache = new ConcurrentHashMap<>();

    public SimpleClassLookup(ClassProvider upstream) {
        this.upstream = upstream;
    }

    @Override
    public void close() throws IOException {
        this.upstream.close();
    }

    @Override
    public Optional<ClassNode> getClass(String name) {
        return this.classCache.computeIfAbsent(name, s -> this.upstream.getClassBytes(name)
                .map(data -> {
                    ClassReader reader = new ClassReader(data);
                    ClassNode node = new ClassNode();
                    reader.accept(node, 0);
                    return node;
                }));
    }
}
