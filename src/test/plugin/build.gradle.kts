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

dependencies {
    val connectorVersion: String by project
    compileOnly("org.sinytra.connector:transformer:$connectorVersion")
    compileOnly("net.neoforged.fancymodloader:loader:4.0.45") { isTransitive = false }
}
