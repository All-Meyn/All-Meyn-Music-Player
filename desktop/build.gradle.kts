import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    // Same Kotlin as the Android app; Compose Multiplatform 1.13.0 supports it.
    kotlin("jvm") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("org.jetbrains.compose") version "1.13.0"
}

dependencies {
    // Direct coordinates (the plugin's compose.* aliases are deprecated since 1.10).
    implementation("org.jetbrains.compose.desktop:desktop-jvm-windows-x64:1.13.0")
    implementation("org.jetbrains.compose.material3:material3:1.12.0-alpha03") // not newer: Liquid Glass 1.0.0's slider calls a function that 1.13's Material3 removed (GlassControlsTest)
    // Liquid Glass (Apache-2.0), the same version as the Android app; its desktop JVM (Skia) variant.
    implementation("dev.shayxo.liquidglass:liquidglass:1.0.0")
    implementation("dev.shayxo.liquidglass:liquidglass-material3:1.0.0")
    testImplementation(kotlin("test"))
}

// The library model (Track, Album, Artist, folders, sorting, search) is the Android app's own pure
// Kotlin file, compiled here as well: both apps group, sort and search the library the same way.
val sharedSources = tasks.register<Sync>("sharedSources") {
    from("../app/src/main/java") { include("com/allmeyn/player/library/Models.kt", "com/allmeyn/player/dsp/OutputEngines.kt", "com/allmeyn/player/ui/OutputEngineCard.kt", "com/allmeyn/player/library/M3u.kt", "com/allmeyn/player/library/Lyrics.kt", "com/allmeyn/player/library/ApeTag.kt", "com/allmeyn/player/ui/LyricsView.kt", "com/allmeyn/player/dsp/DspParams.kt", "com/allmeyn/player/library/PlaylistOps.kt",
        "com/allmeyn/player/dsp/EqProfile.kt", "com/allmeyn/player/ui/HeadphoneEqEditor.kt",
        "com/allmeyn/player/dsp/ConvolutionEq.kt", "com/allmeyn/player/dsp/ConvolutionFiles.kt",
        "com/allmeyn/player/dsp/OpraPresets.kt", "com/allmeyn/player/ui/OpraPresetPicker.kt",
        "com/allmeyn/player/dsp/OutputEqs.kt", "com/allmeyn/player/ui/GlassFrost.kt",
        "com/allmeyn/player/ui/RestorationEngineButton.kt", "com/allmeyn/player/dsp/SongAnalysis.kt",
        "com/allmeyn/player/library/SettingsBackup.kt", "com/allmeyn/player/library/CueSheet.kt",
        "com/allmeyn/player/dsp/SongSettings.kt", "com/allmeyn/player/ui/SongSettingsCard.kt",
        "com/allmeyn/player/library/SongHistory.kt", "com/allmeyn/player/ui/FavoriteButton.kt",
        "com/allmeyn/player/playback/SleepTimer.kt", "com/allmeyn/player/ui/SleepTimerButton.kt",
        "com/allmeyn/player/ui/OpenSourceNotices.kt", "com/allmeyn/player/ui/OpenSourceLicences.kt") }
    into(layout.buildDirectory.dir("shared-src"))
}
kotlin.sourceSets.main { kotlin.srcDir(sharedSources) }

// The AM mark comes straight from the Android app's vector (one source of truth for the logo).
// The window/taskbar icon is the Play Store artwork.
tasks.processResources {
    from("../app/src/main/res/drawable/ic_brand_mark.xml")
    from("../app/src/main/res/drawable/ic_restoration_engine.xml")
    from("../branding/play-store-icon-512.png") { rename { "all-meyn-icon.png" } }
    // OPRA's headphone EQ presets and logo, the same files the Android app bundles.
    from("../app/src/main/assets/opra/presets.tsv.gz") { rename { "opra_presets.tsv.gz" } }
    from("../app/src/main/res/drawable-nodpi/opra_logo.png")
    // The repository's GPL-3.0 text, for Settings → Open-source licences.
    from("../LICENSE") { rename { "LICENSE.txt" } }
}

// The engine DLL is built by CI (desktop/native) into resources/windows-x64; tests that need it
// look there and are skipped when it's missing.
tasks.test {
    useJUnitPlatform()
    systemProperty("allmeyn.engineDir", layout.projectDirectory.dir("resources/windows-x64").asFile.absolutePath)
    systemProperty("allmeyn.assetsDir", layout.projectDirectory.dir("../app/src/androidTest/assets").asFile.absolutePath)
}

compose.desktop {
    application {
        mainClass = "com.allmeyn.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "All-Meyn Player"
            packageVersion = file("../version.txt").readText().trim()  // shared with Android
            description = "Your library. Your hardware. All yours."
            vendor = "All-Meyn"
            // Per-OS/arch files copied next to the app: resources/windows-x64/allmeyn_desktop.dll.
            appResourcesRootDir.set(layout.projectDirectory.dir("resources"))
            windows {
                iconFile.set(layout.projectDirectory.file("icons/all-meyn.ico"))
                menuGroup = "All-Meyn"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                // Fixed, so a newer installer upgrades the installed app instead of adding a second one.
                upgradeUuid = "6f1c7a52-3d0e-4b8a-9c41-2e7d5b9a0f13"
            }
        }
    }
}
