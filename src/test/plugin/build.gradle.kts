import java.util.jar.JarFile

plugins { java }

java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))

repositories {
    exclusiveContent {
        forRepository { mavenLocal() }
        filter {
            includeModule("org.sinytra.connector", "transformer")
            includeModule("org.sinytra", "AutoRenamingTool")
            includeModule("org.sinytra", "forgified-fabric-loader")
            includeModule("org.sinytra.adapter", "core")
        }
    }
    mavenCentral()
    maven("https://libraries.minecraft.net") { content { includeGroup("com.mojang") } }
    maven("https://maven.sinytra.org") { content { includeGroupAndSubgroups("org.sinytra") } }
    maven("https://maven.neoforged.net/releases")
    maven("https://maven.fabricmc.net")
}

dependencies {
    val connectorVersion = providers.gradleProperty("connectorVersion").get()
    compileOnly("org.sinytra.connector:transformer:$connectorVersion")
    compileOnly("net.neoforged.fancymodloader:loader:12.0.17") { isTransitive = false }
}

tasks.check {
    dependsOn(tasks.jar)
    inputs.files(tasks.jar)
    doLast {
        JarFile(tasks.jar.get().archiveFile.get().asFile).use { jar ->
            for (service in listOf("org.sinytra.connector.transformer.api.TransformerPlugin",
                    "net.neoforged.neoforgespi.locating.IModFileCandidateLocator")) {
                val entry = checkNotNull(jar.getEntry("META-INF/services/$service"))
                val provider = jar.getInputStream(entry).bufferedReader().use { it.readText().trim() }
                checkNotNull(jar.getEntry(provider.replace('.', '/') + ".class"))
            }
        }
    }
}
