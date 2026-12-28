import java.util.jar.JarFile

plugins {
    java
}

repositories {
    exclusiveContent {
        forRepository { mavenLocal() }
        filter {
            includeGroup("org.sinytra")
            includeGroup("org.sinytra.adapter")
            includeGroup("org.sinytra.connector")
        }
    }
    mavenCentral()
    maven("https://libraries.minecraft.net") { content { includeGroup("com.mojang") } }
    maven("https://maven.neoforged.net/releases")
    maven("https://maven.fabricmc.net")
}

val fullLoader by configurations.creating {
    isTransitive = false
}

dependencies {
    val connectorVersion: String by project
    compileOnly("org.sinytra.connector:transformer:$connectorVersion")
    compileOnly("net.neoforged.fancymodloader:loader:4.0.45") { isTransitive = false }
    fullLoader("org.sinytra:forgified-fabric-loader:2.5.70-bf.1+0.19.5+1.21.1:full")
}

tasks.check {
    dependsOn(tasks.jar)
    inputs.files(fullLoader, tasks.jar)
    doLast {
        JarFile(fullLoader.singleFile).use { jar ->
            checkNotNull(jar.getEntry("reloc/net/neoforged/srgutils/IMappingFile.class"))
            checkNotNull(jar.getEntry("reloc/org/sat4j/specs/ISolver.class"))
        }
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
