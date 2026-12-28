import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.3.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21"
    id("org.jetbrains.compose") version "1.10.3"
    kotlin("plugin.serialization") version "2.3.21"
}

kotlin { jvmToolchain(21) }

/**
 * Screens shared with the Android app, taken from its sources at every build so
 * that there is one copy of each. A file Windows cannot run as it is has a
 * desktop version under src/main/kotlin and is left out here.
 */
// `-PfullPort` compiles the whole phone app. Without it, the small app in src/mini.
val fullPort = providers.gradleProperty("fullPort").isPresent

val portScreens by tasks.registering(Sync::class) {
    if (fullPort) {
        from(rootDir.resolve("../app/src/main/java")) {
            exclude("dev/lelonio/square/ui/glass/Coroutines.kt")
            exclude("dev/lelonio/square/ui/glass/backdrop/Platform.kt")
            exclude("dev/lelonio/square/ui/glass/backdrop/RuntimeShader.kt")
            exclude("dev/lelonio/square/ui/glass/backdrop/internal/Paint.kt")
            exclude("dev/lelonio/square/ui/glass/backdrop/internal/RenderEffect.kt")
            // Only Android has these: home screen widgets, the car, its own
            // background service and activity, and the reports about the phone.
            exclude("dev/lelonio/square/widget/**", "dev/lelonio/square/diagnostics/**")
            exclude("dev/lelonio/square/playback/PlaybackService.kt", "dev/lelonio/square/playback/MediaBrowseTree.kt")
            exclude("dev/lelonio/square/playback/CarArtworkPlayer.kt", "dev/lelonio/square/playback/websdk/**")
            exclude("dev/lelonio/square/ui/MainActivity.kt", "dev/lelonio/square/download/DownloadService.kt")
            rootDir.resolve("android-only.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
                .forEach { exclude("dev/lelonio/square/$it") }
        }
        from(rootDir.resolve("../innertube/src/main/kotlin"))
    } else {
        from(rootDir.resolve("../app/src/main/java")) {
            include("dev/lelonio/square/ui/glass/**", "dev/lelonio/square/data/SpotifyHome.kt")
            include("dev/lelonio/square/ui/theme/Theme.kt", "dev/lelonio/square/ui/theme/Fonts.kt")
            exclude("dev/lelonio/square/ui/glass/Coroutines.kt", "dev/lelonio/square/ui/glass/WaveformSeekBar.kt")
            exclude("dev/lelonio/square/ui/glass/backdrop/Platform.kt")
            exclude("dev/lelonio/square/ui/glass/backdrop/RuntimeShader.kt")
            exclude("dev/lelonio/square/ui/glass/backdrop/internal/Paint.kt")
            exclude("dev/lelonio/square/ui/glass/backdrop/internal/RenderEffect.kt")
        }
    }
    into(layout.buildDirectory.dir("ported"))

    // One-off Android lines in files that are otherwise used as they are: the
    // copies are changed, never the originals. See patches.txt.
    if (fullPort) {
        val list = rootDir.resolve("patches.txt")
        inputs.file(list)
        val ported = layout.buildDirectory.dir("ported")
        doLast {
            list.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
                val (path, from, to) = line.split(" ||| ")
                val file = ported.get().file("dev/lelonio/square/$path").asFile
                val text = file.readText()
                check(from in text) { "patches.txt no longer matches $path: $from" }
                file.writeText(text.replace(from, to))
            }
        }
    }
}
/** The app's R class, from its own resource files. */
val generateR by tasks.registering {
    val res = rootDir.resolve("../app/src/main/res")
    val out = layout.buildDirectory.dir("generatedR")
    inputs.dir(res)
    inputs.file(rootDir.resolve("../app/build.gradle.kts"))
    outputs.dir(out)
    doLast {
        val ids = sortedMapOf<String, MutableSet<String>>()
        fun add(type: String, name: String) = ids.getOrPut(type) { sortedSetOf() }.add(name.replace('.', '_'))
        res.listFiles()!!.filter { it.isDirectory }.forEach { dir ->
            val type = dir.name.substringBefore('-')
            dir.listFiles()!!.forEach { file ->
                if (type != "values") {
                    add(type, file.nameWithoutExtension)
                } else {
                    Regex("<(string|plurals|color|string-array|integer|bool|dimen|style)\\s[^>]*?name=\"([^\"]+)\"")
                        .findAll(file.readText())
                        .forEach { add(if (it.groupValues[1] == "string-array") "array" else it.groupValues[1], it.groupValues[2]) }
                }
            }
        }
        var next = 0
        val body = ids.entries.joinToString("") { (type, names) ->
            "    object $type {\n" + names.joinToString("") { "        const val $it = ${++next}\n" } + "    }\n"
        }
        val file = out.get().file("dev/lelonio/square/R.kt").asFile
        file.parentFile.mkdirs()
        file.writeText("package dev.lelonio.square\n\nobject R {\n$body}\n")
        // What Android's build writes from the app's own build file.
        val android = rootDir.resolve("../app/build.gradle.kts").readText()
        fun value(key: String) = Regex("$key\\s*=\\s*\"?([\\w.]+)").find(android)!!.groupValues[1]
        file.resolveSibling("BuildConfig.kt").writeText(
            "package dev.lelonio.square\n\nobject BuildConfig {\n" +
                "    const val VERSION_NAME = \"${value("versionName")}\"\n" +
                "    const val VERSION_CODE = ${value("versionCode")}\n" +
                "    const val BUILD_TYPE = \"release\"\n" +
                "    const val DEBUG = false\n    const val VERBOSE_LOG = false\n    const val GLASS_FLAGS = false\n}\n",
        )
        // The ids again, for looking a string up by one at run time.
        var id = 0
        out.get().file("resources/resource-ids.txt").asFile.apply { parentFile.mkdirs() }
            .writeText(ids.entries.joinToString("") { (type, names) -> names.joinToString("") { "${++id} $type $it\n" } })
    }
}

