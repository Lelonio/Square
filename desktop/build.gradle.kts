import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.3.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21"
    id("org.jetbrains.compose") version "1.10.3"
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.json:json:20240303")
}

val nativeDir = rootDir.resolve("../native")
val appResources = layout.buildDirectory.dir("appResources")

/** The same Rust engine the phone runs, built for this computer. */
val cargoBuild by tasks.registering(Exec::class) {
    workingDir = nativeDir
    val installed = File(System.getProperty("user.home"), ".cargo/bin/cargo.exe")
    commandLine(if (installed.isFile) installed.absolutePath else "cargo", "build", "--release")
}

val copyNative by tasks.registering(Copy::class) {
    dependsOn(cargoBuild)
    from(nativeDir.resolve("target/release")) { include("squarecore.dll") }
    into(appResources.map { it.dir("windows") })
}

// Spotify's query identifiers, shared with the Android app.
tasks.processResources { from(rootDir.resolve("../pathfinder.json")) }

tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(copyNative) }

compose.desktop {
    application {
        mainClass = "dev.lelonio.square.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "Square"
            packageVersion = "0.1.0"
            modules("java.net.http", "java.desktop")
            appResourcesRootDir.set(appResources)
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}
