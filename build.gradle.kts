plugins {
    java
    id("com.gradleup.shadow") version "9.2.2"
}
group = "dev.ac130"
version = "0.3.0"
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.codemc.io/repository/maven-public/")
    maven("https://repo.momirealms.net/snapshots")
}
dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT")
    implementation("com.github.retrooper:packetevents-spigot:2.15.1")
    implementation("net.kyori:adventure-nbt:4.26.1")
    implementation("net.momirealms:sparrow-ui:beta.39")
    testImplementation("io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT")
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks {
    shadowJar {
        archiveClassifier.set("")
        relocate("com.github.retrooper.packetevents", "dev.ac130.libs.packetevents")
        relocate("io.github.retrooper.packetevents", "dev.ac130.libs.packetevents.bukkit")
        relocate("net.momirealms.sparrow.ui", "dev.ac130.libs.sparrow.ui")
        mergeServiceFiles()
    }
    build { dependsOn(shadowJar) }
    test { useJUnitPlatform() }
    processResources {
        filesMatching("plugin.yml") { expand("version" to project.version) }
    }
}
