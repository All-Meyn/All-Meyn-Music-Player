#include "song_analysis.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace allmeyn::dsp {

namespace {
constexpr int kBlock = 4096;
}  // namespace

SongMeasure measureSong(SongReader& reader, double sampleRate, int channels, float gainDb,
                        const volatile bool* stop) {
    SongMeasure m;
    if (channels < 1 || channels > kMaxChannels || sampleRate <= 0 || !reader.rewind()) return m;
    const float gain = std::pow(10.0f, gainDb / 20.0f);
    DynamicsMeter meter;
    meter.setup(sampleRate);
    Declipper declip;
    declip.setup(sampleRate, channels);
    std::vector<float> buf((size_t) kBlock * channels);
    long frames = 0, clips = 0;
    for (;;) {
        if (stop && *stop) return m;
        const int n = reader.read(buf.data(), kBlock);
        if (n < 0) return m;
        if (n == 0) break;
        for (int i = 0; i < n; i++) {
            float x[kMaxChannels] = {};
            const float* f = buf.data() + (size_t) i * channels;
            for (int c = 0; c < channels; c++) {
                x[c] = f[c] * gain;
                declip.process(c, x[c]);
            }
            declip.endFrame();
            if (!m.hasOpening) {
                meter.frame(x, channels);
                if (meter.readings() >= kOpeningReadings) {
                    m.opening = meter.learned();
                    m.hasOpening = true;
                }
            }
        }
        frames += n;
        clips += declip.takeRepaired();
    }
    // A short song: what it heard, if it heard a few seconds of music.
    if (!m.hasOpening && meter.readings() >= 30) {
        m.opening = meter.learned();
        m.hasOpening = true;
    }
    m.seconds = (double) frames / sampleRate;
    m.clipsPerSecond = m.seconds > 0 ? (float) ((double) clips / channels / m.seconds) : 0.0f;
    m.ok = true;
    return m;
}

float limiterHoldFor(SongReader& reader, double sampleRate, int channels, const Params& p,
                     float inputGain, const DynamicsMeter::Start* opening, const volatile bool* stop) {
    if (channels < 1 || channels > kMaxChannels || sampleRate <= 0 || !reader.rewind()) return 1.0f;
    Chain chain(sampleRate, channels);
    Params q = p;
    q.limiterOn = true;
    q.compare = false;
    chain.setParams(q);
    chain.seedSong(opening, 1.0f);
    std::vector<float> buf((size_t) kBlock * channels);
    float deepest = 0;
    for (;;) {
        if (stop && *stop) return 1.0f;
        const int n = reader.read(buf.data(), kBlock);
        if (n < 0) return 1.0f;
        if (n == 0) break;
        if (inputGain != 1.0f) for (size_t i = 0; i < (size_t) n * channels; i++) buf[i] *= inputGain;
        chain.process(buf.data(), n);
        deepest = std::min(deepest, chain.meters().limiterDb);
    }
    return deepest;
}

}  // namespace allmeyn::dsp
