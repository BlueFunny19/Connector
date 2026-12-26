package org.sinytra.connector.transformer.jar;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import org.sinytra.adapter.api.ZipClassLookup;

public final class SimpleClassLookup extends ZipClassLookup implements Closeable {
    private final ZipFile file;

    private SimpleClassLookup(ZipFile file) {
        super(file);
        this.file = file;
    }

    public static SimpleClassLookup open(Path path) throws IOException {
        return new SimpleClassLookup(new ZipFile(path.toFile()));
    }

    @Override
    public void close() throws IOException {
        this.file.close();
    }
}
