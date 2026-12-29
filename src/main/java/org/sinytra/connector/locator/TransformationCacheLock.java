package org.sinytra.connector.locator;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import net.neoforged.fml.loading.FMLLoader;

final class TransformationCacheLock {
    private static final Duration LAUNCH_TIMEOUT = Duration.ofSeconds(5);
    private static final long RETRY_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(50);

    private TransformationCacheLock() {
    }

    static void acquireForLaunch() throws IOException {
        FMLLoader loader = FMLLoader.getCurrent();
        // Cache suppression skips reuse, not writes. An empty batch still invalidates the generated adapter.
        FileChannel channel = acquire(ConnectorTransformerEnvironment.getCacheDir(), LAUNCH_TIMEOUT);
        try {
            // FML continues to use the cache paths after discovery completes.
            loader.addCloseCallback(channel);
        } catch (RuntimeException | Error failure) {
            closeAfterFailure(channel, failure);
            throw failure;
        }
    }

    static FileChannel acquire(Path cacheDirectory, Duration timeout) throws IOException {
        Path lockFile = cacheDirectory.resolve("transformation.lock").toAbsolutePath();
        FileChannel channel;
        try {
            Files.createDirectories(lockFile.getParent());
            // Keep the lock file in place so contenders always lock the same file.
            channel = FileChannel.open(lockFile, CREATE, WRITE);
        } catch (IOException failure) {
            throw new IOException("Cannot open Connector transformation cache lock " + lockFile, failure);
        }

        try {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (true) {
                if (channel.tryLock() != null) {
                    return channel;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, RETRY_INTERVAL_NANOS));
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            IOException interrupted = new IOException("Interrupted waiting for Connector cache lock " + lockFile,
                    failure);
            closeAfterFailure(channel, interrupted);
            throw interrupted;
        } catch (OverlappingFileLockException failure) {
            IOException occupied = new IOException("Connector cache lock is already held in this JVM: " + lockFile,
                    failure);
            closeAfterFailure(channel, occupied);
            throw occupied;
        } catch (IOException failure) {
            IOException inaccessible = new IOException("Cannot acquire Connector transformation cache lock " + lockFile,
                    failure);
            closeAfterFailure(channel, inaccessible);
            throw inaccessible;
        } catch (RuntimeException | Error failure) {
            closeAfterFailure(channel, failure);
            throw failure;
        }

        IOException busy = new IOException("Timed out after " + timeout.toMillis() + " ms waiting for Connector cache "
                + "lock " + lockFile + ". Close the other game instance using this cache and try again.");
        closeAfterFailure(channel, busy);
        throw busy;
    }

    private static void closeAfterFailure(FileChannel channel, Throwable failure) {
        try {
            channel.close();
        } catch (IOException closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }
}
