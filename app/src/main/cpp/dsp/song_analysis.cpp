#include "song_analysis.h"
#include "convolver.h"

#include <algorithm>
#include <cmath>
#include <memory>
#include <vector>

namespace allmeyn::dsp {

namespace {
constexpr double kMinCliffHz = 11000.0, kMaxCliffHz = 24500.0;  // where a cliff means something
constexpr int kBlock = 4096;

/** 2nd-order Butterworth section (RBJ); two in a row = 4th order. */
struct Biquad {
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
    void setup(bool high, double hz, double sr) {
        const double w = 2.0 * 3.14159265358979323846 * std::min(hz, 0.45 * sr) / sr;
        const double c = std::cos(w), alpha = std::sin(w) / (2.0 * 0.7071067811865476), a0 = 1 + alpha;
        if (high) { b0 = (1 + c) / 2 / a0; b1 = -(1 + c) / a0; } else { b0 = (1 - c) / 2 / a0; b1 = (1 - c) / a0; }
        b2 = b0;
        a1 = -2 * c / a0;
        a2 = (1 - alpha) / a0;
    }
    double run(double x) {
        const double y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return y;
    }
};

/** A band between two 4th-order Butterworth edges (0 = none), and its power. */
struct Band {
    Biquad f[4];
    int n = 0;
    double power = 0;
    void setup(double lowHz, double highHz, double sr) {
        if (lowHz > 0) { f[n++].setup(true, lowHz, sr); f[n++].setup(true, lowHz, sr); }
        if (highHz > 0 && highHz < 0.45 * sr) { f[n++].setup(false, highHz, sr); f[n++].setup(false, highHz, sr); }
    }
    double run(double x) {
        for (int i = 0; i < n; i++) x = f[i].run(x);
        return x;
    }
};

constexpr double kSkipSeconds = 3.0;  // the start, left out (the tuning measured the same way)
constexpr float kHistLowDb = -80.0f, kHistStepDb = 0.1f;
constexpr int kHistBins = 900;  // -80 .. +10 dB

/**
 * The median time between a song's hits, from its 10 ms levels: a jump of 4 dB over the 50 ms before,
 * within 25 dB of the loudest, 100 ms apart at least. 0 with fewer than 8 (nothing to go by).
 */
float hitGap(const std::vector<float>& level) {
    if (level.empty()) return 0;
    const float top = *std::max_element(level.begin(), level.end());
    std::vector<int> gaps;
    int last = -1;
    for (int i = 5; i < (int) level.size(); i++) {
        float before = 0;
        for (int k = 1; k <= 5; k++) before += level[(size_t) (i - k)] / 5.0f;
        if (level[(size_t) i] <= before + 4.0f || level[(size_t) i] <= top - 25.0f || (last >= 0 && i - last < 10)) continue;
        if (last >= 0) gaps.push_back(i - last);
        last = i;
    }
    if (gaps.size() < 7) return 0;
    std::nth_element(gaps.begin(), gaps.begin() + (long) (gaps.size() / 2), gaps.end());
    return 10.0f * (float) gaps[gaps.size() / 2];
}

float histPercentile(const std::vector<long>& h, double q) {
    long total = 0;
    for (long c : h) total += c;
    if (total < 2) return 0.0f;
    const long want = (long) std::lround(q * (double) (total - 1));
    long seen = 0;
    for (int i = 0; i < (int) h.size(); i++) {
        seen += h[(size_t) i];
        if (seen > want) return kHistLowDb + kHistStepDb * (float) i;
    }
    return kHistLowDb + kHistStepDb * (float) (h.size() - 1);
}

double percentile(std::vector<double> v, double q) {
    const size_t k = (size_t) std::lround(q * (double) (v.size() - 1));
    std::nth_element(v.begin(), v.begin() + (long) k, v.end());
    return v[k];
}

/** One side (input or output) of what playThrough measures, on the mono (mid) signal. */
struct Side {
    Band sub, body, presence, top, hi;
    double total = 0;
    std::vector<long> hiHist = std::vector<long>(kHistBins, 0);  // 10 ms levels above 2 kHz
    double hiPower = 0, power = 0;
    std::vector<float> levels;  // 10 ms levels, dB
    long hiCount = 0, hiFrames = 1;
    std::vector<double> loud;  // 400 ms levels every 100 ms
    std::vector<double> ring;  // 100 ms powers (4 = 400 ms)
    double hopPower = 0;
    long hopCount = 0, hopFrames = 1;
    void setup(double sr) {
        sub.setup(20, 60, sr);
        body.setup(60, 150, sr);
        presence.setup(2500, 6000, sr);
        top.setup(12000, 0, sr);
        hi.setup(2000, 0, sr);
        hiFrames = std::max(1L, std::lround(sr * 0.01));
        hopFrames = std::max(1L, std::lround(sr * 0.1));
    }
    void add(double x, bool count) {
        const double s = sub.run(x), y = body.run(x), p = presence.run(x), t = top.run(x), h = hi.run(x);
        if (!count) return;
        sub.power += s * s;
        body.power += y * y;
        presence.power += p * p;
        top.power += t * t;
        total += x * x;
        hiPower += h * h;
        power += x * x;
        if (++hiCount == hiFrames) {
            const double db = 10.0 * std::log10(hiPower / (double) hiFrames + 1e-20);
            if (db > kHistLowDb) hiHist[(size_t) std::min(kHistBins - 1, (int) ((db - kHistLowDb) / kHistStepDb))]++;
            levels.push_back((float) (10.0 * std::log10(power / (double) hiFrames + 1e-20)));
            hiPower = 0;
            power = 0;
            hiCount = 0;
        }
        hopPower += x * x;
        if (++hopCount == hopFrames) {
            ring.push_back(hopPower / (double) hopFrames);
            if (ring.size() >= 4) {
                const size_t n = ring.size();
                loud.push_back(10.0 * std::log10((ring[n - 1] + ring[n - 2] + ring[n - 3] + ring[n - 4]) / 4.0 + 1e-20));
            }
            hopPower = 0;
            hopCount = 0;
        }
    }
    float spikiness() const { return histPercentile(hiHist, 0.97) - histPercentile(hiHist, 0.50); }
    float lra() const {
        std::vector<double> g;
        for (double d : loud) if (d > -70.0) g.push_back(d);
        if (g.size() < 2) return 0.0f;
        double mean = 0;
        for (double d : g) mean += d;
        mean /= (double) g.size();
        std::vector<double> gated;
        for (double d : g) if (d > mean - 20.0) gated.push_back(d);
        if (gated.size() < 2) return 0.0f;
        return (float) (percentile(gated, 0.95) - percentile(gated, 0.10));
    }
};
}  // namespace

float spectralCliffHz(const std::vector<double>& power, double sampleRate) {
    const int bins = (int) power.size();  // 0 .. Nyquist
    if (bins < 64 || sampleRate <= 0) return 0;
    const double hzPerBin = sampleRate / 2.0 / (bins - 1);
    auto dbAt = [&](double lo, double hi) {  // mean power (dB) over [lo, hi) Hz
        const int a = std::max(1, (int) (lo / hzPerBin)), b = std::min(bins - 1, (int) (hi / hzPerBin));
        if (b <= a) return -300.0;
        double s = 0;
        for (int i = a; i < b; i++) s += power[i];
        return 10.0 * std::log10(s / (b - a) + 1e-30);
    };
    if (dbAt(2000, 8000) < -250) return 0;  // silence
    const double top = sampleRate / 2.0 * 0.98, step = 250.0;
    // The highest point where the spectrum drops 30 dB within ~1 kHz and never comes back (a
    // filter's brickwall; whatever is left above is a flat floor: dither, noise). Only where
    // upsampling (20-24 kHz) and lossy encoders (11-20 kHz) put one.
    for (double f = std::min(top - 1000.0, kMaxCliffHz); f >= kMinCliffHz; f -= step) {
        const double below = dbAt(f - 1000.0, f - 250.0);
        const double above = dbAt(f, f + 1000.0);
        if (below - above < 30.0) continue;
        double highest = -300.0;
        for (double g = f; g < top; g += step) highest = std::max(highest, dbAt(g, g + step));
        if (highest <= below - 25.0) {
            // The cliff itself: the top of the last 250 Hz band still near the level below it.
            for (double g = f - step; g >= f - 1500.0; g -= step)
                if (dbAt(g, g + step) > below - 15.0) return (float) (g + step);
            return (float) f;
        }
    }
    return 0;
}

void IntegratedLoudness::setup(double sampleRate, int channels) {
    double sc[5], hc[5];
    kWeightingCoeffs(sampleRate, sc, hc);
    shelf_ = Stage{sc[0], sc[1], sc[2], sc[3], sc[4], {}, {}};
    hp_ = Stage{hc[0], hc[1], hc[2], hc[3], hc[4], {}, {}};
    channels_ = std::min(channels, kMaxChannels);
    hop_ = std::max<long>(1, std::lround(sampleRate * 0.1));
    inHop_ = 0;
    hopSum_ = 0;
    hops_.clear();
}

void IntegratedLoudness::frame(const float* x) {
    auto run = [](Stage& f, int c, double v) {
        const double y = f.b0 * v + f.z1[c];
        f.z1[c] = f.b1 * v - f.a1 * y + f.z2[c];
        f.z2[c] = f.b2 * v - f.a2 * y;
        return y;
    };
    for (int c = 0; c < channels_; c++) {
        const double y = run(hp_, c, run(shelf_, c, x[c]));
        hopSum_ += y * y;
    }
    if (++inHop_ == hop_) {
        hops_.push_back(hopSum_ / (double) hop_);
        hopSum_ = 0;
        inHop_ = 0;
    }
}

float IntegratedLoudness::lufs() const {
    if (hops_.size() < 4) return -200.0f;
    std::vector<double> blocks;
    blocks.reserve(hops_.size() - 3);
    for (size_t i = 3; i < hops_.size(); i++) blocks.push_back((hops_[i - 3] + hops_[i - 2] + hops_[i - 1] + hops_[i]) / 4.0);
    auto loud = [](double ms) { return -0.691 + 10.0 * std::log10(ms); };
    auto gatedMean = [&](double gate) {
        double sum = 0;
        long n = 0;
        for (double b : blocks) if (b > 0 && loud(b) > gate) { sum += b; n++; }
        return n > 0 ? sum / (double) n : 0.0;
    };
    const double abs = gatedMean(-70.0);
    if (abs <= 0) return -200.0f;
    const double rel = gatedMean(loud(abs) - 10.0);
    return rel > 0 ? (float) loud(rel) : -200.0f;
}

SongMeasure measureSong(SongReader& reader, double sampleRate, int channels, float gainDb,
                        const volatile bool* stop) {
    SongMeasure m;
    if (channels < 1 || channels > kMaxChannels || sampleRate <= 0 || !reader.rewind()) return m;
    const float gain = std::pow(10.0f, gainDb / 20.0f);
    DynamicsMeter meter;
    meter.setup(sampleRate);
    Declipper declip;
    declip.setup(sampleRate, channels);
    declip.setRepair(false);  // only counted: rebuilding each clip (a sparse solve) is the slow part
    std::vector<float> buf((size_t) kBlock * channels);
    long frames = 0, clips = 0;
    // True resolution: which of the 24 bits the samples use, and the long-term spectrum (one 4096-point
    // FFT of the mid signal every ~0.25 s).
    constexpr int kFft = 4096;
    Fft fft(kFft);
    std::vector<cfloat> spec(kFft);
    std::vector<float> win(kFft), mid(kFft);
    for (int i = 0; i < kFft; i++) win[i] = 0.5f - 0.5f * std::cos(2.0f * 3.14159265f * i / kFft);
    std::vector<double> power(kFft / 2 + 1, 0.0);
    const long fftEvery = std::max<long>(kFft, std::lround(sampleRate * 0.25));
    long sinceFft = 0;
    int midFill = 0;
    IntegratedLoudness loudness;
    loudness.setup(sampleRate, channels);
    uint32_t lowBits = 0;  // OR of the low 8 bits of every 24-bit sample
    bool finer = false;    // a sample between the 24-bit steps (32-bit or float source)
    float peak = 0;
    for (;;) {
        if (stop && *stop) return m;
        const int n = reader.read(buf.data(), kBlock);
        if (n < 0) return m;
        if (n == 0) break;
        for (int i = 0; i < n; i++) {
            float x[kMaxChannels] = {};
            const float* f = buf.data() + (size_t) i * channels;
            float sum = 0;
            for (int c = 0; c < channels; c++) {
                const double s24 = (double) f[c] * 8388608.0;
                const double r = std::nearbyint(s24);
                if (r != s24) finer = true;
                else lowBits |= (uint32_t) ((int64_t) r) & 0xFFu;
                sum += f[c];
                peak = std::max(peak, std::fabs(f[c]));
                x[c] = f[c] * gain;
                declip.process(c, x[c]);
            }
            declip.endFrame();
            loudness.frame(f);
            if (midFill < kFft && sinceFft >= fftEvery - kFft) mid[midFill++] = sum / (float) channels;
            if (++sinceFft >= fftEvery) {
                sinceFft = 0;
                if (midFill == kFft) {
                    for (int k = 0; k < kFft; k++) spec[k] = cfloat(mid[k] * win[k], 0.0f);
                    fft.transform(spec.data(), false);
                    for (int k = 0; k <= kFft / 2; k++) power[k] += (double) std::norm(spec[k]);
                }
                midFill = 0;
            }
            if (!m.hasOpening) {
                meter.frame(x, channels);
                if (meter.readings() >= kOpeningReadings) {
                    m.opening = meter.learned();
                    m.hasOpening = true;
                }
            }
        }
        frames += n;
        clips += declip.takeDetected();
    }
    // A short song: what it heard, if it heard a few seconds of music.
    if (!m.hasOpening && meter.readings() >= 30) {
        m.opening = meter.learned();
        m.hasOpening = true;
    }
    m.bitsUsed = finer ? 32 : (lowBits == 0 ? 16 : 24);
    m.cliffHz = spectralCliffHz(power, sampleRate);
    m.peakDb = peak > 0 ? 20.0f * std::log10(peak) : -200.0f;
    m.loudnessLufs = loudness.lufs();
    m.seconds = (double) frames / sampleRate;
    m.clipsPerSecond = m.seconds > 0 ? (float) ((double) clips / channels / m.seconds) : 0.0f;
    m.ok = true;
    return m;
}

SongEffects playThrough(SongReader& reader, double sampleRate, int channels, const Params& p,
                        float inputGain, const DynamicsMeter::Start* opening, const volatile bool* stop,
                        double fromSeconds, double seconds, bool withBass) {
    SongEffects e;
    if (channels < 1 || channels > kMaxChannels || sampleRate <= 0 || !reader.rewind()) return e;
    // A section only: decoded up to its start (cheap) and played from there.
    const long from = std::lround(std::max(0.0, fromSeconds) * sampleRate);
    const long last = seconds > 0 ? from + std::lround(seconds * sampleRate) : -1;
    Chain chain(sampleRate, channels);
    Params q = p;
    q.limiterOn = true;
    q.compare = false;
    chain.setParams(q);
    chain.seedSong(opening, 1.0f);
    // What Bass Restoration alone does to the bass body: its own chain, with the same Pre-gain.
    std::unique_ptr<Chain> bassChain;
    std::vector<float> bassBuf;
    Band bassBody;
    double bassTotal = 0;
    if (withBass) {
        Params b;
        b.preGainDb = p.preGainDb;
        b.limiterOn = true;
        b.bassOn = true;
        b.bassPercent = kBassProbePercent;
        bassChain = std::make_unique<Chain>(sampleRate, channels);
        bassChain->setParams(b);
        bassChain->seedSong(opening, 1.0f);
        bassBuf.resize((size_t) kBlock * channels);
        bassBody.setup(60, 150, sampleRate);
    }
    Side in, out;
    in.setup(sampleRate);
    out.setup(sampleRate);
    std::vector<float> buf((size_t) kBlock * channels), orig((size_t) kBlock * channels);
    for (long skipped = 0; skipped < from;) {
        if (stop && *stop) return e;
        const int n = reader.read(buf.data(), (int) std::min<long>(kBlock, from - skipped));
        if (n < 0) return e;
        if (n == 0) break;
        skipped += n;
    }
    const long skip = std::lround(kSkipSeconds * sampleRate);
    float deepest = 0;
    double restoreSum = 0;
    long frames = 0, blocks = 0;
    for (;;) {
        if (stop && *stop) return e;
        const int want = last >= 0 ? (int) std::min<long>(kBlock, last - from - frames) : kBlock;
        if (want <= 0) break;
        const int n = reader.read(buf.data(), want);
        if (n < 0) return e;
        if (n == 0) break;
        if (inputGain != 1.0f) for (size_t i = 0; i < (size_t) n * channels; i++) buf[i] *= inputGain;
        std::copy(buf.begin(), buf.begin() + (long) n * channels, orig.begin());
        chain.process(buf.data(), n);
        if (bassChain) {
            std::copy(orig.begin(), orig.begin() + (long) n * channels, bassBuf.begin());
            bassChain->process(bassBuf.data(), n);
            for (int i = 0; i < n; i++) {
                double x = 0;
                for (int c = 0; c < channels; c++) x += bassBuf[(size_t) i * channels + c];
                x /= channels;
                const double y = bassBody.run(x);
                if (frames + i < skip) continue;
                bassBody.power += y * y;
                bassTotal += x * x;
            }
        }
        const auto& m = chain.meters();
        deepest = std::min(deepest, m.limiterDb);
        restoreSum += m.restoreAmount;
        blocks++;
        for (int i = 0; i < n; i++) {
            double a = 0, b = 0;
            for (int c = 0; c < channels; c++) { a += orig[(size_t) i * channels + c]; b += buf[(size_t) i * channels + c]; }
            const bool count = frames + i >= skip;
            in.add(a / channels, count);
            out.add(b / channels, count);
        }
        frames += n;
    }
    e.holdDb = deepest;
    e.restore = blocks > 0 ? (float) (restoreSum / (double) blocks) : 1.0f;
    if (in.total > 0 && out.total > 0) {
        const double level = 10.0 * std::log10(out.total / in.total);
        auto change = [&](const Band& a, const Band& b) {
            return (float) (10.0 * std::log10((b.power + 1e-30) / (a.power + 1e-30)) - level);
        };
        e.levelDb = (float) level - p.preGainDb;
        e.hitGapMs = hitGap(in.levels);
        e.subDb = change(in.sub, out.sub);
        e.presenceDb = change(in.presence, out.presence);
        e.topDb = change(in.top, out.top);
        e.hiDb = out.spikiness() - in.spikiness();
        e.lraDb = out.lra() - in.lra();
        if (bassChain && bassTotal > 0) {
            e.bassBodyDb = (float) (10.0 * std::log10((bassBody.power + 1e-30) / (in.body.power + 1e-30)) - 10.0 * std::log10(bassTotal / in.total));
        }
    }
    e.ok = true;
    return e;
}

float limiterHoldFor(SongReader& reader, double sampleRate, int channels, const Params& p,
                     float inputGain, const DynamicsMeter::Start* opening, const volatile bool* stop) {
    const SongEffects e = playThrough(reader, sampleRate, channels, p, inputGain, opening, stop);
    return e.ok ? e.holdDb : 1.0f;
}

}  // namespace allmeyn::dsp
