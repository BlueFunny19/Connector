import com.github.jengelman.gradle.plugins.shadow.transformers.Log4j2PluginsCacheFileTransformer
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    `java-library`
    `maven-publish`
    id("com.gradleup.shadow")
}

group = "org.sinytra.connector"
version = rootProject.version

// The standalone Probe is built locally, not distributed with the plugin API.
shadow {
    addShadowVariantIntoJavaComponent = false
}

val runner = sourceSets.create("runner")
val shade = configurations.create("shade")
val probeRuntime = configurations.named("runtimeClasspath")

configurations {
    "runnerCompileClasspath" { extendsFrom(compileClasspath.get()) }
}

repositories {
    mavenCentral()
    maven("https://maven.neoforged.net/releases")
    maven("https://libraries.minecraft.net") { content { includeGroup("com.mojang") } }
}

dependencies {
    api(libs.adapter.core)
    api(libs.auto.renaming.tool) { isTransitive = false }
    // ART exposes IMappingFile in its public API. Do not pull in ART's command-line runtime.
    api(libs.srgutils)
    api(libs.forgified.fabric.loader)
    implementation(platform(libs.log4j.bom))
    implementation(libs.log4j.core)
    implementation(libs.log4j.slf4j)
    implementation(libs.mojang.logging)
    implementation(libs.gson)
    implementation(libs.fml)
    implementation(libs.mixin)
    compileOnly(libs.annotations)

    testImplementation(runner.output)
    testImplementation(libs.picocli.cli)
    "runnerImplementation"(sourceSets.main.get().output)
    "runnerImplementation"(libs.picocli.cli)
    shade(libs.picocli.cli)
    "runnerAnnotationProcessor"(libs.picocli.codegen)
}

object ProbeLegalResources {
    const val DIRECTORY = "META-INF/licenses/third-party"
    private val legalName = Regex("(?i)(?:licen[cs]es?|notices?|copying|copyright)(?:[._-].+)?")

    fun matches(path: String): Boolean {
        if (path.endsWith(".class")) {
            return false
        }
        return path.startsWith("licenses/", ignoreCase = true) ||
            path.startsWith("META-INF/licenses/", ignoreCase = true) ||
            path.equals("META-INF/DEPENDENCIES", ignoreCase = true) ||
            legalName.matches(path.substringAfterLast('/'))
    }
}

data class ProbeDependencyArchive(
    @get:Input val namespace: String,
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val file: File
)

@CacheableTask
abstract class BundleProbeNotices : DefaultTask() {
    @get:Nested
    abstract val archives: ListProperty<ProbeDependencyArchive>

    @get:OutputFile
    abstract val bundle: RegularFileProperty

    @TaskAction
    fun collectNotices() {
        val destination = bundle.get().asFile
        destination.parentFile.mkdirs()
        ZipOutputStream(destination.outputStream().buffered()).use { output ->
            for ((namespace, file) in archives.get()) {
                ZipFile(file).use { source ->
                    for (entry in source.entries()) {
                        if (entry.isDirectory || !ProbeLegalResources.matches(entry.name)) {
                            continue
                        }
                        val copy = ZipEntry("$namespace/${entry.name}").apply {
                            time = 0L
                            method = ZipEntry.STORED
                            size = entry.size
                            crc = entry.crc
                        }
                        output.putNextEntry(copy)
                        source.getInputStream(entry).use { it.copyTo(output) }
                        output.closeEntry()
                    }
                }
            }
        }
    }
}

val probeNotices = tasks.register<BundleProbeNotices>("bundleProbeNotices") {
    // Read the same artifacts as Shadow before duplicate-name filtering loses their provenance.
    val runtimeArtifacts = probeRuntime.flatMap { it.incoming.artifacts.resolvedArtifacts }
    archives.set(runtimeArtifacts.zip(shade.incoming.artifacts.resolvedArtifacts) { runtime, cli ->
        (runtime + cli).map { artifact ->
            val module = artifact.id.componentIdentifier as ModuleComponentIdentifier
            val namespace = "${module.group}/${module.module}/${module.version}/${artifact.file.name}"
            ProbeDependencyArchive(namespace, artifact.file)
        }.distinct().sortedBy { it.namespace }
    })
    bundle.set(layout.buildDirectory.file("generated/probe/dependency-notices.zip"))
}

tasks {
    jar {
        manifest.attributes(
            "Main-Class" to "org.sinytra.connector.transformer.runner.cli.Main",
            "Implementation-Version" to project.version
        )
    }
    shadowJar {
        configurations = probeRuntime.map { listOf(it, shade) }
        from(runner.output)
        from(rootProject.file("src/main/resources/META-INF/licenses")) { into("META-INF/licenses") }
        from(probeNotices.flatMap { it.bundle }.map { zipTree(it.asFile) }) {
            into(ProbeLegalResources.DIRECTORY)
            duplicatesStrategy = DuplicatesStrategy.FAIL
        }
        // Some shaded libraries ship no license file. Keep their notices out of the thin library.
        from("src/runner/legal") {
            into(ProbeLegalResources.DIRECTORY)
            duplicatesStrategy = DuplicatesStrategy.FAIL
        }
        filesMatching(listOf("META-INF/services/**", "META-INF/org/apache/logging/log4j/core/config/plugins/Log4j2Plugins.dat")) {
            duplicatesStrategy = DuplicatesStrategy.INCLUDE
        }
        transform<Log4j2PluginsCacheFileTransformer>()
        mergeServiceFiles()
        val connectorLicense = rootProject.file("LICENSE")
        eachFile {
            // Keep only the scoped copies of dependency notices, not Shadow's original flat entries.
            if (path == relativeSourcePath.pathString && ProbeLegalResources.matches(path) && file != connectorLicense) {
                exclude()
            }
            // The command-line tool owns its logging configuration.
            if (path == "log4j2.xml" && file.parentFile != runner.output.resourcesDir) {
                exclude()
            }
        }
    }
    test {
        val distribution = shadowJar.flatMap { it.archiveFile }
        val library = jar.flatMap { it.archiveFile }
        inputs.files(distribution, library)
        systemProperty("connector.probe.distribution", distribution.get().asFile.absolutePath)
        systemProperty("connector.probe.library", library.get().asFile.absolutePath)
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
