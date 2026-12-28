package org.sinytra.connector.mod;

import java.util.List;
import java.util.Locale;

import org.apache.commons.lang3.StringUtils;

import net.neoforged.fml.CrashReportCallables;
import net.neoforged.neoforgespi.language.IModInfo;

import org.sinytra.connector.ConnectorEarlyLoader;

public final class CrashReportUpgrade {
    private static final String SUPPORT = "Unofficial 1.21.1 build. Troubleshooting: "
            + "https://github.com/BlueFunny19/Connector/tree/neoforge/1.21.1#troubleshooting";

    public static void registerCrashLogInfo() {
        CrashReportCallables.registerHeader(() -> {
            StringBuilder builder = new StringBuilder();
            builder.append("\n// Hi. I'm Connector, and I'm a crashaholic");
            builder.append("\n").append(StringUtils.repeat('=', 25));
            builder.append("\nSINYTRA CONNECTOR IS PRESENT!");
            builder.append("\nPlease verify issues are not caused by Connector before reporting them to mod authors.");
            builder.append('\n').append(SUPPORT);
            builder.append("\n").append(StringUtils.repeat('=', 25));
            builder.append("\n\n");
            return builder.toString();
        });
        CrashReportCallables.registerCrashCallable("Sinytra Connector", () -> {
            String format = "| %-50.50s | %-30.30s | %-30.30s | %-20.20s |";
            String version = ConnectorMod.getVersion();
            StringBuilder builder = new StringBuilder();
            builder.append(version);
            builder.append("\n\t\tSINYTRA CONNECTOR IS PRESENT!");
            builder.append("\n\t\t").append(SUPPORT);
            List<IModInfo> mods = ConnectorEarlyLoader.getConnectorMods();
            if (!mods.isEmpty()) {
                builder.append("\n\t\tInstalled Fabric mods:");
                builder.append("\n\t\t").append(String.format(Locale.ENGLISH, format,
                        StringUtils.repeat('=', 50),
                        StringUtils.repeat('=', 30),
                        StringUtils.repeat('=', 30),
                        StringUtils.repeat('=', 20)));
                mods.stream()
                        .map(m -> String.format(Locale.ENGLISH, format,
                                m.getOwningFile().getFile().getFileName(),
                                m.getDisplayName(),
                                m.getModId(),
                                m.getVersion().toString()))
                        .forEach(s -> builder.append("\n\t\t").append(s));
            }
            return builder.toString();
        });
    }
}
