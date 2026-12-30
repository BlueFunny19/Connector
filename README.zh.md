# Sinytra Connector

[English](README.md) | 中文

> [!WARNING]
> 本 Fork 新增和修改的代码几乎全部由 OpenAI Codex 编写。维护者只提供思路、设计需求并以工程化方式使用 AI，无法完整审查所有代码。介意者请勿使用。

这是非官方维护分支，仅用于在 **Minecraft 26.3 的 NeoForge** 上运行兼容的 Fabric 模组。尝试新的模组组合前，请先备份存档。

## 安装

1. 安装 Java 25 和 Minecraft 26.3 对应的 [NeoForge](https://neoforged.net/)，**最低为 26.3.0.119，仅限 26.3 系列**。
2. 从同一次成功的 [26.3 构建](https://github.com/XiaoNetwork-Astral/Connector/actions/workflows/build.yml?query=branch%3Aneoforge%2F26.3)下载 **Nightly mod jar**、**Launchpad** 和 **Forgified Fabric API**，解压后将以下三个文件放进 `mods`：
   - `connector-3.2.0-beta.2+26.3…-full.jar`
   - `launchpad-1.11.1+26.3-full.jar`
   - `forgified-fabric-api-0.163.0+26.3+5.0.0-bf.2.jar`
3. 加入适用于 26.3 的 Fabric 模组和它们的依赖。客户端专用模组不要放进独服。同一模组有 NeoForge 原生版时，优先用原生版，移除对应的 Fabric 版。

升级时请同时替换这三个文件。这套构建已提供 Fabric Loader 0.20.1 支持与 API，无需另装 Fabric Loader、Fabric API 或单独的 FFAPI 模块。**Probe** 和 **Maven Local** 是开发工具，不放进 `mods`。首次启动时请允许联网，以便 Connector 获取对应的原版游戏代码。

如果兼容性检查阻止启动，先更新或移除提示中列出的模组。反馈本分支的问题时，请附上各组件的确切版本、能复现问题的最小模组组合和脱敏后的 `logs/latest.log`。转换失败时，如有 `.cache/connector/patch_audit.txt`，请一并附上。

## 从源码构建

使用完整的 Git 克隆、Bash、JDK 25 和各仓自带的 Gradle Wrapper。在 Windows 上，请用 Git Bash 运行本文命令，不要用 PowerShell 或命令提示符。ART 还需要 JDK 21 运行 Gradle、JDK 8 编译。把 `JDK21` 和 `JDK8` 分别设为对应的 JDK 目录，`JAVA_HOME` 指向 JDK 25。请在空目录中执行，让 Maven 暂存仓库与其他构建隔离：

```bash
for project in Adapter:adapter AutoRenamingTool:auto-renaming-tool ForgifiedFabricLoader:forgified-fabric-loader ForgifiedFabricAPI:forgified-fabric-api Launchpad:launchpad Connector:connector; do
  git clone -b neoforge/26.3 "https://github.com/XiaoNetwork-Astral/${project%:*}.git" "${project#*:}"
done
repo="$PWD/staging"
if [[ $OSTYPE == msys* ]]; then repo="$(pwd -W)/staging"; fi
(cd auto-renaming-tool && JAVA_HOME="$JDK21" JDK8="$JDK8" ./gradlew build publishToMavenLocal -Porg.gradle.java.installations.fromEnv=JDK8 -Dmaven.repo.local="$repo")
(cd adapter && ./gradlew build :core:publishToMavenLocal -Dmaven.repo.local="$repo")
(cd forgified-fabric-loader && ./gradlew build publishToMavenLocal -Dmaven.repo.local="$repo")
(cd forgified-fabric-api && ./gradlew build publishToMavenLocal :runGametestServer -Dmaven.repo.local="$repo" && ./gradlew -p src/test/consumer check -Dmaven.repo.local="$repo")
(cd launchpad && ./gradlew build publishToMavenLocal -Dmaven.repo.local="$repo")
cd connector
./gradlew build runGameTestServer publishToMavenLocal :transformer:shadowJar -Dmaven.repo.local="$repo"
```

安装时取 `connector/build/libs` 和 `launchpad/build/libs` 下的 `-full.jar`，再加上 `forgified-fabric-api/build/libs` 中不带 `-sources` 的 FFAPI 包。Connector 开发构建的版本号带 `+dev-g<提交号>`。在最后一条命令中加 `-PconnectorRelease=true` 可去掉这个后缀。

## 转换器插件

实现 [TransformerPlugin](transformer/src/main/java/org/sinytra/connector/transformer/api/TransformerPlugin.java)，提供唯一的 `name()`，并把实现类的全名写入 `META-INF/services/org.sinytra.connector.transformer.api.TransformerPlugin`。FML 必须能将该 JAR 识别为早期服务。[示例插件](src/test/plugin)同时实现并注册了 `net.neoforged.neoforgespi.locating.IModFileCandidateLocator`。游戏模组另行打包，插件内不要捆绑 Connector 或它的依赖。

在 `connector` 目录，使用刚才存入临时 Maven 仓库的确切版本编译示例：

```bash
versions=("$repo"/org/sinytra/connector/transformer/*/)
./gradlew -p src/test/plugin build -PconnectorVersion="$(basename "${versions[0]}")" -Dmaven.repo.local="$repo"
```

## 离线检查工具 Probe

使用上面的暂存仓库，在本地运行 `./gradlew :transformer:shadowJar -Dmaven.repo.local="$repo"` 构建 Probe。独立 JAR 保存在 `transformer/build/libs`，不随 CI 下载包或 Maven Local 分发。

Probe 分析客户端字节码，将 `--source` 中的第一个 JAR 作为主 Fabric 模组。分析可使用常见位置（`META-INF/jars` 和 `META-INF/jarjar`）中的内嵌 JAR。若原生模组 ID 或 `fabric:provides` 别名与主模组匹配，Probe 会报告未通过，而不是转换主模组。Probe 不执行 FML 的完整模组解析，不安装模组，也不保证依赖已满足。

在 `connector` 目录中，将 `PROBE_JAR` 设为独立 `-all.jar` 的确切路径，`FABRIC_MOD` 设为主模组 JAR 的路径，`NEOFORGE_UNIVERSAL` 设为配套的 NeoForge universal JAR 路径。`--clean` 应指向未修改的原版游戏 JAR；每次运行请使用与输入文件分开的空工作目录。

```bash
java -jar "$PROBE_JAR" --game-version 26.3 \
  --work-dir build/probe --source "$FABRIC_MOD" --clean build/connector/minecraft-clean.jar \
  --classpath build/moddev/artifacts/minecraft-patched-26.3.0.119.jar "$NEOFORGE_UNIVERSAL"
```

`--clean` JAR 损坏属于输入错误：Probe 以非零退出码结束，若工作目录可写，则在 `build/probe/output.json` 中记录 `"success": false`。退出码 `0` 表示分析已完成，此时 `"success": false` 表示未通过。即使 `"success": true`，仍需进入游戏验证。

## 归属与许可

基于 Su5eD 和贡献者开发的 [Sinytra/Connector](https://github.com/Sinytra/Connector)。本分支沿用了 [Pandaismyname1 和 zoom-packers 的 26.3 社区移植成果](https://github.com/Sinytra/Connector/discussions/2329)，包括 [Launchpad](https://github.com/XiaoNetwork-Astral/Launchpad/tree/neoforge/26.3) 与 [Forgified Fabric API](https://github.com/XiaoNetwork-Astral/ForgifiedFabricAPI/tree/neoforge/26.3)。由 [BlueFunny](https://github.com/BlueFunny19) 和 [OpenAI Codex](https://openai.com/codex/) 维护。

Connector 使用 [MIT 许可](LICENSE)。随附组件的许可证见 JAR 内的 `META-INF/licenses`，包括 AutoRenamingTool（LGPL-2.1-only）和 Adapter（MIT）。
