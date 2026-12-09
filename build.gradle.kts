plugins {
    kotlin("jvm") version "2.5.0"
}

group = "com.mkbridge"
version = "1.1.0"

val jdaVersion = "6.7.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/") {
        name = "papermc"
    }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.+")
    compileOnly("net.dv8tion:JDA:$jdaVersion") {
        exclude(module = "opus-java")
        exclude(module = "tink")
    }

    testImplementation("io.papermc.paper:paper-api:26.3.build.+")
    testImplementation("net.dv8tion:JDA:$jdaVersion") {
        exclude(module = "opus-java")
        exclude(module = "tink")
    }
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(25)
}

tasks.withType<ProcessResources>().configureEach {
    val props = mapOf(
        "version" to project.version.toString(),
        "kotlinVersion" to kotlin.coreLibrariesVersion,
        "jdaVersion" to jdaVersion,
    )
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.test {
    useJUnitPlatform()
    systemProperty("java.awt.headless", "true")
}

val devSourceSet = sourceSets.create("dev")
configurations.named(devSourceSet.compileOnlyConfigurationName) {
    extendsFrom(configurations.compileOnly.get())
    extendsFrom(configurations.implementation.get())
}

tasks.register<Jar>("devJar") {
    archiveBaseName.set("DevAutoOp")
    archiveVersion.set("")
    from(devSourceSet.output)
}
