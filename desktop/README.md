# All-Meyn Player for Windows

Compose Desktop app (Kotlin) with a native audio engine (`native/`, C++), sharing the Android
app's C/C++ audio code and logo. Built by `.github/workflows/desktop.yml`, which uploads the MSI
installer as the `all-meyn-player-windows` artifact.

Build locally (Linux, cross-compiling the engine; needs `g++-mingw-w64-x86-64-posix`, CMake, a JDK):

    scripts/build-ffmpeg-desktop.sh windows
    cmake -S desktop/native -B build/desktop-native -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_TOOLCHAIN_FILE=$PWD/desktop/native/cmake/mingw-w64.cmake -DJDK_INCLUDE=$JAVA_HOME/include
    cmake --build build/desktop-native
    cp build/desktop-native/allmeyn_desktop.dll desktop/resources/windows-x64/

Core tests on Linux: `scripts/build-ffmpeg-desktop.sh linux`, then
`cmake -S desktop/native -B build/desktop-tests -DALLMEYN_HOST_TESTS=ON && cmake --build build/desktop-tests && build/desktop-tests/desktop_core_test`.

Then on Windows: `gradlew -p desktop run` (or `test`, `packageMsi`).

Kotlin shared with the Android app (DSP settings, headphone EQ, convolution EQ, OPRA presets,
EQ per output, glass styles, playlists, library models) is copied in by the `sharedSources` Gradle
task; CI's desktop path filter lists those files.

What's in it: WASAPI shared and exclusive (bit-perfect PCM, DoP) and ASIO (bit-perfect PCM, native
DSD, each driver's control panel); gapless playback; library, search, queue, playlists, shuffle and
repeat, ReplayGain; the Restoration Engine (the Android DSP chain: De-clipper, Vocal & Detail, Bass, Impact,
Compressor / Expander and a true-peak limiter, which bring back detail, air and dynamics lost in mastering and lossy encoding;
see the root README) with the RE button on the player bar, Headphone EQ (parametric + OPRA
presets, Convolution EQ, EQ per output; its own switch) and a DAC screen for the outputs; DAC volume; media keys and shortcuts; Liquid Glass with a light theme that
follows Windows; MSI installer, versioned from `version.txt` (see the root README for releases).
