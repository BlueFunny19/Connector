# Sinytra Connector

English | [中文](README.zh.md)

> [!WARNING]
> OpenAI Codex wrote almost all code added or changed in this fork. The maintainer provides ideas, designs requirements and manages the AI-assisted engineering process, but cannot review all of the code. If you are uncomfortable with this, do not use this fork.

This unofficial maintenance branch runs compatible Fabric mods on **NeoForge for Minecraft 1.21.1 only**. Not every Fabric mod works on NeoForge. Back up your world before trying a new combination.

## Installation

1. Use Java 21 and [NeoForge](https://neoforged.net/) for Minecraft 1.21.1. The reference setup uses NeoForge 21.1.268.
2. Download the `connector-…+1.21.1-full.jar` from [Releases](https://github.com/BlueFunny19/Connector/releases) and put it in `mods`. For a [development build](https://github.com/BlueFunny19/Connector/actions/workflows/build.yml?query=branch%3Aneoforge%2F1.21.1), extract the `-full.jar` from **Nightly mod jar** instead. Install only one Connector jar.
3. Install **one** [Forgified Fabric API](https://github.com/BlueFunny19/ForgifiedFabricAPI/tree/neoforge/1.21.1) for 1.21.1. The [upstream build](https://modrinth.com/mod/forgified-fabric-api/versions?g=1.21.1) `0.116.15+2.3.6+1.21.1` also works. Do not add Fabric API or Fabric Loader.
4. Add the Fabric mods and their required dependencies to `mods` on the appropriate side. Prefer a native NeoForge version when available. Do not install both versions of the same mod.

## Troubleshooting

Start with only Connector, Forgified Fabric API and the affected mod with its dependencies. Check `logs/latest.log` and the [settings](docs/configuration.mdx) in `config/connector.json`. The default Mixin safeguard stops loading on unresolved injections, including on repeated starts. Disabling it can cause crashes.

This fork has no issue tracker. Keep the exact build, mod versions, reproduction steps and a redacted log. Reproduce on the relevant upstream build before contacting upstream or a mod author.

## Build from source

Use JDK 21 and full Git history. Check out these four repositories side by side. On Windows, replace `./gradlew` with `gradlew.bat`.

```sh
git clone -b neoforge/1.21.1 https://github.com/BlueFunny19/Adapter.git adapter
git clone -b neoforge/1.21.1 https://github.com/BlueFunny19/AutoRenamingTool.git auto-renaming-tool
git clone -b neoforge/1.21.1 https://github.com/BlueFunny19/ForgifiedFabricLoader.git forgified-fabric-loader
git clone -b neoforge/1.21.1 https://github.com/BlueFunny19/Connector.git connector
cd connector
./gradlew clean build runGameTestServer
```

The installable file is `build/libs/connector-*-full.jar`. To build a release, check out its tag in `connector` and add `-PconnectorRelease=true` to the Gradle command. Development builds include the Git revision by default.

Gradle resolves the upstream Forgified Fabric API separately. Use `runClient` or `runServer` for development; the build supplies the unpatched Minecraft jar. Use Fabric mods mapped to `intermediary`.

## Transformer plugins

Build against the **same revision** that runs the plugin. Extract the **Maven Local** artifact from the same CI run and point Gradle to its root using `-Dmaven.repo.local=...`, or run this in `connector`:

```sh
./gradlew publishToMavenLocal :adapter:core:publishToMavenLocal :auto-renaming-tool:publishToMavenLocal :forgified-fabric-loader:publishToMavenLocal
```

For a release, use the same tag and `-PconnectorRelease=true` when publishing locally. Set `connectorVersion` in the plugin project's `gradle.properties` to the exact version under `org/sinytra/connector/transformer/`, including the `+dev-g…` suffix for development builds. In a Java 21 project, add this to `build.gradle.kts`:

```kotlin
repositories {
    mavenLocal()
    mavenCentral()
    maven("https://libraries.minecraft.net") { content { includeGroup("com.mojang") } }
    maven("https://maven.sinytra.org")
    maven("https://maven.neoforged.net/releases")
    maven("https://maven.fabricmc.net")
}

dependencies {
    val connectorVersion: String by project
    compileOnly("org.sinytra.connector:transformer:$connectorVersion")
    compileOnly("net.neoforged.fancymodloader:loader:4.0.45") { isTransitive = false }
}
```

Implement [TransformerPlugin](transformer/src/main/java/org/sinytra/connector/transformer/api/TransformerPlugin.java) with a unique `name()`. Register per-jar transformations in `registerJarTransformers` or patches in `registerPatches`. A plugin instance can process multiple jars concurrently.

FML 4 must discover the plugin in the **early service layer**. Register both a transformer provider and an FML service such as `IModFileCandidateLocator` in the same jar. For each of these files under `src/main/resources`, put the fully qualified name of the corresponding public provider class on its own line:

```text
META-INF/services/org.sinytra.connector.transformer.api.TransformerPlugin
META-INF/services/net.neoforged.neoforgespi.locating.IModFileCandidateLocator
```

One class can implement both interfaces. A normal game mod or a transformer descriptor alone is not enough. Put the plugin jar in `mods` next to Connector; do not bundle Connector, Adapter, ART or FML. See the [developer guide](docs/developers.mdx) for ordering, cache behavior and the offline Probe tool.

## Credits and license

Based on [Sinytra/Connector](https://github.com/Sinytra/Connector) by Su5eD and contributors. Uses [Adapter](https://github.com/BlueFunny19/Adapter/tree/neoforge/1.21.1), [AutoRenamingTool](https://github.com/BlueFunny19/AutoRenamingTool/tree/neoforge/1.21.1) and [Forgified Fabric Loader](https://github.com/BlueFunny19/ForgifiedFabricLoader/tree/neoforge/1.21.1) under their respective licenses. Connector is [MIT licensed](LICENSE).
