# Sinytra Connector

English | [中文](README.zh.md)

> [!WARNING]
> OpenAI Codex wrote almost all code added or changed in this fork. The maintainer provides ideas, designs requirements and manages the AI-assisted engineering process, but cannot review all of the code. If you are uncomfortable with this, do not use this fork.

This unofficial branch runs compatible Fabric mods on **NeoForge for Minecraft 26.3 only**. Back up your world before trying a new mod combination.

## Installation

1. Use Java 25 and [NeoForge](https://neoforged.net/) **26.3.0.119 or later in the 26.3 series** for Minecraft 26.3.
2. From one successful [26.3 build](https://github.com/BlueFunny19/Connector/actions/workflows/build.yml?query=branch%3Aneoforge%2F26.3), download **Nightly mod jar**, **Launchpad** and **Forgified Fabric API**. Extract these three files into `mods`:
   - `connector-3.2.0-beta.1+26.3…-full.jar`
   - `launchpad-1.11.0+26.3-full.jar`
   - `forgified-fabric-api-0.163.0+26.3+5.0.0-bf.1.jar`
3. Add your Fabric mods for 26.3 and their dependencies. Keep client-only mods off dedicated servers. If a mod has a native NeoForge build, prefer it and remove its Fabric counterpart.

These builds already supply the loader and API. Do not add Fabric Loader, Fabric API or individual FFAPI modules. **Probe** and **Maven Local** are developer tools, not mods. Allow network access on the first launch so Connector can obtain the matching vanilla game code.

If the compatibility check stops startup, update or remove the named mods. To report a problem with this fork, include the exact builds, the smallest reproducing mod set and a redacted `logs/latest.log`. For failed transformations, also include `.cache/connector/patch_audit.txt` if present.

## Building from source

Use full Git clones, Bash, JDK 25 and the Gradle wrappers. On Windows, run the shell examples in Git Bash, not PowerShell or Command Prompt. ART runs Gradle on JDK 21 and also needs a JDK 8 compiler. Set `JDK21` and `JDK8` to those JDK homes and `JAVA_HOME` to JDK 25. Start in an empty directory so the Maven staging repository is isolated from other builds:

```bash
for project in Adapter:adapter AutoRenamingTool:auto-renaming-tool ForgifiedFabricAPI:forgified-fabric-api Launchpad:launchpad Connector:connector; do
  git clone -b neoforge/26.3 "https://github.com/BlueFunny19/${project%:*}.git" "${project#*:}"
done
repo="$PWD/staging"
if [[ $OSTYPE == msys* ]]; then repo="$(pwd -W)/staging"; fi
(cd auto-renaming-tool && JAVA_HOME="$JDK21" JDK8="$JDK8" ./gradlew build publishToMavenLocal -Porg.gradle.java.installations.fromEnv=JDK8 -Dmaven.repo.local="$repo")
(cd adapter && ./gradlew build :core:publishToMavenLocal -Dmaven.repo.local="$repo")
(cd forgified-fabric-api && ./gradlew build publishToMavenLocal :runGametestServer -Dmaven.repo.local="$repo" && ./gradlew -p src/test/consumer check -Dmaven.repo.local="$repo")
(cd launchpad && ./gradlew build publishToMavenLocal -Dmaven.repo.local="$repo")
cd connector
./gradlew build runGameTestServer publishToMavenLocal :transformer:shadowJar -Dmaven.repo.local="$repo"
```

Use the `-full.jar` files from `connector/build/libs` and `launchpad/build/libs`, plus the non-sources FFAPI jar from `forgified-fabric-api/build/libs`. Launchpad keeps the `1.11.0+26.3` base version; this fork is not published to a public Maven repository. Use the matching local build from the staging repository above, not same-version artifacts from another build. Development builds include `+dev-g<revision>` in Connector's version. Add `-PconnectorRelease=true` to the last command to omit that suffix.

## Transformer plugins

Implement [TransformerPlugin](transformer/src/main/java/org/sinytra/connector/transformer/api/TransformerPlugin.java) with a unique `name()`. Register its class in `META-INF/services/org.sinytra.connector.transformer.api.TransformerPlugin`. FML must discover the jar as an early service. The [example plugin](src/test/plugin) also implements and registers `net.neoforged.neoforgespi.locating.IModFileCandidateLocator`. Keep the game mod separate and do not bundle Connector or its dependencies.

Compile the example from `connector` against the exact version just staged:

```bash
versions=("$repo"/org/sinytra/connector/transformer/*/)
./gradlew -p src/test/plugin build -PconnectorVersion="$(basename "${versions[0]}")" -Dmaven.repo.local="$repo"
```

## Offline Probe

Build Probe locally with `./gradlew :transformer:shadowJar -Dmaven.repo.local="$repo"` using the staging repository above. The standalone JAR stays in `transformer/build/libs`; it is not distributed in the CI downloads or Maven Local.

Probe analyzes client-side bytecode, with the first `--source` JAR as the primary Fabric mod. The analysis can use conventional nested archives (`META-INF/jars` and `META-INF/jarjar`). If a native mod ID or `fabric:provides` alias matches the primary, Probe reports an unsuccessful result rather than transforming it. Probe does not run full FML mod resolution, install mods, or guarantee that dependencies are satisfied.

From `connector`, set `PROBE_JAR` to the exact path of the standalone `-all.jar`, `FABRIC_MOD` to the primary mod JAR, and `NEOFORGE_UNIVERSAL` to the matching NeoForge universal JAR. Use an unpatched vanilla JAR for `--clean` and a fresh, empty work directory separate from the inputs.

```bash
java -jar "$PROBE_JAR" --game-version 26.3 \
  --work-dir build/probe --source "$FABRIC_MOD" --clean build/connector/minecraft-clean.jar \
  --classpath build/moddev/artifacts/minecraft-patched-26.3.0.119.jar "$NEOFORGE_UNIVERSAL"
```

A corrupt `--clean` JAR is a setup error: Probe exits nonzero and writes `"success": false` to `build/probe/output.json` if the work directory is writable. Exit code `0` means analysis completed; `"success": false` then means it did not pass. Even `"success": true` still needs an in-game test.

## Credits and license

Based on [Sinytra/Connector](https://github.com/Sinytra/Connector) by Su5eD and contributors. This branch uses the [26.3 community work by Pandaismyname1 and zoom-packers](https://github.com/Sinytra/Connector/discussions/2329), including the ports of [Launchpad](https://github.com/BlueFunny19/Launchpad/tree/neoforge/26.3) and [Forgified Fabric API](https://github.com/BlueFunny19/ForgifiedFabricAPI/tree/neoforge/26.3). Maintained by [BlueFunny](https://github.com/BlueFunny19) and [OpenAI Codex](https://openai.com/codex/).

Connector is [MIT licensed](LICENSE). See `META-INF/licenses` in the JAR for bundled licenses, including AutoRenamingTool (LGPL-2.1-only) and Adapter (MIT).
