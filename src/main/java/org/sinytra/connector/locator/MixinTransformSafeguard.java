package org.sinytra.connector.locator;

import java.util.List;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import net.neoforged.fml.ModLoadingException;
import net.neoforged.fml.ModLoadingIssue;

import org.sinytra.adapter.api.AuditTrail;
import org.sinytra.connector.transformer.jar.JarTransformer;
import org.sinytra.connector.util.ConnectorConfig;

public final class MixinTransformSafeguard {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static List<JarTransformer.TransformedFabricModPath> failing;

    public static boolean isEnabled() {
        return ConnectorConfig.INSTANCE.get().enableMixinSafeguard();
    }

    public static void prepare(List<JarTransformer.TransformedFabricModPath> mods) {
        failing = null;
        if (mods.isEmpty()) {
            return;
        }
        if (!isEnabled()) {
            LOGGER.warn("Ignoring {} found incompatibilities as mixin safeguard is disabled", mods.size());
            return;
        }
        failing = mods;
    }

    public static void trigger() {
        if (failing == null) {
            return;
        }

        StringBuilder builder = new StringBuilder();

        builder.append("Found §e").append(failing.size())
                .append(failing.size() == 1 ? " incompatible Fabric mod" : " incompatible Fabric mods")
                .append("§r. Update or remove the following mods before restarting.\n\n")
                .append("§7To proceed at the risk of a crash, set \"enableMixinSafeguard\" to false ")
                .append("in config/connector.json.§r\n\n");

        for (var mod : failing) {
            builder.append("Mod file §e").append(mod.input().getFileName()).append("§r has failing mixins:\n");
            for (AuditTrail.Candidate failed : mod.auditTrail().getFailingMixins()) {
                String className = failed.classNode().name;
                builder.append("- §c").append(className.substring(className.lastIndexOf('/') + 1))
                        .append("§7#§3").append(failed.methodNode().name)
                        .append("§r\n");
            }
            builder.append("\n");
        }

        // Don't parse file names or punctuation as part of FML's translation pattern.
        throw new ModLoadingException(ModLoadingIssue.error("{0}", builder.toString()));
    }
}
