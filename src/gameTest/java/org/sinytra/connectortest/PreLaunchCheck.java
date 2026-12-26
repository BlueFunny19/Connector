package org.sinytra.connectortest;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

public class PreLaunchCheck implements PreLaunchEntrypoint {
    @Override
    public void onPreLaunch() {
        var shared = FabricLoader.getInstance().getObjectShare();
        if (shared.putIfAbsent("connector_test:prelaunch", true) != null) {
            throw new IllegalStateException("Duplicate preLaunch call");
        }
    }
}