kotlin.sourceSets.main {
    kotlin.srcDir(portScreens)
    if (fullPort) {
        kotlin.srcDir(generateR)
        kotlin.srcDir("src/full/kotlin")
    } else {
        kotlin.srcDir("src/mini/kotlin")
    }
}

// Android's media library is plain Java inside: its classes run here as they are,
// with the few android.* classes they call supplied under src/main.
val androidLibraries: Configuration by configurations.creating { isTransitive = false }

val unpackAndroidLibraries by tasks.registering(Sync::class) {
    from({ androidLibraries.map { aar -> zipTree(aar).matching { include("classes.jar") } } })
    rename { "media3-common.jar" }
    into(layout.buildDirectory.dir("androidLibraries"))
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.json:json:20240303")
    implementation("net.java.dev.jna:jna-platform:5.17.0")
    implementation("com.adamglin:phosphor-icon:1.0.0")
    if (fullPort) {
        androidLibraries("androidx.media3:media3-common:1.11.1@aar")
        implementation(files(layout.buildDirectory.file("androidLibraries/media3-common.jar")).builtBy(unpackAndroidLibraries))
        implementation("com.google.guava:guava:33.4.8-jre")
        implementation("androidx.annotation:annotation:1.9.1")
        implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.9.6")
        implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.9.6")
        implementation("org.jetbrains.androidx.navigation:navigation-compose:2.9.1")
        implementation("sh.calvin.reorderable:reorderable:3.1.0")
        implementation("io.github.kyant0:shapes:1.2.0")
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.10.2")
        implementation("com.squareup.okhttp3:okhttp:4.12.0")
        implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
        implementation("com.squareup.retrofit2:retrofit:2.11.0")
        implementation("com.squareup.retrofit2:converter-kotlinx-serialization:2.11.0")
        implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.4")
        implementation("com.google.zxing:core:3.5.3")
        implementation("io.ktor:ktor-client-core:3.5.2")
        implementation("io.ktor:ktor-client-okhttp:3.5.2")
        implementation("io.ktor:ktor-client-content-negotiation:3.5.2")
        implementation("io.ktor:ktor-client-encoding:3.5.2")
        implementation("io.ktor:ktor-serialization-kotlinx-json:3.5.2")
        implementation("org.brotli:dec:0.1.2")
    }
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
if (fullPort) {
    sourceSets.main { resources.srcDir(generateR.map { it.outputs.files.singleFile.resolve("resources") }) }
    tasks.processResources {
        from(rootDir.resolve("../app/src/main/res/values/strings.xml"))
        rootDir.resolve("../app/src/main/res").listFiles().orEmpty()
            .filter { it.name.startsWith("values-") && it.resolve("strings.xml").exists() }
            .forEach { folder ->
                val language = folder.name.removePrefix("values-").removePrefix("b+").substringBefore('+')
                from(folder.resolve("strings.xml")) { rename { "strings-$language.xml" } }
            }
        from(rootDir.resolve("../app/src/main/res/drawable")) { into("drawable") }
        from(rootDir.resolve("../app/src/main/res/mipmap-xxxhdpi")) { into("mipmap") }
    }
}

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
