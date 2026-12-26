import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import me.modmuss50.mpp.ReleaseType
import net.neoforged.moddevgradle.dsl.RunModel
import net.neoforged.moddevgradle.internal.RunGameTask

plugins {
    java
    `maven-publish`
    alias(libs.plugins.moddev)
    alias(libs.plugins.shadow) apply false
    alias(libs.plugins.mod.publish)
    alias(libs.plugins.gradleutils)
    alias(libs.plugins.wiki.toolkit)
    alias(libs.plugins.spotless)
}

val versionConnector: String by project
val versionMc = libs.versions.minecraft.get()
val curseForgeId: String by project
val modrinthId: String by project
val githubRepository: String by project
val publishBranch: String by project
val forgifiedFabricApiCurseForge: String by project
val forgifiedFabricApiModrinth: String by project
val connectorExtrasCurseForge: String by project
val connectorExtrasModrinth: String by project

val PUBLISH_RELEASE_TYPE: Provider<String> = providers.environmentVariable("PUBLISH_RELEASE_TYPE")

group = "org.sinytra"
version = "$versionConnector+$versionMc"
// Append git commit hash for dev versions
if (!PUBLISH_RELEASE_TYPE.isPresent) {
    version = "$version+dev-${gradleutils.gitInfo["hash"]}"
}
logger.lifecycle("Project version: $version")

val mod: SourceSet by sourceSets.creating
val gameTest: SourceSet by sourceSets.creating
val shade: Configuration by configurations.creating

fun testFixture(name: String, directory: String = name, vararg children: TaskProvider<Jar>) =
    tasks.register<Jar>(name + "Fixture") {
        from("src/gameTest/fixtures/$directory")
        if (children.isNotEmpty()) {
            into("META-INF/jars") {
                from(*children)
            }
        }
        archiveFileName.set("$name.jar")
        destinationDirectory.set(layout.buildDirectory.dir("test-mods"))
    }

val fabricTestChild = testFixture("fabric-child", "fabric").apply {
    configure {
        from(gameTest.output.classesDirs) {
            include("org/sinytra/connectortest/NestedMarker.class")
        }
    }
}
val nativeTestChild = testFixture("native-child", "neoforge")

// The upgraded Fabric child drops its copy of the bundle. The previous bundle and its
// children must become available again without overriding the newer native provider.
val newerBundle = testFixture("new-bundle")
val testLeaf = testFixture("leaf")
val olderTestChild = testFixture("older-child", "older", nativeTestChild, newerBundle)
val replacedParent = testFixture("replaced", "replaced", newerBundle, testLeaf)
val testBundle = testFixture("bundle", "bundle", testLeaf, testFixture("client"), testFixture("native-older"))

val gameTestJar by tasks.registering(Jar::class) {
    from(gameTest.output) {
        exclude("org/sinytra/connectortest/NestedMarker.class")
    }
    into("META-INF/jars") {
        from(fabricTestChild, nativeTestChild)
    }
    archiveClassifier.set("gametest")
    destinationDirectory.set(layout.buildDirectory.dir("test-mods"))
}
val gameTestDirectory = layout.buildDirectory.dir("gametest")

allprojects {
    apply(plugin = "com.diffplug.spotless")

    spotless {
        java {
            target("src/**/*.java")
            eclipse("4.35").configFile(rootProject.file("codeformat/eclipse.xml"))
            importOrderFile(rootProject.file("codeformat/connector.importorder"))
            removeUnusedImports()
            trimTrailingWhitespace()
            endWithNewline()
        }
    }

    plugins.withType<JavaPlugin> {
        java {
            toolchain.languageVersion.set(JavaLanguageVersion.of(21))
            withSourcesJar()
        }

        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
        }

        tasks.withType<AbstractArchiveTask>().configureEach {
            isPreserveFileTimestamps = false
            isReproducibleFileOrder = true
        }

        dependencies {
            testImplementation(platform(rootProject.libs.junit.bom))
            testImplementation(rootProject.libs.junit.jupiter)
            testRuntimeOnly(rootProject.libs.junit.launcher)
        }

        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            workingDir = project.layout.buildDirectory.get().asFile
        }
    }
}

configurations {
    compileOnly {
        extendsFrom(shade)
    }

    "modCompileOnly" {
        extendsFrom(shade)
    }

    "gameTestCompileOnly" {
        extendsFrom(shade)
    }
}

