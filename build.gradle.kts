plugins {
    id("net.fabricmc.fabric-loom") version "1.20-SNAPSHOT"
    id("maven-publish")
}

version = property("mod_version") as String
group = property("maven_group") as String

base {
    archivesName.set(property("archives_base_name") as String)
}

repositories {
    mavenCentral()
    maven {
        name = "Nucleoid"
        url = uri("https://maven.nucleoid.xyz/")
    }
}

sourceSets {
    create("gametest") {
        compileClasspath += main.get().compileClasspath + main.get().output
        runtimeClasspath += main.get().runtimeClasspath + main.get().output
    }
}

loom {
    // Strictly server-side mod: no splitEnvironmentSourceSets, no src/client.
    mods {
        register("tavernbrew") {
            sourceSet(sourceSets.main.get())
        }
        register("tavernbrew-gametest") {
            sourceSet(sourceSets["gametest"])
        }
    }

    runs {
        register("gametest") {
            server()
            name("Game Test")
            vmArg("-Dfabric-api.gametest=true")
            vmArg("-Dfabric-api.gametest.report-file=${layout.buildDirectory.get().asFile.absolutePath}/gametest-report.xml")
            runDir("build/gametest")
            source(sourceSets["gametest"])
        }
    }
}

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft_version")}")
    implementation("net.fabricmc:fabric-loader:${property("loader_version")}")
    implementation("net.fabricmc.fabric-api:fabric-api:${property("fabric_api_version")}")

    // Polymer (server-side items & auto-resourcepack) + SGUI (server-side recipe menu)
    implementation("eu.pb4:polymer-core:${property("polymer_version")}")
    implementation("eu.pb4:polymer-resource-pack:${property("polymer_version")}")
    implementation("eu.pb4:sgui:${property("sgui_version")}")

    // Unit testing (JUnit 5)
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.processResources {
    val modVersion = project.version.toString()
    inputs.property("version", modVersion)
    filesMatching("fabric.mod.json") {
        expand("version" to modVersion)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(25)
    options.encoding = "UTF-8"
}

java {
    withSourcesJar()
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

tasks.test {
    useJUnitPlatform()
}
