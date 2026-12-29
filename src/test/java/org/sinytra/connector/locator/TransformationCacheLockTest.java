package org.sinytra.connector.locator;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TransformationCacheLockTest {
    @Test
    void boundsContentionAndLetsAnotherLaunchAcquireAfterRelease(@TempDir Path cache) throws Exception {
        String launcher = File.separatorChar == '\\' ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", launcher);
        String classpath = classpathEntry(Contender.class) + File.pathSeparator
                + classpathEntry(TransformationCacheLock.class);
        try (var owner = TransformationCacheLock.acquire(cache, Duration.ZERO);
                var reader = Executors.newVirtualThreadPerTaskExecutor()) {
            Process contender = new ProcessBuilder(java.toString(), "-cp", classpath, Contender.class.getName(),
                    cache.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try (var output = contender.inputReader(UTF_8); var input = contender.getOutputStream()) {
                try {
                    String rejection = reader.submit(output::readLine).get(10, SECONDS);
                    assertNotNull(rejection);
                    assertTrue(rejection.startsWith("Timed out"), () -> "Rejection: " + rejection);
                    assertTrue(rejection.contains("Close the other game instance"));
                    owner.close();

                    assertEquals("acquired", reader.submit(output::readLine).get(10, SECONDS));
                    var stillOwned = assertThrows(IOException.class,
                            () -> TransformationCacheLock.acquire(cache, Duration.ZERO));
                    assertTrue(stillOwned.getMessage().contains(cache.toString()));
                    input.write('\n');
                    input.flush();
                    assertEquals(0, contender.onExit().get(10, SECONDS).exitValue());
                } finally {
                    contender.destroyForcibly();
                }
            }
        }
    }

    private static Path classpathEntry(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }

    public static final class Contender {
        public static void main(String[] args) throws IOException {
            Path cache = Path.of(args[0]);
            try (var unexpected = TransformationCacheLock.acquire(cache, Duration.ofMillis(100))) {
                throw new AssertionError("Acquired the transformation cache while another launch owned it");
            } catch (IOException failure) {
                System.out.println(failure.getMessage());
            }

            try (var lock = TransformationCacheLock.acquire(cache, Duration.ofSeconds(10))) {
                System.out.println("acquired");
                if (System.in.read() == -1) {
                    throw new AssertionError("Owner disconnected before allowing the contender to release its lock");
                }
            }
        }
    }
}