neoForge {
    version = libs.versions.neoforge.get()

    // Adapter compares patched classes with the unobfuscated vanilla bytecode.
    val cleanMinecraft = layout.buildDirectory.file("connector/minecraft-renamed.jar").get().asFile
    additionalMinecraftArtifacts.put("vanillaDeobfuscated", cleanMinecraft)

    accessTransformers {
        from(project.file("src/mod/resources/META-INF/accesstransformer.cfg"))
    }

    parchment {
        mappingsVersion = libs.versions.parchment.mappings.get()
        minecraftVersion = libs.versions.parchment.mc.get()
    }

    runs {
        configureEach {
            systemProperty("connector.clean.path", cleanMinecraft.absolutePath)
            additionalRuntimeClasspathConfiguration.extendsFrom(shade)
            additionalRuntimeClasspathConfiguration.dependencies.add(dependencies.create(files(tasks.jar)))
        }

        val config = Action<RunModel> {
            systemProperty("forge.logging.console.level", "debug")
            systemProperty("forge.logging.markers", "REGISTRIES,SCAN,FMLHANDSHAKE,COREMOD")
            systemProperty("connector.logging.markers", "MIXINPATCH,MERGER")
            systemProperty("mixin.debug.export", "true")
            gameDirectory.set(layout.projectDirectory.dir("run"))
        }

        create("client") {
            client()
            config(this)
        }

        create("server") {
            server()
            config(this)
        }

        create("gameTestServer") {
            type = "gameTestServer"
            gameDirectory = gameTestDirectory
            systemProperty("connector.logging.markers", "MIXINPATCH")
            systemProperty("connector.cache.enabled", "false")
            // Use the real Fabric discovery path instead of putting the fixture on the mod classpath.
            val fixtures = listOf(olderTestChild, replacedParent, testBundle, gameTestJar).joinToString(",") {
                it.get().archiveFile.get().asFile.absolutePath
            }
            systemProperty("connector.additionalModLocations", fixtures)
        }
    }

    addModdingDependenciesTo(mod)
    addModdingDependenciesTo(gameTest)

    mods {
        maybeCreate("connector").apply {
            sourceSet(mod)
        }
    }
}

repositories {
    maven {
        name = "Sinytra"
        url = uri("https://maven.sinytra.org")
        content {
            includeGroupAndSubgroups("org.sinytra")
        }
    }
    maven {
        name = "Fabric"
        url = uri("https://maven.fabricmc.net")
    }
}

dependencies {
    shade(libs.forgified.fabric.loader)
    shade(libs.classtweaker) { isTransitive = false }
    shade(libs.auto.renaming.tool) { isTransitive = false }
    shade(libs.adapter.core) { isTransitive = false }
    shade(project(":transformer")) { isTransitive = false }

    val forgifiedFabricApi = (dependencies.create(libs.forgified.fabric.api.get()) as ExternalModuleDependency).apply {
        exclude(group = "org.sinytra", module = "forgified-fabric-loader")
    }
    implementation(forgifiedFabricApi)
    "modImplementation"(forgifiedFabricApi)
    "gameTestCompileOnly"(forgifiedFabricApi)

    "modCompileOnly"(sourceSets.main.get().output)
    testImplementation(libs.gson)
}

val modJar: Jar by tasks.creating(Jar::class) {
    from(mod.output)
    manifest.attributes("Implementation-Version" to project.version)
    archiveClassifier.set("mod")
}
localJarJar("modJarConfig", "org.sinytra:connector-mod", project.version.toString(), modJar)

val depsJar: ShadowJar by tasks.creating(ShadowJar::class) {
    configurations = listOf(shade)

    exclude(
        "assets/fabricloader/**",
        "META-INF/*.SF", "META-INF/*.RSA",
        "META-INF/maven/**", "META-INF/jars/**", "META-INF/jarjar/**"
    )
    exclude("META-INF/services/net.neoforged.neoforgespi.language.IModLanguageLoader")
    exclude("ui/**")
    exclude("*.json", "*.html", "*.version")
    exclude("module-info.class")
    exclude("LICENSE.txt")

    dependencies {
        exclude(dependency("org.ow2.asm:"))
        exclude(dependency("net.sf.jopt-simple:"))
        exclude(dependency("com.google.guava:guava"))
        exclude(dependency("com.google.code.gson:gson"))
    }

    archiveClassifier.set("deps")
}

val fullJar by tasks.registering(ShadowJar::class) {
    from(
        depsJar.archiveFile.map(::zipTree),
        tasks.jar.flatMap { it.archiveFile.map(::zipTree) })
    mergeServiceFiles() // Relocate services
    relocate("net.neoforged.srgutils", "reloc.net.neoforged.srgutils")
    relocate("net.fabricmc.classtweaker", "reloc.net.fabricmc.classtweaker")
    relocate("org.sat4j", "reloc.org.sat4j")
    relocate("net.bytebuddy", "reloc.net.bytebuddy")
    manifest.attributes(tasks.jar.get().manifest.attributes)
    archiveClassifier.set("full")
}

