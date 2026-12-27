# All-Meyn Player for Windows

Compose Desktop app (Kotlin) with a native audio engine (`native/`, C++), sharing the Android
app's C/C++ audio code and logo. Built by `.github/workflows/desktop.yml`, which uploads the MSI
installer as the `all-meyn-player-windows` artifact.

## Build
Build locally (Linux, cross-compiling the engine; needs `g++-mingw-w64-x86-64-posix`, CMake, a JDK):

    scripts/build-ffmpeg-desktop.sh windows
    cmake -S desktop/native -B build/desktop-native -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_TOOLCHAIN_FILE=$PWD/desktop/native/cmake/mingw-w64.cmake -DJDK_INCLUDE=$JAVA_HOME/include
    cmake --build build/desktop-native
    cp build/desktop-native/allmeyn_desktop.dll desktop/resources/windows-x64/

Core tests on Linux: `scripts/build-ffmpeg-desktop.sh linux`, then
`cmake -S desktop/native -B build/desktop-tests -DALLMEYN_HOST_TESTS=ON && cmake --build build/desktop-tests && build/desktop-tests/desktop_core_test`.

Then on Windows: `gradlew -p desktop run` (or `test`, `packageMsi`).

## What's in it
- **Output:** WASAPI shared and exclusive (bit-perfect PCM, DoP) and ASIO (bit-perfect PCM, native DSD,
  each driver's control panel); gapless playback; DAC volume; a DAC screen for the outputs.
- **Library:** albums, artists, composers, genres, songs, folders, search, sorting, CUE sheets, lyrics,
  playlists (M3U import and export), favorites and history, and a queue that's remembered.
- **Sound:** the same Restoration Engine as on Android, with auto settings per song and settings for a song,
  album or output (see the [root README](../README.md#restoration-engine)); Headphone EQ (parametric, OPRA
  presets, convolution), with its own switch; crossfeed, low-volume listening, loudness boost per output, ReplayGain.
- **Windows:** mini player, sleep timer, media keys, the glass look with a light theme that follows Windows,
  settings export and import, and an MSI installer versioned from `version.txt`.

## Keyboard shortcuts
| Keys | |
|---|---|
| Space | Play / pause |
| Ctrl + → / ← | Next / previous song |
| Shift + → / ← | Forward / back 10 s |
| Ctrl + ↑ / ↓ | Volume up / down |
| Ctrl + M | Mute |
| Ctrl + S / Ctrl + R | Shuffle / repeat |
| Ctrl + F | Search |
| Esc | Back |

## Shared code
Kotlin shared with the Android app (engine settings, song analysis rules, EQs, playlists, lyrics, history,
library models and more) is copied in by the `sharedSources` task in `build.gradle.kts`. When you add a file
there, also add it to both path filters in `.github/workflows/desktop.yml`, or changes to it won't build the
Windows app.
