import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.3.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21"
    id("org.jetbrains.compose") version "1.10.3"
}

kotlin { jvmToolchain(21) }

/**
 * Screens shared with the Android app, taken from its sources at every build so
 * that there is one copy of each. A file Windows cannot run as it is has a
 * desktop version under src/main/kotlin and is left out here.
 */
val portScreens by tasks.registering(Sync::class) {
    from(rootDir.resolve("../app/src/main/java")) {
        include("dev/lelonio/square/ui/glass/**", "dev/lelonio/square/data/SpotifyHome.kt")
        include("dev/lelonio/square/ui/theme/Theme.kt", "dev/lelonio/square/ui/theme/Fonts.kt")
        exclude("dev/lelonio/square/ui/glass/Coroutines.kt", "dev/lelonio/square/ui/glass/WaveformSeekBar.kt")
        exclude("dev/lelonio/square/ui/glass/backdrop/Platform.kt")
        exclude("dev/lelonio/square/ui/glass/backdrop/RuntimeShader.kt")
        exclude("dev/lelonio/square/ui/glass/backdrop/internal/Paint.kt")
        exclude("dev/lelonio/square/ui/glass/backdrop/internal/RenderEffect.kt")
    }
    into(layout.buildDirectory.dir("ported"))
}
kotlin.sourceSets.main { kotlin.srcDir(portScreens) }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.json:json:20240303")
    implementation("com.adamglin:phosphor-icon:1.0.0")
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
tasks.processResources {
    from(rootDir.resolve("../pathfinder.json"))
    from(rootDir.resolve("../app/src/main/res/font"))
}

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
