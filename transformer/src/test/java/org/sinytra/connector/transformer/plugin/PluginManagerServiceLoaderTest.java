package org.sinytra.connector.transformer.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.sinytra.adapter.api.MethodPatch;
import org.sinytra.connector.transformer.api.PatchRegistrar;
import org.sinytra.connector.transformer.api.TransformerContext;
import org.sinytra.connector.transformer.api.TransformerPlugin;

public class PluginManagerServiceLoaderTest {
    private static final String HEALTHY_ID = "test:healthy";

    @Test
    void logsBrokenConstructorAndAllowsLaterProviderToRegisterPatches(@TempDir Path directory) throws IOException {
        ClassLoader loader = serviceLoader(directory, BrokenProvider.class, BuiltinConnectorPlugin.class,
                HealthyProvider.class);
        var loggedFailure = new AtomicReference<Throwable>();
        var logger = (Logger) LogManager.getLogger(PluginManager.class);
        var configuration = logger.getContext().getConfiguration().getLoggerConfig(logger.getName());
        var appender = new AbstractAppender("plugin-constructor-test", null, null, false, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                if (logger.getName().equals(event.getLoggerName())
                        && event.getMessage().getFormattedMessage().contains(BrokenProvider.class.getName())) {
                    loggedFailure.set(event.getThrown());
                }
            }
        };

        appender.start();
        configuration.addAppender(appender, Level.WARN, null);
        try {
            PluginManager plugins = PluginManager.load("version", loader);
            assertTrue(plugins.gatherMethodPatches(null).contains(HealthyProvider.PATCH));
        } finally {
            configuration.removeAppender(appender.getName());
            appender.stop();
        }

        var error = assertInstanceOf(ServiceConfigurationError.class, loggedFailure.get());
        var cause = assertInstanceOf(IllegalStateException.class, error.getCause());
        assertEquals("fixture constructor failed", cause.getMessage());
    }

    @Test
    void rejectsMissingBuiltinEvenWithHealthyProvider(@TempDir Path directory) throws IOException {
        ClassLoader loader = serviceLoader(directory, HealthyProvider.class);
        var failure = assertThrows(IllegalStateException.class, () -> PluginManager.load("version", loader));
        assertTrue(failure.getMessage().contains("built-in transformer plugin is missing"));
        assertTrue(failure.getMessage().contains(BuiltinConnectorPlugin.class.getName()));
    }

    @Test
    void rejectsDuplicateIdsWithBothProviderNames(@TempDir Path directory) throws IOException {
        ClassLoader loader = serviceLoader(directory, BuiltinConnectorPlugin.class, HealthyProvider.class,
                DuplicateProvider.class);
        var failure = assertThrows(IllegalStateException.class, () -> PluginManager.load("version", loader));
        assertTrue(failure.getMessage().contains("Duplicate transformer plugin " + HEALTHY_ID));
        assertTrue(failure.getMessage().contains(HealthyProvider.class.getName()));
        assertTrue(failure.getMessage().contains(DuplicateProvider.class.getName()));
    }

    private static ClassLoader serviceLoader(Path directory, Class<?>... providers) throws IOException {
        String serviceName = "META-INF/services/" + TransformerPlugin.class.getName();
        Path configuration = directory.resolve(serviceName);
        Files.createDirectories(configuration.getParent());
        Files.write(configuration, Arrays.stream(providers).map(Class::getName).toList());
        URL descriptor = configuration.toUri().toURL();
        return new ClassLoader(PluginManagerServiceLoaderTest.class.getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                // Keep the production descriptor and test providers out of each other's discovery.
                if (name.equals(serviceName)) {
                    return Collections.enumeration(List.of(descriptor));
                }
                return super.getResources(name);
            }
        };
    }

    public static final class BrokenProvider implements TransformerPlugin {
        public BrokenProvider() {
            throw new IllegalStateException("fixture constructor failed");
        }

        @Override
        public String name() {
            return "test:broken";
        }
    }

    public static final class HealthyProvider implements TransformerPlugin {
        private static final MethodPatch PATCH = MethodPatch.builder().targetClass("test/HealthyTarget").build();

        @Override
        public String name() {
            return HEALTHY_ID;
        }

        @Override
        public void registerPatches(PatchRegistrar registrar, TransformerContext context) {
            registrar.add(PATCH);
        }
    }

    public static final class DuplicateProvider implements TransformerPlugin {
        @Override
        public String name() {
            return HEALTHY_ID;
        }
    }
}
