import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import java.lang.classfile.ClassFile
import java.lang.constant.ClassDesc
import java.lang.constant.ConstantDescs
import java.lang.constant.MethodTypeDesc
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    java
    `maven-publish`
    alias(libs.plugins.moddev)
    alias(libs.plugins.shadow) apply false
    alias(libs.plugins.spotless)
}

val versionConnector = providers.gradleProperty("versionConnector").get()
val releaseVersion = "$versionConnector+${libs.versions.minecraft.get()}"
val releaseBuild = providers.gradleProperty("connectorRelease").orNull?.toBooleanStrict() ?: false
val revision = providers.exec { commandLine("git", "rev-parse", "--short=10", "HEAD") }.standardOutput.asText

group = "org.sinytra"
version = if (releaseBuild) releaseVersion else "$releaseVersion+dev-g${revision.get().trim()}"
logger.lifecycle("Project version: $version")

allprojects {
    apply(plugin = "com.diffplug.spotless")
    spotless {
        ratchetFrom("56780bc6365c628fa75479875c999711ca43c897")
        java {
            target("src/**/*.java")
            eclipse("4.35").configFile(rootProject.file("codeformat/eclipse.xml"))
            importOrderFile(rootProject.file("codeformat/connector.importorder"))
            removeUnusedImports()
            trimTrailingWhitespace()
            endWithNewline()
        }
    }

    repositories {
        // Only locally maintained artifacts come from the staging repository.
        exclusiveContent {
            forRepository { mavenLocal() }
            filter {
                includeModule("org.sinytra", "AutoRenamingTool")
                includeModule("org.sinytra", "forgified-fabric-loader")
                includeModule("org.sinytra.adapter", "core")
                includeModule("org.sinytra.launchpad", "launchpad")
                includeGroupAndSubgroups("org.sinytra.forgified-fabric-api")
            }
        }
        maven("https://maven.sinytra.org") { content { includeGroupAndSubgroups("org.sinytra") } }
        maven("https://maven.fabricmc.net") { content { includeGroupAndSubgroups("net.fabricmc") } }
    }

    plugins.withType<JavaPlugin> {
        java {
            toolchain.languageVersion.set(JavaLanguageVersion.of(25))
            withSourcesJar()
        }
        tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
        tasks.withType<Jar>().matching { it.name != "fullJar" }.configureEach {
            from(rootProject.file("LICENSE")) { into("META-INF/licenses"); rename { "Connector.txt" } }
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
            systemProperty("java.io.tmpdir", temporaryDir.absolutePath)
        }
    }
}

val mod = sourceSets.create("mod")
val gameTest = sourceSets.create("gameTest")
val shade = configurations.create("shade")
val gameTestDirectory = layout.buildDirectory.dir("gametest")

neoForge {
    version = libs.versions.neoforge.get()
    validateAccessTransformers = true
    accessTransformers { from(project.file("src/mod/resources/META-INF/accesstransformer.cfg")) }
    addModdingDependenciesTo(mod)
    addModdingDependenciesTo(gameTest)

    // The Adapter needs the same unmodified game classes as an installed client or server.
    val cleanMinecraft = layout.buildDirectory.file("connector/minecraft-clean.jar").get().asFile
    additionalMinecraftArtifacts.put("vanillaDeobfuscated", cleanMinecraft)
    mods {
        create("connector") { sourceSet(mod) }
    }
    runs {
        configureEach {
            systemProperty("connector.clean.path", cleanMinecraft.absolutePath)
            systemProperty("connector.logging.markers", "MIXINPATCH,MERGER")
        }
        create("client") { client() }
        create("server") {
            server()
            programArgument("nogui")
        }
        create("gameTestServer") {
            type = "gameTestServer"
            gameDirectory = gameTestDirectory
            systemProperty("connector.cache.enabled", "false")
            programArguments.addAll("--tests", "connector_test:*", "--report", "connector-tests.xml")
        }
    }
}

configurations {
    implementation { extendsFrom(shade) }
    "modCompileOnly" { extendsFrom(shade) }
}

dependencies {
    shade(libs.adapter.core) { isTransitive = false }
    shade(libs.auto.renaming.tool) { isTransitive = false }
    shade(project(":transformer")) { isTransitive = false }

    implementation(libs.launchpad)
    "modImplementation"(libs.launchpad)
    "modCompileOnly"(sourceSets.main.get().output)
    val fabricApi = (dependencies.create(libs.forgified.fabric.api.get()) as ExternalModuleDependency).apply {
        exclude(group = "org.sinytra", module = "forgified-fabric-loader")
    }
    implementation(fabricApi)
    "modImplementation"(fabricApi)
    "gameTestCompileOnly"(fabricApi)
    "gameTestCompileOnly"(libs.forgified.fabric.loader)
    "gameTestCompileOnly"(sourceSets.main.get().output)
    "gameTestCompileOnly"(project(":transformer"))
    testImplementation(libs.gson)
    testImplementation(libs.fml)
    testImplementation(libs.mixin)
    testRuntimeOnly(libs.forgified.fabric.loader)
}

val modJar = tasks.register<Jar>("modJar") {
    from(mod.output)
    manifest.attributes("Implementation-Version" to project.version)
    archiveClassifier.set("mod")
}

