# Sinytra Connector

[English](README.md) | 中文

> [!WARNING]
> 本 Fork 新增和修改的代码几乎全部由 OpenAI Codex 编写。维护者只提供思路、设计需求并以工程化方式使用 AI，无法完整审查所有代码。介意者请勿使用。

这是非官方维护分支，仅适用于 **Minecraft 1.21.1 的 NeoForge**，用于加载兼容的 Fabric 模组。部分 Fabric 模组无法在 NeoForge 上运行，尝试新组合前请先备份存档。

## 安装

1. 使用 Java 21 和 Minecraft 1.21.1 对应的 [NeoForge](https://neoforged.net/)。参考环境使用 NeoForge 21.1.268。
2. 从[发布页](https://github.com/BlueFunny19/Connector/releases)下载 `connector-…+1.21.1-full.jar` 放入 `mods`。若要试用[开发版](https://github.com/BlueFunny19/Connector/actions/workflows/build.yml?query=branch%3Aneoforge%2F1.21.1)，改用 **Nightly mod jar** 压缩包内的 `-full.jar`。只安装一份 Connector。
3. 只安装一份适用于 1.21.1 的 [Forgified Fabric API](https://github.com/BlueFunny19/ForgifiedFabricAPI/tree/neoforge/1.21.1)。也可以使用[上游版本](https://modrinth.com/mod/forgified-fabric-api/versions?g=1.21.1) `0.116.15+2.3.6+1.21.1`。不要另装 Fabric API 或 Fabric Loader。
4. 按客户端和服务端的实际需要，将 Fabric 模组及其依赖放入 `mods`。有原生 NeoForge 版本时优先使用，同一模组不要同时安装两个平台的版本。

## 排查问题

先只保留 Connector、Forgified Fabric API、出问题的模组及其依赖。查看 `logs/latest.log` 和 `config/connector.json` 中的[配置](docs/configuration.mdx)。默认开启的 Mixin 保护会在注入失败时中止加载，重复启动仍会拦截。关闭保护可能导致崩溃。

本 Fork 未开放 Issues。请保留构建版本、模组版本、复现步骤及脱敏日志。联系上游或模组作者前，请先在相应的上游版本上复现。

## 从源码构建

使用 JDK 21 和完整 Git 历史。将以下四个仓库检出到平级目录。Windows 下将 `./gradlew` 换成 `gradlew.bat`。

```sh
git clone -b neoforge/1.21.1 https://github.com/BlueFunny19/Adapter.git adapter
git clone -b neoforge/1.21.1 https://github.com/BlueFunny19/AutoRenamingTool.git auto-renaming-tool
git clone -b neoforge/1.21.1 https://github.com/BlueFunny19/ForgifiedFabricLoader.git forgified-fabric-loader
git clone -b neoforge/1.21.1 https://github.com/BlueFunny19/Connector.git connector
cd connector
./gradlew clean build runGameTestServer
```

可安装的文件为 `build/libs/connector-*-full.jar`。构建发布版时，在 `connector` 中检出对应标签，并在 Gradle 命令末尾加上 `-PconnectorRelease=true`。默认构建的开发版带有 Git 提交号。

Gradle 会单独解析上游 Forgified Fabric API。开发时可用 `runClient` 或 `runServer`，构建脚本已提供未打补丁的 Minecraft 包。Fabric 模组需使用 `intermediary` 映射。

## 转换器插件

编译插件时务必使用与实际运行的 Connector **同一次构建**。解压该次 CI 的 **Maven Local** 产物，用 `-Dmaven.repo.local=...` 指向仓库根目录，或在 `connector` 中执行：

```sh
./gradlew publishToMavenLocal :adapter:core:publishToMavenLocal :auto-renaming-tool:publishToMavenLocal :forgified-fabric-loader:publishToMavenLocal
```

针对发布版开发插件时，本地发布命令也要使用对应标签并加上 `-PconnectorRelease=true`。将 `org/sinytra/connector/transformer/` 下的完整版本号写入插件项目 `gradle.properties` 的 `connectorVersion`，开发版需保留 `+dev-g…` 后缀。在 Java 21 项目的 `build.gradle.kts` 中加入：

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

实现 [TransformerPlugin](transformer/src/main/java/org/sinytra/connector/transformer/api/TransformerPlugin.java)，让 `name()` 返回全局唯一的名称。用 `registerJarTransformers` 注册每个包的转换器，或用 `registerPatches` 注册补丁。同一插件实例可能并发处理多个包。

FML 4 必须在**早期服务层**发现插件。请在同一个包中注册转换器和一种 FML 服务，例如 `IModFileCandidateLocator`。在 `src/main/resources` 下创建以下两个文件，分别填入对应公开实现类的完整类名，每行一个：

```text
META-INF/services/org.sinytra.connector.transformer.api.TransformerPlugin
META-INF/services/net.neoforged.neoforgespi.locating.IModFileCandidateLocator
```

两个接口可以由同一个类实现。普通游戏模组或单独的转换器服务声明不足以进入早期服务层。将插件包和 Connector 一起放进 `mods`，不要重复打包 Connector、Adapter、ART 或 FML。转换顺序、缓存行为和离线分析工具 Probe 见[开发说明](docs/developers.mdx)。

## 归属与许可

基于 Su5eD 及贡献者的 [Sinytra/Connector](https://github.com/Sinytra/Connector)。使用的 [Adapter](https://github.com/BlueFunny19/Adapter/tree/neoforge/1.21.1)、[AutoRenamingTool](https://github.com/BlueFunny19/AutoRenamingTool/tree/neoforge/1.21.1) 和 [Forgified Fabric Loader](https://github.com/BlueFunny19/ForgifiedFabricLoader/tree/neoforge/1.21.1) 遵循各自许可。Connector 采用 [MIT 许可](LICENSE)。
