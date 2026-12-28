package com.allmeyn.player.ui

/**
 * What the app is built from, and under which licence: shown in Settings → Open-source licences
 * on both apps, above the GPL-3.0 text (the repository's LICENSE, bundled as LICENSE.txt).
 * Plain Kotlin, shared with the Windows app.
 */
object OpenSourceNotices {
    class Notice(val name: String, val licence: String, val detail: String, val url: String)

    /** The app's own licence, first. */
    val app = Notice(
        "All-Meyn Player", "GPL-3.0",
        "Free software: you may use, share and change it under the GNU General Public License version 3 (full text below). " +
            "The source code is at the address below.",
        "https://github.com/All-Meyn/All-Meyn-Music-Player",
    )

    /** Shown on both apps. */
    val shared = listOf(
        Notice("Tetra-Expand", "GPL-3.0", "The Restoration Engine's expander maths and constants are ported from it.", "https://github.com/All-Meyn/Tri-Expand"),
        Notice("FFmpeg", "LGPL-2.1 or later", "Audio decoding (APE, WavPack, and the formats the system can't play). Built without GPL parts.", "https://ffmpeg.org"),
        Notice("OPRA", "CC BY-SA 4.0 (data)", "Headphone EQ presets; each preset's creator is shown with it.", "https://github.com/opra-project/OPRA"),
        Notice("PrismalAGSL", "MIT, parts Apache-2.0", "The glass look, by Saurav Sajeev (Styropyr0). Changed: only the parts the app uses. Its licence is below.", "https://github.com/styropyr0/PrismalAGSL"),
    )

    /** PrismalAGSL's licence (third_party/prismal/LICENSE), which has to come with every copy. */
    const val PRISMAL_LICENCE = """MIT License

Copyright (c) 2026 Saurav Sajeev

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."""

    /** Android only. */
    val android = listOf(
        Notice("libusb", "LGPL-2.1 or later", "The bit-perfect USB DAC driver talks to the DAC through it.", "https://libusb.info"),
        Notice("AndroidX Media3 (ExoPlayer) and its FFmpeg decoder", "Apache-2.0", "Playback, the media session and notification.", "https://github.com/androidx/media"),
        Notice("Jetpack Compose and AndroidX", "Apache-2.0", "The interface and app framework.", "https://developer.android.com/jetpack"),
        Notice("Kotlin", "Apache-2.0", "The language and its standard library.", "https://kotlinlang.org"),
    )

    /** Windows only. */
    val windows = listOf(
        Notice(
            "Steinberg ASIO SDK", "GPL-3.0 (the SDK's GPL option)",
            "ASIO output. ASIO is a trademark and software of Steinberg Media Technologies GmbH.",
            "https://www.steinberg.net/developers/",
        ),
        Notice("Compose Multiplatform", "Apache-2.0", "The interface.", "https://github.com/JetBrains/compose-multiplatform"),
        Notice("Kotlin", "Apache-2.0", "The language and its standard library.", "https://kotlinlang.org"),
        Notice("Java runtime (OpenJDK)", "GPL-2.0 with the Classpath Exception", "Bundled with the app to run it.", "https://openjdk.org"),
    )

    /** Name of the bundled licence text (Android asset, Windows resource). */
    const val LICENCE_FILE = "LICENSE.txt"
}