tasks {
    test {
        val distribution = fullJar.flatMap { it.archiveFile }
        inputs.file(distribution)
        systemProperty("connector.distribution", distribution.get().asFile.absolutePath)
    }

    jar {
        manifest {
            attributes(
                "Specification-Title" to project.name,
                "Specification-Vendor" to "Sinytra",
                "Specification-Version" to "1",
                "Implementation-Title" to project.name,
                "Implementation-Version" to project.version,
                "Implementation-Vendor" to "Sinytra",
                "Automatic-Module-Name" to "org.sinytra.connector",
                "Fabric-Loader-Version" to libs.versions.forgified.fabric.loader.get().split("+")[1]
            )
        }
    }
    assemble {
        dependsOn(fullJar)
    }
    withType<RunGameTask> {
        // ModDev writes a legacy classpath file without building the jars it references.
        dependsOn(jar, shade)
    }
    named("runGameTestServer") {
        dependsOn(olderTestChild, replacedParent, testBundle, gameTestJar)
        doFirst {
            val directory = gameTestDirectory.get().asFile
            directory.mkdirs()
            directory.resolve("server.properties").createNewFile()
            directory.resolve("logs/latest.log").delete()
        }

        doLast {
            // A loader failure can terminate the game with exit code zero before any test runs.
            val log = gameTestDirectory.get().file("logs/latest.log").asFile
            val output = log.readText()
            val expected = 14
            check("Running test batch 'connector:0' ($expected tests)" in output &&
                    "All $expected required tests passed" in output) {
                "Expected $expected Connector game tests to pass. See $log"
            }
        }
    }
}

val versionPattern = "(?<ver>[\\d.]+)-?(?<channel>beta)?\\.?(?<mod>\\d+)?\\+?(?<game>[\\d.]+)?(?:\\+(?<dev>dev)?-?(?<hash>.+)?)?".toRegex()

publishMods {
    file.set(fullJar.flatMap { it.archiveFile })
    changelog.set(providers.environmentVariable("CHANGELOG").orElse("# $version"))
    type.set(PUBLISH_RELEASE_TYPE.orElse("alpha").map(ReleaseType::of))
    modLoaders.add("neoforge")
    dryRun.set(!providers.environmentVariable("CI").isPresent)
    displayName.set(version.map { s ->
        val matched = versionPattern.matchEntire(s) ?: throw IllegalArgumentException("Unexpected version format")
        val mainVer = matched.groups["ver"]?.value ?: throw IllegalArgumentException("Missing main version")
        val channelVer = matched.groups["channel"]?.value?.let { it + (matched.groups["mod"]?.value?.let { m -> " $m" } ?: "") } ?: ""
        val devHash = matched.groups["hash"]?.value?.let { "(dev $it)" } ?: ""
        "Connector $mainVer" + (if (channelVer.isNotEmpty()) " $channelVer" else "") + (if (devHash.isNotEmpty()) " $devHash" else "")
    })

    github {
        accessToken.set(providers.environmentVariable("GITHUB_TOKEN"))
        repository.set(githubRepository)
        commitish.set(publishBranch)
    }
    curseforge {
        accessToken.set(providers.environmentVariable("CURSEFORGE_TOKEN"))
        projectId.set(curseForgeId)
        minecraftVersions.add(versionMc)
        client.set(true)
        server.set(true)
        requires {
            slug.set(forgifiedFabricApiCurseForge)
        }
        optional {
            slug.set(connectorExtrasCurseForge)
        }
    }
    modrinth {
        accessToken.set(providers.environmentVariable("MODRINTH_TOKEN"))
        projectId.set(modrinthId)
        minecraftVersions.add(versionMc)
        requires {
            id.set(forgifiedFabricApiModrinth)
        }
        optional {
            id.set(connectorExtrasModrinth)
        }
    }
}

configurations.runtimeElements {
    setExtendsFrom(emptySet())
    outgoing {
        artifacts.clear()
        artifact(fullJar)
    }
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            suppressAllPomMetadataWarnings()

            from(components["java"])
        }
    }

    repositories {
        val env = System.getenv()
        if (env["MAVEN_URL"] != null) {
            repositories.maven {
                url = uri(env["MAVEN_URL"] as String)
                if (env["MAVEN_USERNAME"] != null) {
                    credentials {
                        username = env["MAVEN_USERNAME"]
                        password = env["MAVEN_PASSWORD"]
                    }
                }
            }
        }
    }
}

wiki {
    docs {
        create("connector") {
            root = file("docs")
        }
    }
}

fun localJarJar(configName: String, mavenCoords: String, version: String, artifact: Any) {
    configurations.create(configName) {
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage.JAVA_RUNTIME))
        }
        outgoing {
            artifact(artifact)
            capability("$mavenCoords:$version")
        }
    }
    dependencies {
        jarJar(project(":")) { capabilities { requireCapability(mavenCoords) } }
    }
}