// FML loads the services before the game layer. Only the nested jar contains the mod classes.
configurations.create("modJarConfig") {
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
    outgoing {
        artifact(modJar)
        capability("org.sinytra:connector-mod:${project.version}")
    }
}
dependencies {
    jarJar(project(":")) { capabilities { requireCapability("org.sinytra:connector-mod") } }
}

tasks.jar {
    from("src/mod/resources/META-INF/neoforge.mods.toml") { into("META-INF") }
    from("src/mod/resources/logo.png")
    manifest.attributes(
        "Specification-Title" to project.name,
        "Specification-Vendor" to "Sinytra",
        "Specification-Version" to "1",
        "Implementation-Title" to project.name,
        "Implementation-Version" to project.version,
        "Implementation-Vendor" to "Sinytra",
        "Automatic-Module-Name" to "org.sinytra.connector"
    )
}

val fullJar = tasks.register<ShadowJar>("fullJar") {
    from(tasks.jar.flatMap { task -> task.archiveFile.map { zipTree(it) } })
    configurations = listOf(shade)
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/maven/**", "module-info.class", "LICENSE.txt")
    duplicatesStrategy = DuplicatesStrategy.FAIL
    filesMatching("META-INF/licenses/Connector.txt") { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
    filesMatching("META-INF/services/**") { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
    mergeServiceFiles()
    manifest.attributes(tasks.jar.get().manifest.attributes)
    archiveClassifier.set("full")
}

tasks.assemble { dependsOn(fullJar) }
tasks.test {
    val distribution = fullJar.flatMap { it.archiveFile }
    inputs.file(distribution)
    systemProperty("connector.distribution", distribution.get().asFile.absolutePath)
}

fun nestedFixture(name: String) = tasks.register<Jar>(name + "Fixture") {
    from("src/gameTest/fixtures/$name")
    archiveFileName.set("$name.jar")
    destinationDirectory.set(layout.buildDirectory.dir("test-mods"))
}
val serverFixture = nestedFixture("nested-server")
val clientFixture = nestedFixture("nested-client")

// Javac sees the private field; the Fabric fixture widens it only when the mod is loaded.
val biomeFieldFixture = tasks.register("generateBiomeFieldFixture") {
    val output = layout.buildDirectory.dir("generated/biomeFieldFixture")
    outputs.dir(output)
    doLast {
        val name = "org/sinytra/connectortest/BiomeFieldFixture"
        val biome = ClassDesc.of("net.minecraft.world.level.biome.Biome")
        val attributes = ClassDesc.of("net.minecraft.world.attribute.EnvironmentAttributeMap")
        val access = ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC
        val bytes = ClassFile.of().build(ClassDesc.ofInternalName(name)) { builder ->
            builder.withVersion(ClassFile.JAVA_17_VERSION, 0)
                .withFlags(ClassFile.ACC_PUBLIC)
                .withMethodBody("write", MethodTypeDesc.of(ConstantDescs.CD_void, biome, attributes), access) { code ->
                    code.aload(0).aload(1).putfield(biome, "attributes", attributes).return_()
                }
                .withMethodBody("read", MethodTypeDesc.of(attributes, biome), access) { code ->
                    code.aload(0).getfield(biome, "attributes", attributes).areturn()
                }
        }
        val classFile = output.get().file("$name.class").asFile
        classFile.parentFile.mkdirs()
        classFile.writeBytes(bytes)
    }
}
gameTest.compileClasspath += files(biomeFieldFixture)

val gameTestJar = tasks.register<Jar>("gameTestJar") {
    from(gameTest.output)
    from(biomeFieldFixture)
    into("META-INF/jars") { from(serverFixture, clientFixture) }
    archiveClassifier.set("gametest")
    destinationDirectory.set(gameTestDirectory.map { it.dir("mods") })
    archiveFileName.set("connector-tests.jar")
}

tasks.named("runGameTestServer") {
    dependsOn(gameTestJar)
    val report = gameTestDirectory.map { it.file("connector-tests.xml") }
    doFirst { report.get().asFile.delete() }
    doLast {
        // A loader failure can exit successfully before discovery. Require our own tests, not a global count.
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(report.get().asFile)
        val cases = xml.getElementsByTagName("testcase")
        val names = (0 until cases.length).map { cases.item(it).attributes.getNamedItem("name").nodeValue }
        val required = setOf(
            "fabric_server_lifecycle",
            "transformed_metadata_keeps_aliases",
            "nested_jar_has_independent_resources",
            "client_only_nested_jar_is_filtered",
            "item_use_retarget_keeps_placement_updates",
            "piglin_barter_keeps_currency_hooks",
            "redirected_biome_field_is_writable"
        ).map { "connector_test:connector_game_tests_$it" } +
            "connector_test:early_coremod_stage_test_biome_field_anchor_matches_mixin_stage"
        val missing = required - names.toSet()
        check(missing.isEmpty() && listOf("failure", "error", "skipped").all { xml.getElementsByTagName(it).length == 0 }) {
            "Incomplete Connector game tests: $names, missing $missing. See ${report.get().asFile}"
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
}
