/*
 * Copyright 2016 FabricMC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.sinytra.connector.service;

import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.mojang.logging.LogUtils;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.FabricUtil;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.transformer.Config;

import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import net.neoforged.fml.loading.moddiscovery.ModFileParser;

import org.sinytra.connector.ConnectorEarlyLoader;

// Source: https://github.com/FabricMC/fabric-loader/blob/cfb300f6c7271ff161b7a4de321b5de6d9f1d328/src/main/java/net/fabricmc/loader/impl/launch/FabricMixinBootstrap.java
public final class FabricMixinBootstrap {
    private static final Logger LOGGER = LogUtils.getLogger();

    private FabricMixinBootstrap() {
    }

    public static void init() {
        Map<String, ModFileInfo> configToModMap = new HashMap<>();

        for (ModFileInfo modFile : LoadingModList.get().getModFiles()) {
            List<ModFileParser.MixinConfig> mixinConfigs = modFile.getFile().getMixinConfigs();
            if (mixinConfigs != null) {
                for (ModFileParser.MixinConfig config : mixinConfigs) {
                    if (Files.exists(modFile.getFile().findResource(config.config()))) {
                        ModFileInfo prev = configToModMap.putIfAbsent(config.config(), modFile);
                        if (prev != null) {
                            LOGGER.debug("Non-unique Mixin config name {} used by the mods {} and {}", config.config(),
                                    prev.moduleName(), modFile.moduleName());
                        }
                    }
                }
            }
        }

        for (Config rawConfig : Mixins.getConfigs()) {
            ModFileInfo mod = configToModMap.get(rawConfig.getName());
            if (mod == null || mod.getMods().isEmpty()) {
                continue;
            }

            String modId = mod.getMods().getFirst().getModId();
            if (ConnectorEarlyLoader.isConnectorMod(modId)) {
                FabricLoaderImpl.INSTANCE.getModContainer(modId).ifPresent(container -> {
                    int compatibility = net.fabricmc.loader.impl.launch.FabricMixinBootstrap
                            .getMixinCompat(container.getMetadata());
                    rawConfig.getConfig().decorate(FabricUtil.KEY_COMPATIBILITY, compatibility);
                });
            }
        }
    }
}
