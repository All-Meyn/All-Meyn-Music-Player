<p align="center">
  <img src="branding/play-store-icon-512.png" width="128" alt="All-Meyn logo">
</p>

<h1 align="center">All-Meyn Player</h1>

<p align="center">
  A bit-perfect music player for Android and Windows, built for USB DACs and native DSD,<br>
  with a Restoration Engine, headphone EQ, and a plugin tap on every decoded buffer.
</p>

<p align="center">
  <a href="https://github.com/All-Meyn/All-Meyn-Music-Player/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/All-Meyn/All-Meyn-Music-Player?color=e8a36a"></a>
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3ddc84">
  <img alt="Windows 10/11" src="https://img.shields.io/badge/Windows-10%20%7C%2011-0078d4">
</p>

<p align="center">
  <img src="docs/screenshots/windows-albums-dark.png" width="820" alt="All-Meyn Player for Windows: album library with the player bar">
</p>

## Download
Get the latest **Android APK** and **Windows installer (MSI)** from
[Releases](https://github.com/All-Meyn/All-Meyn-Music-Player/releases/latest). Each release lists
SHA-256 checksums in `SHA256SUMS.txt`, and the [release notes](docs/release-notes) say what's new.

- **Android 8.0 or later:** open the APK on the phone and allow your browser or file app to install it.
- **Windows 10 or 11 (64-bit):** run the MSI.
- **Updating:** install the new version over the old one; your library, playlists and settings stay.
  A test build from the Actions tab has a different signature, so export your settings and uninstall it first.

## Getting started
1. **Add your music:** choose your music folder (Settings → Music folders → *Add folder*). The app scans it and finds the covers, tags and lyrics.
2. **Using a USB DAC?** Open the **DAC** screen. On Android, switch on the bit-perfect USB driver; on Windows, choose WASAPI exclusive or ASIO.
3. **Turn on the Restoration Engine** with the RE button next to the play controls. Each song gets its own settings once it has been analysed; until then it plays with your sliders.
4. **Using headphones?** Find your model on the **Headphone EQ** screen.
5. **Moving to another device:** Settings → Backup → *Export settings*, then import the file there. Songs are matched by their tags, so add your music first.

## Features
**Playback**
- Lossless and high-res: FLAC, ALAC, WAV/AIFF, APE, WavPack, plus MP3, AAC, Opus and Vorbis.
- DSD (DSF/DFF, DSD64–DSD512): native DSD or DoP to a DSD-capable DAC, otherwise high-rate PCM.
- **Android:** All-Meyn's own USB audio driver bypasses Android's mixer for bit-perfect output (native DSD up to DSD512, DoP up to DSD256). Without it, it uses Android 14+'s bit-perfect mixer where the DAC supports it.
- **Windows:** WASAPI exclusive (bit-perfect at the song's own rate), WASAPI shared, and ASIO (including native DSD and each driver's control panel).
- Gapless playback, shuffle and repeat, a queue that's remembered, and a sleep timer.
- ReplayGain (track or album). Files without tags get theirs from their measured loudness.
- **Android:** Android Auto, a home-screen widget, and the Bluetooth codec and bit rate on Now playing.

**Library**
- Albums, artists, composers, genres, songs and folders, sorted by title, artist, year or date added. CUE sheets are supported.
- Playlists, with M3U import and export; favorites; Recently added, Recently played and Most played fill themselves.
- **Lyrics**, offline: from `.lrc` files or the songs' own tags. Timed lyrics follow the song.
- Work and Movement headings for classical music.
- Now playing says whether a file is really high-res, or upsampled, padded or made from a lossy file.
- Settings, EQs, playlists, favorites, history and the settings saved for songs, albums and outputs export to one file that both apps read.

**Sound**
- **Restoration Engine** <img src="docs/restoration-engine-icon.png" height="16" alt="RE">: brings back vocal detail, air, bass and punch that mastering and lossy encoding took out ([what it does](#restoration-engine)). Tap the RE button next to the play controls to turn it on or off; hold it for a second for its settings.
- **Headphone EQ** (its own screen and switch, with or without the Restoration Engine): a parametric EQ that imports AutoEq / EqualizerAPO files, plus a convolution EQ for impulse responses (WAV) and GraphicEQ.
- About 12,600 built-in headphone presets from [OPRA](https://github.com/opra-project/OPRA) (search your model and tap).
- **Crossfeed** for headphones, and **low-volume listening**: the bass keeps its balance as you turn down.
- **Loudness boost** for each output, for Bluetooth headphones that don't play loud enough.
- Each output (USB DAC, Bluetooth, ASIO driver…) remembers its own EQ and, if you like, its own Restoration Engine settings.
- Dither when processed music goes to a 16- or 24-bit DAC.
- **DAC** screen: the output, the bit-perfect USB driver or WASAPI exclusive / ASIO, DSD mode, DAC volume and diagnostics.

**Look**
- Glass interface, with the playing song's blurred cover behind it and adjustable glass frosting.
- On Windows, a light theme that follows Windows' setting, media keys, drag-to-reorder and a mini player.

## Restoration Engine
<img src="docs/restoration-engine-icon.png" height="56" alt="Restoration Engine mark">

Many recordings lose something before they reach you: loudness-war mastering clips the peaks, squashes the dynamics and dulls the attacks, and MP3/AAC encoding cuts off the treble. The Restoration Engine is a chain of seven stages that puts some of it back. It's All-Meyn's own DSP, built from the Tetra-Expand plugin, and it runs in this fixed order:

It starts with **Pre-gain** (−8 dB by default), which turns the music down so the stages after it have room to restore peaks and punch without overdriving.

1. **De-clipper** (off by default; *Auto* uses it only in songs that need it): finds peaks that mastering clipped flat and rebuilds them from the frequencies of the music around them (a sparse reconstruction, the approach behind real-time studio de-clippers), before anything else processes the music. It works on hard clipping in lossless files (MP3/AAC smear the clipped tops, so it finds little there).
2. **Vocal & Detail Restoration:** works on the centre of the mix, where voices sit. *Presence* sharpens consonants and attacks, *Detail* lifts quiet passages a little, and *Air* adds sparkle above 9 kHz. On MP3/AAC it detects where the encoder cut the treble off and fills in above that point.
3. **Bass Restoration** (auto settings switch it on for songs that need it): gives low notes back their weight and movement, below 150 Hz.
4. **Impact Restoration:** brings back the punch of drum hits and other attacks that limiting flattened (up to +12 dB, only on the attack).
5. **Compressor / Expander:** expands squashed dynamics or, if you prefer, evens them out, in four frequency bands.
6. **Deep Bass** (off by default): for songs whose lowest octave is missing or weak. It makes a clean tone an octave below the upper bass (23–52 Hz) that follows each note, and adds only as much as the song lacks. This is new bass, not the original's.
7. **Harshness Control** (off by default): turns down only the moments that stick out, such as sharp “s” sounds in a voice, and leaves the rest of the treble alone. It comes last, so it also softens what the other stages sharpen.

**Auto settings per song** (on by default): All-Meyn analyses your songs and gives each one its own amounts, so a squashed master gets more restoring than a dynamic recording. The sliders show what the song playing gets; dragging one shifts every song. The phone analyses the library while it's plugged in; the PC does it while the app is open. You can also save your own settings for a song or an album.

**Hear what it does:** compare with the original at the same loudness, or play only what the engine changes.

Each stage has its own switch and settings, with live meters. The Headphone EQ comes after them with its own switch, then Volume and a **true-peak limiter** that keeps the output, including the peaks between samples, at or below −1 dBTP, so rebuilt peaks and EQ boosts never clip your DAC. At a loud peak it turns the song down just enough and holds that level to the end of the song, so the volume never pumps; until it has to, it leaves the audio alone. (With the loudness boost on, it lets go again after each peak instead.)

**The RE button** <img src="docs/restoration-engine-icon.png" height="16" alt="RE"> is on the mini player and Now playing (Android) and on the player bar (Windows): tap it to turn the engine on or off (copper means on), hold it for a second to open its settings. With the engine and the EQs off, the audio is untouched and bit-perfect; while they're on, the audio is processed, so it isn't.

## Screenshots
Taken with earlier versions: the Restoration Engine, Headphone EQ and Settings screens have changed since (the Restoration Engine was called “DSP”).

### Windows
| Album | Now playing |
|---|---|
| <img src="docs/screenshots/windows-album.png" alt="Album page"> | <img src="docs/screenshots/windows-now-playing.png" alt="Now playing with source and output details"> |
| **Restoration Engine** | **Light theme** |
| <img src="docs/screenshots/windows-dsp.png" alt="Restoration Engine"> | <img src="docs/screenshots/windows-albums-light.png" alt="Album library in the light theme"> |

### Android
| Albums | Album | Songs |
|---|---|---|
| <img src="docs/screenshots/android-albums.jpg" alt="Album grid with the glass tab bar"> | <img src="docs/screenshots/android-album.jpg" alt="Album page with Play and Shuffle"> | <img src="docs/screenshots/android-songs.jpg" alt="Songs list"> |
| **Restoration Engine** | **Headphone EQ** | **Settings** |
| <img src="docs/screenshots/android-dsp.jpg" alt="Restoration Engine settings"> | <img src="docs/screenshots/android-headphone-eq.jpg" alt="Headphone EQ with OPRA presets and file import"> | <img src="docs/screenshots/android-settings.jpg" alt="Settings: music folders, playback, appearance"> |

## Writing a plugin (Android)
Every decoded buffer is handed to your plugins before it reaches the output, and before ReplayGain, the
Restoration Engine and the EQs. A plugin is code inside the app, so you build your own APK with it.

```kotlin
class MyPlugin : AudioCapturePlugin {
    override val name = "My plugin"
    override fun onConfigure(format: PcmFormat) { /* allocate ring buffer for this format */ }
    override fun onBuffer(buffer: ByteBuffer, presentationTimeUs: Long) {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        // copy buffer[position..limit) into your ring buffer; process on your own thread
    }
}
```
Register it in `AllMeynApp.onCreate()` with `PluginHost.register(MyPlugin())`.

`onBuffer` runs on the playback thread: no blocking, allocation or I/O. Audio arrives in the
decoder's native format (16-bit, 24-bit packed, 32-bit or float), before resampling. When
`format.isDop` or `format.isNativeDsd` is true, the buffer holds DSD bits for the DAC, not PCM: don't
process it as audio. `onFlush` (seek, new track) and `onRelease` are optional.
`plugin/LevelMeterPlugin.kt` is a working example.

## Format support
| Format | Files | Android | Windows |
|---|---|---|---|
| FLAC, ALAC, MP3, AAC | `.flac` `.alac` `.m4a` `.mp4` `.mp3` `.aac` | ✓ | ✓ |
| Vorbis, Opus | `.ogg` `.oga` `.opus` | ✓ | ✓ |
| WAV, AIFF | `.wav` `.aif` `.aiff` | ✓ | ✓ |
| Monkey's Audio, WavPack (16/24-bit and float) | `.ape` `.wv` | ✓ | ✓ |
| DSD64–DSD512 | `.dsf` `.dff` | ✓ | ✓ |
| AC-3, E-AC-3 | inside `.m4a` / `.mp4` | ✓ | – |

- **DSD** goes to a DSD-capable DAC untouched, as native DSD or DoP. Otherwise it becomes PCM: at 176.4 kHz
  (192 kHz for 48 kHz-based DSD) with the 40 kHz filter, or at half that rate with the 30 or 24 kHz filter
  (Settings → Playback → *DSD as PCM*).
- **Song analysis** (auto settings, measured ReplayGain, the quality line) covers all of these except
  Vorbis and Opus on Android.
- **Not supported yet:** WMA, Musepack, TAK, DST-compressed DFF.

## Privacy
All-Meyn has no account, ads or tracking. The Android app doesn't have the internet permission, so it can't
send anything; headphone presets and lyrics are read offline. Favorites and play history stay on your device
unless you export them (Android's own backup, if you use it, may include app data).

## Repository layout
| Path | What's there |
|---|---|
| `app/` | Android app: Kotlin + Jetpack Compose, AndroidX Media3, USB driver, DSP and decoders in C/C++ (`app/src/main/cpp`) |
| `desktop/` | Windows app: Kotlin + Compose Multiplatform, native engine `allmeyn_desktop.dll` (WASAPI, ASIO), MSI installer |
| `third_party/` | libusb, unmodified; the parts of PrismalAGSL the app uses |
| `native-tests/` | Host tests for the shared C/C++ (DSP, convolver, decoders) |
| `branding/` | Logo sources and the icon generator |
| `scripts/` | FFmpeg builds, OPRA preset converter |
| `docs/` | Release notes and screenshots |

## Build
CI builds both apps on every push (Actions tab; artifacts `all-meyn-player-debug` and the Windows
MSI) and runs the native host tests, JVM unit tests and emulator tests. Pushing a `v*` tag that
matches `version.txt` publishes a signed release.

**Android:** open in Android Studio, or `./gradlew assembleDebug`. First build
the minimal FFmpeg once (Linux/macOS, needs the NDK and `make`):

    scripts/build-ffmpeg.sh $ANDROID_HOME/ndk/27.0.12077973

Without it the app still builds, but APE and WavPack don't play, the other formats use Android's own
decoders, and songs other than DSD aren't analysed.

**Windows:** `./gradlew -p desktop packageMsi` (the native engine is cross-compiled with MinGW-w64;
see [desktop/README.md](desktop/README.md)).

## Credits and licenses
- Headphone EQ presets: [OPRA](https://github.com/opra-project/OPRA), data under
  [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/); each preset's creator is shown in the app.
- The glass look: [PrismalAGSL](https://github.com/styropyr0/PrismalAGSL) (MIT), by Saurav Sajeev.
- ASIO is a trademark and software of Steinberg Media Technologies GmbH.
- The app is GPL-3.0 (see [LICENSE](LICENSE)): the Restoration Engine is built from Tetra-Expand (GPL-3.0), and the Windows
  app uses Steinberg's ASIO SDK headers under the SDK's GPL-3.0 option.
- FFmpeg is built without `--enable-gpl`, so it is LGPL-2.1+; libusb is LGPL-2.1+.

Album covers in the screenshots belong to their respective owners.
