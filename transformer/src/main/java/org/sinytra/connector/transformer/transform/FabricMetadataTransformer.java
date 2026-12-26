package org.sinytra.connector.transformer.transform;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.jetbrains.annotations.Nullable;

import net.neoforged.art.api.Transformer;

import org.sinytra.connector.transformer.DependencyConfiguration;

public final class FabricMetadataTransformer implements Transformer {
    private static final String NORMALIZER_SUFFIX = "_nojpms";
    public static final String OVERRIDES_PROPERTY = "connector:overrides";
    private static final String FAPI_MODID = "fabric-api";
    private static final Pattern PATCH_VERSION = Pattern.compile(
            "(?<![\\w.+-])(\\d+\\.\\d+)\\.\\d+(?:\\.\\d+)*");

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();
    // Never run entrypoints matching these values
    private static final Collection<String> DISABLED_MIXINEXTRAS_ENTRYPOINTS = Set.of(
            // Mixinextras initializes itself from within its own mixin config plugin.
            // Attempting to initialize it from an entrypoint at the GAME layer will result in an "attempted duplicate
            // class definition" error
            // It is redundant and no longer required, as mentioned in
            // https://gist.github.com/LlamaLad7/ec597b6d02d39b8a2e35559f9fcce42f#initialization
            "com.llamalad7.mixinextras.MixinExtrasBootstrap",
            "com.llamalad7.mixinextras.MixinExtrasBootstrap::init");
    // keywords, boolean and null literals, not allowed in identifiers
    // See jdk.internal.module.Checks#RESERVED
    private static final Set<String> RESERVED = Set.of(
            "abstract",
            "assert",
            "boolean",
            "break",
            "byte",
            "case",
            "catch",
            "char",
            "class",
            "const",
            "continue",
            "default",
            "do",
            "double",
            "else",
            "enum",
            "extends",
            "final",
            "finally",
            "float",
            "for",
            "goto",
            "if",
            "implements",
            "import",
            "instanceof",
            "int",
            "interface",
            "long",
            "native",
            "new",
            "package",
            "private",
            "protected",
            "public",
            "return",
            "short",
            "static",
            "strictfp",
            "super",
            "switch",
            "synchronized",
            "this",
            "throw",
            "throws",
            "transient",
            "try",
            "void",
            "volatile",
            "while",
            "true",
            "false",
            "null",
            "_");

    @Nullable
    private final DependencyConfiguration dependencies;

    public FabricMetadataTransformer(@Nullable DependencyConfiguration dependencies) {
        this.dependencies = dependencies;
    }

    @Override
    public ResourceEntry process(ResourceEntry entry) {
        if (entry.getName().equals(TransformerUtil.MODS_TOML)) {
            // A placeholder reserves the original jar during discovery only.
            return null;
        }
        if (!entry.getName().equals(TransformerUtil.FABRIC_MOD_JSON)) {
            return entry;
        }

        String source = new String(entry.getData(), StandardCharsets.UTF_8);
        JsonObject metadata = JsonParser.parseString(source).getAsJsonObject();
        prepareForDiscovery(metadata);
        normalizeId(metadata);

        byte[] data = GSON.toJson(metadata).getBytes(StandardCharsets.UTF_8);
        return ResourceEntry.create(entry.getName(), entry.getTime(), data);
    }

    public static String normalizeModId(String modId) {
        // NeoForge uses mod IDs as module names. Keep the original as a Fabric alias.
        String name = modId.replace('-', '_');
        return RESERVED.contains(name) ? name + NORMALIZER_SUFFIX : name;
    }

    private static void normalizeId(JsonObject json) {
        String modId = json.get("id").getAsString();
        String normalized = normalizeModId(modId);
        if (!normalized.equals(modId)) {
            json.addProperty("id", normalized);
            JsonArray provides = Objects.requireNonNullElseGet(json.getAsJsonArray("provides"), JsonArray::new);
            provides.remove(new JsonPrimitive(normalized));
            if (!provides.contains(new JsonPrimitive(modId))) {
                provides.add(modId);
            }
            json.add("provides", provides);
        }
    }

    /**
     * Apply the same changes before dependency resolution and when writing the transformed jar.
     * Keep the original ID during discovery so Fabric version and dependency overrides still match.
     */
    public void prepareForDiscovery(JsonObject json) {
        JsonObject custom = json.getAsJsonObject("custom");
        if (custom != null && custom.get(OVERRIDES_PROPERTY) instanceof JsonObject overrides) {
            for (var entry : overrides.entrySet()) {
                json.add(entry.getKey(), entry.getValue().deepCopy());
            }
        }

        JsonObject entrypoints = json.getAsJsonObject("entrypoints");
        if (entrypoints != null) {
            for (JsonElement group : entrypoints.asMap().values()) {
                group.getAsJsonArray().asList().removeIf(FabricMetadataTransformer::isMixinExtrasEntrypoint);
            }
        }

        JsonObject depends = json.getAsJsonObject("depends");
        if (depends != null) {
            applyGlobalModAliases(depends);
            JsonElement version = depends.get(FAPI_MODID);
            if (version != null) {
                // Forgified Fabric API may supply the same API line at a different patch level.
                if (version.isJsonArray()) {
                    version.getAsJsonArray().asList()
                            .replaceAll(v -> new JsonPrimitive(stripPatchVersion(v.getAsString())));
                } else {
                    depends.addProperty(FAPI_MODID, stripPatchVersion(version.getAsString()));
                }
            }
        }

        if (json.get("custom") == null) {
            json.add("custom", new JsonObject());
        }
        json.getAsJsonObject("custom").addProperty(TransformerUtil.METADATA_MARKER, true);
    }

    private static boolean isMixinExtrasEntrypoint(JsonElement entry) {
        JsonElement value = entry.isJsonObject() ? entry.getAsJsonObject().get("value") : entry;
        return value != null && DISABLED_MIXINEXTRAS_ENTRYPOINTS.contains(value.getAsString());
    }

    private void applyGlobalModAliases(JsonObject depends) {
        DependencyConfiguration config = this.dependencies;
        if (config == null) {
            return;
        }

        for (String modId : Set.copyOf(depends.keySet())) {
            if (!config.knownMods().contains(modId)) {
                String alternative = config.findAlternative(modId);
                if (alternative != null) {
                    depends.remove(modId);
                    if (!depends.has(alternative)) {
                        depends.addProperty(alternative, "*");
                    }
                }
            }
        }
    }

    private static String stripPatchVersion(String predicate) {
        // Keep build metadata (e.g. +1.21.1) intact in each term of a version range.
        return PATCH_VERSION.matcher(predicate).replaceAll("$1");
    }
}
