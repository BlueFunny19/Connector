package org.sinytra.connector.locator;

import java.lang.module.ModuleDescriptor;
import java.nio.charset.StandardCharsets;
import java.util.*;

import com.mojang.logging.LogUtils;
import net.fabricmc.loader.api.metadata.CustomValue;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.filter.MarkerFilter;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.fml.ModLoadingException;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.jarmoduleinfo.JarModuleInfo;
import net.neoforged.fml.loading.progress.StartupNotificationManager;
import net.neoforged.neoforgespi.language.IConfigurable;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFileReader;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

import org.sinytra.connector.ConnectorEarlyLoader;
import org.sinytra.connector.service.ConnectorForkJoinThreadFactory;
import org.sinytra.connector.transformer.jar.MetadataReader;
import org.sinytra.connector.util.ConnectorConfig;
import org.sinytra.connector.util.ConnectorUtil;
import org.sinytra.connector.util.CrashReportHeader;
import org.sinytra.launchpad.api.Constants;

public class ConnectorModFileReader implements IModFileReader {
    private static final Logger LOGGER = LogUtils.getLogger();

    public ConnectorModFileReader() {
        if (!ConnectorUtil.SHOULD_ENABLE.get()) {
            return;
        }

        injectLogMarkers();
        CrashReportHeader.registerCrashLogInfo();
        ConnectorForkJoinThreadFactory.install();

        FabricLoaderImpl.INSTANCE.ignoreMods(ConnectorConfig.INSTANCE.get().hiddenMods());
        FabricLoaderImpl.INSTANCE.aliasMods(ConnectorConfig.INSTANCE.get().globalModAliases());
    }

    @Override
    public int getPriority() {
        // Run before both Launchpad and builtin readers
        return 500;
    }

    @Override
    @Nullable
    public IModFile read(JarContents jar, ModFileDiscoveryAttributes attributes) {
        if (!ConnectorUtil.SHOULD_ENABLE.get()) {
            return null;
        }

        try {
            return readModFile(jar, attributes.withReader(this));
        } catch (ModLoadingException e) {
            throw e;
        } catch (Exception e) {
            StartupNotificationManager.addModMessage("CONNECTOR LOCATOR ERROR");
            throw new ModLoadingException(ConnectorEarlyLoader.createGenericLoadingIssue(e, "Failed to read mod"));
        }
    }

    @Nullable
    static IModFile readModFile(JarContents jar, ModFileDiscoveryAttributes attributes) {
        if (!jar.containsFile(MetadataReader.FMJ)) {
            return null;
        }

        if (MetadataReader.isNeoForgeMod(jar)) {
            return null;
        }

        LoaderModMetadata metadata = MetadataReader.readModMetadata(jar);
        if (metadata == null) {
            return null;
        }

        // Defer native JarJar's generated libraries as well so they compete with Fabric's copies.
        // The selected library still belongs on FML's plugin classpath.
        IModFile parent = attributes.parent();
        boolean generated = MetadataReader.isGeneratedLibraryJarMetadata(jar.getManifest(), metadata);
        boolean nativeLibrary = generated && parent != null
                && (!(parent.getModFileInfo() instanceof StubModFileInfo stub) || stub.nativeLibrary());
        if (!nativeLibrary && shouldIgnoreMod(metadata)) {
            LOGGER.debug("Skipping loading mod {}", metadata.getId());
            return null;
        }

        JarModuleInfo module = JarModuleInfo.from(jar);
        String discoveryName = module.name();
        if (parent == null && !generated && !jar.containsFile("module-info.class")
                && jar.getManifest().getMainAttributes().getValue("Automatic-Module-Name") == null) {
            // FML deduplicates roots before dependency discovery. Disambiguate different Fabric IDs that
            // happen to have the same filename-derived name without splitting duplicate roots of one ID.
            String id = HexFormat.of().formatHex(metadata.getId().getBytes(StandardCharsets.UTF_8));
            discoveryName = "connector.discovery." + discoveryName + ".id" + id;
        }
        var discoveryModule = new DiscoveryModuleInfo(discoveryName, module.version());
        return IModFile.create(jar, discoveryModule, m -> new StubModFileInfo(m, metadata, nativeLibrary),
                IModFile.Type.MOD, attributes);
    }

    private static boolean shouldIgnoreMod(LoaderModMetadata metadata) {
        if (ConnectorUtil.DISABLED_MODS.contains(metadata.getId())) {
            return true;
        }

        CustomValue launchpad = metadata.getCustomValue(Constants.ENABLE_LAUNCHPAD);
        return launchpad != null && launchpad.getType() == CustomValue.CvType.BOOLEAN && launchpad.getAsBoolean();
    }

    private static void injectLogMarkers() {
        // Deconstruct grouped log markers system property
        String markerselection = System.getProperty("connector.logging.markers", "");
        Arrays.stream(markerselection.split(",")).forEach(
                marker -> System.setProperty("connector.logging.marker." + marker.toLowerCase(Locale.ROOT), "ACCEPT"));

        // Obtain a reference to the logger's Configuration object
        org.apache.logging.log4j.core.Logger logger = (org.apache.logging.log4j.core.Logger) LogManager
                .getLogger(ConnectorModFileReader.class);
        Configuration config = logger.getContext().getConfiguration();

        // Add a marker filter to the logger's configuration
        config.addFilter(MarkerFilter.createFilter("MIXINPATCH", parseLogMarker("connector.logging.marker.mixinpatch"),
                Filter.Result.NEUTRAL));

        // Reconfigure the logger with the updated configuration
        logger.getContext().updateLoggers();
    }

    private static Filter.Result parseLogMarker(String propertyName) {
        String value = System.getProperty(propertyName, "DENY");
        return Filter.Result.valueOf(value);
    }

    private record DiscoveryModuleInfo(String name, @Nullable String version) implements JarModuleInfo {
        @Override
        public ModuleDescriptor createDescriptor(JarContents contents) {
            throw new IllegalStateException("Discovery stub was not replaced: " + contents.getPrimaryPath());
        }
    }

    public record StubModFileInfo(IModFile mod, LoaderModMetadata metadata, boolean nativeLibrary)
            implements
                IModFileInfo,
                IConfigurable {
        @Override
        public <T> Optional<T> getConfigElement(String... strings) {
            return Optional.empty();
        }

        @Override
        public List<? extends IConfigurable> getConfigList(String... strings) {
            return List.of();
        }

        @Override
        public List<IModInfo> getMods() {
            return Collections.emptyList();
        }

        @Override
        public List<LanguageSpec> requiredLanguageLoaders() {
            return Collections.emptyList();
        }

        @Override
        public boolean showAsResourcePack() {
            return false;
        }

        @Override
        public boolean showAsDataPack() {
            return false;
        }

        @Override
        public Map<String, Object> getFileProperties() {
            return Map.of(ConnectorUtil.FABRIC_METADATA, metadata);
        }

        @Override
        public String getLicense() {
            return "unknown";
        }

        @Override
        public IModFile getFile() {
            return mod;
        }

        @Override
        public IConfigurable getConfig() {
            return this;
        }

        @Override
        public String versionString() {
            return metadata.getVersion().getFriendlyString();
        }

        @Override
        public List<String> usesServices() {
            return List.of();
        }

        @Override
        public String toString() {
            return "IModFileInfo(" + mod.getFilePath() + ")";
        }
    }
}
