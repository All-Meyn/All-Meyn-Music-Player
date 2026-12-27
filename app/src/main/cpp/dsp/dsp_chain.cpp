#include "dsp_chain.h"

#include <algorithm>
#include <cmath>

namespace allmeyn::dsp {

namespace {
// ---- Tetra-Expand constants (ExpanderConstants.h, EXPANDER_NUM_BANDS == 4) ----
constexpr float kCrossoverHz[kBands - 1] = {150.0f, 1000.0f, 6000.0f};
constexpr float kRmsSeconds[kBands] = {0.050f, 0.015f, 0.008f, 0.005f};
constexpr float kLevelAttackSeconds[kBands] = {0.030f, 0.020f, 0.012f, 0.008f};
// The treble band lets go slowly (0.5 s; was 0.15 s): with a fast release, expansion pushed the
// ringing tail of each cymbal down between hits, so the hits stood out more (+1.3 dB of treble
// attack on the user's songs) and cymbals sounded bright and spiky.
constexpr float kLevelReleaseSeconds[kBands] = {0.400f, 0.300f, 0.200f, 0.500f};
constexpr float kImpactFastReleaseSeconds[kBands] = {0.080f, 0.030f, 0.015f, 0.010f};
constexpr float kImpactSlowSeconds[kBands] = {0.150f, 0.100f, 0.060f, 0.040f};
constexpr float kImpactReleaseBandScale[kBands] = {1.5f, 1.15f, 0.85f, 0.6f};
// Each band's pivot follows that band's own average level in the song (Transition is an offset
// from it), so the processors change dynamics, not the tonal balance: with fixed dBFS pivots a
// song's naturally quieter treble sat below the pivot and was pushed down (up to 6 dB on dark or
// bass-heavy songs) while loud bass was lifted.
// The average rises almost at once when the music gets louder and falls over ~5 s when it gets
// quieter. So the pivot sits near the recent loud level: expansion deepens the quieter moments
// instead of lifting peaks above the original (no headroom needed). With a symmetric 5 s average,
// a band entering after a quiet intro was lifted up to +12 dB, and the held limiter then kept the
// whole song ~11 dB down (user's report: bass-heavy songs lose all dynamics).
constexpr double kPivotAverageSeconds = 5.0;
constexpr double kPivotRiseSeconds = 0.02;
constexpr double kPivotWarmSeconds = 0.5;  // fades in while the average is first learned
constexpr float kPivotSilenceDb = -70.0f;   // quieter than this doesn't move the average
constexpr float kBassCrossoverHz = 150.0f;   // Bass Restoration acts below 150 Hz (Tetra's LF band)
constexpr float kMaxBassExtraRatio = 0.5f;   // 100 % Bass = +0.5 on the ratio
constexpr float kMaxExpansionPercent = 50.0f;
constexpr float kMaxLowVolumeDb = 12.0f;
constexpr float kMaxBoostDb = 6.0f;
constexpr double kLowVolumeSeconds = 0.3;  // (it moves the whole level: glides)
constexpr float kMaxUpDb = 12.0f;
constexpr float kMaxDownDb = -40.0f;
constexpr float kMaxImpactDb = 12.0f;
constexpr float kImpactSensitivity = 0.5f;
// Impact's attack per band: a 0.5 ms (and instant-gain) attack reshaped bass waveforms within a
// cycle; slower in the low bands, as fast as before in the treble.
constexpr float kImpactAttackSeconds[kBands] = {0.010f, 0.004f, 0.001f, 0.0005f};
// Impact's share per band. Cymbals and hi-hats are nearly all "attack", so at full share the top
// bands were boosted almost all the time: +0.9 dB of treble on the user's songs at 30 % (+1.5 dB at
// 50 %). At these shares the treble stays as recorded with the same punch; the top band went from
// 0.4 to 0.2 when cymbals still sounded a little bright.
constexpr float kImpactBandAmount[kBands] = {1.0f, 1.0f, 0.7f, 0.2f};
constexpr float kImpactDeadbandDb = 2.0f;
constexpr double kSmoothingSeconds = 0.05;
constexpr double kPi = 3.14159265358979323846;
// De-clipper / true-peak limiter
constexpr double kDeclipMaxRunSeconds = 0.0015;  // longer flat runs are square waves or DC, not clips
constexpr float kDeclipMinLevel = 0.25f;         // -12 dBFS: clips are at the song's loudest
constexpr float kDeclipNear = 0.98855309f;       // -0.1 dB below the recent loudest level
constexpr float kDeclipSame = 1.0e-6f;           // "identical" samples (relative)
constexpr float kDeclipMaxLift = 2.0f;           // a rebuilt peak goes at most +6 dB over the clip
constexpr double kDeclipCeilingDbPerSecond = 0.5;
constexpr float kLimiterCeilingDb = -1.0f;       // dBTP
// The loudness boost's limiter: peaks let go within ~0.1 s, but a loud passage is held steadier (a cut
// that lasts comes back over ~1 s), so it doesn't pump.
constexpr double kBoostLookaheadSeconds = 0.005;
constexpr double kBoostPeakReleaseSeconds = 0.08;
constexpr double kBoostLevelAttackSeconds = 0.4;
constexpr double kBoostLevelReleaseSeconds = 1.0;
constexpr double kLimiterSongRecoverDbPerSecond = 60.0;  // back up at a new song: 6 dB in 100 ms
constexpr float kDetectorFloor = 1.0e-10f;
constexpr float kImpactEnvFloor = 1.0e-5f;
// ---- Vocal & Detail Restoration ----
constexpr double kVocalLowHz = 300.0, kVocalHighHz = 4500.0, kAirHz = 9000.0;
constexpr double kAttFastS = 0.001, kRelFastS = 0.015, kAttSlowS = 0.035, kRelSlowS = 0.120;
constexpr float kPresenceTransientGain = 4.5f;  // attack boost per unit of (fast - slow) envelope
constexpr float kDetailMaxLift = 0.45f;         // up to +45 % (~+3.2 dB) on a quiet vocal band
constexpr float kDetailFloor = 0.0005f, kDetailCeiling = 0.06f;  // band level where Detail acts
constexpr float kAirDrive = 2.5f, kAirMax = 0.6f;    // treble lift: (drive - 1) x max = +0.9 x band
constexpr float kHarmonicLevel = 0.3f;             // harmonics at 100 %: ~-10 dB below their source
constexpr double kHarmonicAttackS = 0.001, kHarmonicReleaseS = 0.05;
constexpr double kLosslessFillHz = 18000.0;        // lossless: no empty band; harmonics stay above this
constexpr double kButterQ1 = 0.5411961, kButterQ2 = 1.3065630;  // 4th-order Butterworth cascade
constexpr double kAirSlewSeconds = 0.05;       // Air's harmonic band glides to a new cutoff
constexpr double kMinHarmonicHz = 5000.0;      // lossy: harmonics from cutoff/2, but not below this
// ---- Cutoff detection ----
constexpr double kProbeLowHz = 10000.0, kProbeStepHz = 1000.0;
constexpr double kProbeWindowSeconds = 0.05, kProbeAverageSeconds = 3.0;
constexpr double kProbeMaxRate = 192000.0;     // above this, no detection (no lossy hi-res codecs)
constexpr double kLoudFloor = 1.0e-10;         // window counts if its 10 kHz power is above this
constexpr double kContentFloor = 1.0e-14;      // a probe below this holds no content
constexpr double kLossyCliffDb = 25.0, kLosslessCliffDb = 35.0;   // lossless needs a steeper cliff
constexpr double kLossyEvidenceS = 1.5, kLosslessEvidenceS = 5.0;  // ...and more music
constexpr int kCandidateRuns = 20;             // a changed result must hold ~1 s
constexpr float kFullRangeHz = 19000.0f;

inline float powerToDb(float p) { return 10.0f * std::log10(p); }
inline float amplitudeToDb(float a) { return 20.0f * std::log10(a); }
inline float dbToGain(float db) { return std::exp(db * 0.11512925464970229f); }
inline float clampf(float v, float lo, float hi) { return std::min(hi, std::max(lo, v)); }

float onePole(double seconds, double sr) { return (float) (1.0 - std::exp(-1.0 / (seconds * sr))); }
float onePoleHz(double hz, double sr) { return (float) (1.0 - std::exp(-2.0 * 3.14159265358979323846 * hz / sr)); }
float pole(double seconds, double sr) { return (float) std::exp(-1.0 / (seconds * sr)); }

inline void snap(float& v) { if (std::fabs(v) < 1.0e-15f) v = 0; }
}  // namespace

// ---- De-clipper ------------------------------------------------------------------------------

constexpr double kDeclipWindowSeconds = 0.0116;  // ~512 samples at 44.1 kHz
constexpr int kSpadeStep = 8, kSpadeSteps = 30;     // frequencies added per step, steps
// Solve budget per channel: 60 a second up to 96 kHz; a solve costs ~ its window, so fewer above
// (30 at 176.4 / 192 kHz). Host cost: a real clipped master (88.2 kHz) +0.8 % of a core, a song
// clipped 6 dB at 176.4 kHz +7.9 % before this cap.
constexpr float kDeclipSolvesPerSecond = 60.0f, kDeclipSolveBurst = 4.0f;
// Past this share of clipped samples in a window there's too little left to rebuild from (a
// sine clipped by 4 dB is ~43 % flat): the simple curve does better there.
constexpr float kDeclipMaxClippedShare = 0.2f;
// Very short clips (light clipping) get the simple curve: the sparse rebuild overshoots their tiny
// tops (on the user's songs at 1 dB of clipping it lost on 3 of 6 songs; at 3-6 dB it won on all).
constexpr double kSparseMinRunSeconds = 0.0002;

void Declipper::setup(double sampleRate, int channels) {
    (void) channels;
    maxRun = std::clamp((int) std::lround(sampleRate * kDeclipMaxRunSeconds), 8, 2048);
    window = 256;
    while (window < 8192 && window * 1.5 < sampleRate * kDeclipWindowSeconds) window *= 2;
    len = window + maxRun + 16;
    for (int c = 0; c < kMaxChannels; c++) {
        buf[c].assign((size_t) len, 0.0f);
        orig[c].assign((size_t) len, 0.0f);
        clip[c].assign((size_t) len, 0);
        runs[c].clear();
        runs[c].reserve(256);
    }
    ceilingDecay = (float) std::pow(10.0, -kDeclipCeilingDbPerSecond / 20.0 / sampleRate);
    tokenRate = (float) (kDeclipSolvesPerSecond * std::min(1.0, 1024.0 / window) / sampleRate);
    minSparseRun = std::max(3, (int) std::lround(sampleRate * kSparseMinRunSeconds));
    const int N = 2 * window;
    fft.setup(N);
    hann.resize((size_t) window);
    for (int i = 0; i < window; i++) hann[(size_t) i] = 0.5f - 0.5f * std::cos(2.0f * 3.14159265f * (float) i / (float) window);
    wx.assign((size_t) window, 0); wb.assign((size_t) window, 0); lo.assign((size_t) window, 0); hi.assign((size_t) window, 0);
    kind.assign((size_t) window, 0);
    spec.assign((size_t) N, 0); u.assign((size_t) N / 2 + 1, 0); z.assign((size_t) N / 2 + 1, 0); c.assign((size_t) N / 2 + 1, 0);
    mag.assign((size_t) N / 2 + 1, 0); sorted.assign((size_t) N / 2 + 1, 0);
    reset();
}

void Declipper::reset() {
    for (int c = 0; c < kMaxChannels; c++) {
        std::fill(buf[c].begin(), buf[c].end(), 0.0f);
        std::fill(orig[c].begin(), orig[c].end(), 0.0f);
        std::fill(clip[c].begin(), clip[c].end(), 0);
        runs[c].clear();
        n[c] = runStart[c] = 0;
        runLen[c] = 0;
        tokens[c] = kDeclipSolveBurst;
    }
    ceiling = frameMax = 0;
    repaired = 0;
}

float Declipper::process(int ch, float x) {
    const long i = n[ch]++;
    at(ch, i) = x;
    input(ch, i) = x;
    flag(ch, i) = 0;
    tokens[ch] = std::min(kDeclipSolveBurst, tokens[ch] + tokenRate);
    const float a = std::fabs(x);
    frameMax = std::max(frameMax, a);
    // Identical to the previous sample, at the recent loudest level: part of a clipped run.
    bool same = false;
    if (i >= 1 && a >= kDeclipMinLevel && a >= ceiling * kDeclipNear) {
        const float prev = input(ch, i - 1);
        same = std::fabs(x - prev) <= kDeclipSame * a && (x > 0) == (prev > 0);
    }
    if (runLen[ch] > 0) {
        if (same) {
            if (runLen[ch] <= maxRun) runLen[ch]++;
            else runLen[ch] = maxRun + 1;  // too long: left alone when it ends
        } else {
            const int rl = runLen[ch];
            if (rl >= 3 && rl <= maxRun && runStart[ch] >= window && !repair) detected++;  // (counted, left as is)
            if (repair && rl >= 3 && rl <= maxRun && runStart[ch] >= window) {
                const signed char sign = input(ch, runStart[ch]) > 0 ? 1 : -1;
                for (long k = runStart[ch]; k < runStart[ch] + rl; k++) flag(ch, k) = sign;
                if (runs[ch].size() < runs[ch].capacity()) runs[ch].push_back({runStart[ch], rl});
            }
            runLen[ch] = 0;
        }
    } else if (same) {
        runStart[ch] = i - 1;
        runLen[ch] = 2;
    }
    // The oldest waiting clip is rebuilt once 3/4 of a window past it has arrived.
    while (!runs[ch].empty() && i >= runs[ch].front().start + 3 * window / 4) {
        const Run r = runs[ch].front();
        int clipped = 0, longest = 0;
        for (long k = r.start - window / 4; k < r.start + 3 * window / 4; k++) clipped += flag(ch, k) != 0;
        for (const Run& q : runs[ch]) if (q.start < r.start + window / 2) longest = std::max(longest, q.len);
        if (tokens[ch] >= 1.0f && clipped <= kDeclipMaxClippedShare * (float) window && longest >= minSparseRun) {
            tokens[ch] -= 1.0f;
            solve(ch, r.start);
            // Everything that started in the rebuilt stretch is done; a clip running past it
            // keeps its rest.
            const long done = r.start + window / 2;
            size_t k = 0;
            while (k < runs[ch].size() && runs[ch][k].start < done) {
                Run& q = runs[ch][k];
                if (q.start + q.len > done) { q.len = (int) (q.start + q.len - done); q.start = done; break; }
                k++;
            }
            repaired += std::max(1, (int) k);  // a clip that runs past the stretch counts once
            runs[ch].erase(runs[ch].begin(), runs[ch].begin() + (long) k);
        } else {
            curve(ch, r.start, r.len);
            runs[ch].erase(runs[ch].begin());
            repaired++;
        }
    }
    const long out = i - window;
    return out >= 0 ? at(ch, out) : 0.0f;
}

void Declipper::endFrame() {
    ceiling = std::max(ceiling * ceilingDecay, frameMax);
    frameMax = 0;
}

void Declipper::solve(int ch, long p) {
    const int w = window, N = 2 * w, half = N / 2;
    const long start = p - w / 4;  // p sits at the start of the window's middle half
    const float scale = 1.0f / std::sqrt((float) N);
    // Every sample at the detected clip level counts as clipped, also flat spots of 1-2 samples the
    // run detector skips: held at the clip level next to a rebuilt peak, they'd dent the waveform.
    float level = 1e30f;
    for (int k = 0; k < w; k++) if (flag(ch, start + k) != 0) level = std::min(level, std::fabs(input(ch, start + k)));
    const float atLevel = level * (1.0f - kDeclipSame * 10.0f);
    for (int k = 0; k < w; k++) {
        const float y = input(ch, start + k), g = hann[(size_t) k];
        const signed char f = flag(ch, start + k) != 0 ? flag(ch, start + k)
                            : std::fabs(y) >= atLevel ? (y > 0 ? 1 : -1) : 0;
        kind[(size_t) k] = f;
        wb[(size_t) k] = g * y;
        lo[(size_t) k] = f > 0 ? g * std::fabs(y) : -1e30f;  // a high clip stays at or above its level
        hi[(size_t) k] = f < 0 ? -g * std::fabs(y) : 1e30f;  // a low clip at or below
        wx[(size_t) k] = wb[(size_t) k];
    }
    std::fill(u.begin(), u.end(), cfloat(0));
    auto analyse = [&](cfloat* outHalf) {  // A x = F(x zero-padded) / sqrt(N), bins 0..N/2
        for (int k = 0; k < w; k++) spec[(size_t) k] = cfloat(wx[(size_t) k], 0);
        std::fill(spec.begin() + w, spec.end(), cfloat(0));
        fft.transform(spec.data(), false);
        for (int k = 0; k <= half; k++) outHalf[k] = spec[(size_t) k] * scale;
    };
    int keep = kSpadeStep;
    for (int it = 0; it < kSpadeSteps; it++, keep += kSpadeStep) {
        analyse(c.data());
        for (int k = 0; k <= half; k++) { c[(size_t) k] += u[(size_t) k]; mag[(size_t) k] = std::norm(c[(size_t) k]); }
        // Keep the [keep] strongest frequencies (hard threshold).
        float thr = 0;
        if (keep <= half) {
            std::copy(mag.begin(), mag.end(), sorted.begin());
            std::nth_element(sorted.begin(), sorted.end() - keep, sorted.end());
            thr = sorted[sorted.size() - (size_t) keep];
        }
        for (int k = 0; k <= half; k++) z[(size_t) k] = mag[(size_t) k] >= thr ? c[(size_t) k] : cfloat(0);
        // Back to samples: A^H (z - u), a real signal (conjugate-symmetric spectrum).
        for (int k = 0; k <= half; k++) spec[(size_t) k] = z[(size_t) k] - u[(size_t) k];
        for (int k = half + 1; k < N; k++) spec[(size_t) k] = std::conj(spec[(size_t) (N - k)]);
        fft.transform(spec.data(), true);
        // Consistent with what's known: unclipped samples exactly, clipped ones at least the clip.
        for (int k = 0; k < w; k++) {
            const float v = spec[(size_t) k].real() * scale;
            wx[(size_t) k] = kind[(size_t) k] == 0 ? wb[(size_t) k] : std::min(std::max(v, lo[(size_t) k]), hi[(size_t) k]);
        }
        analyse(c.data());
        for (int k = 0; k <= half; k++) u[(size_t) k] += c[(size_t) k] - z[(size_t) k];
    }
    // Write back the clipped samples of the middle half.
    for (int k = w / 4; k < 3 * w / 4; k++) {
        if (kind[(size_t) k] == 0) continue;
        const long idx = start + k;
        const float clipLevel = std::fabs(input(ch, idx));
        float v = wx[(size_t) k] / hann[(size_t) k];
        const float sg = kind[(size_t) k] > 0 ? 1.0f : -1.0f;
        if (sg * v < clipLevel) v = sg * clipLevel;
        if (std::fabs(v) > clipLevel * kDeclipMaxLift) v = sg * clipLevel * kDeclipMaxLift;
        at(ch, idx) = v;
        flag(ch, idx) = 0;
    }
}

void Declipper::curve(int ch, long start, int runLen) {
    const long end = start + runLen - 1;
    const float c0 = at(ch, start);
    const float sg = c0 > 0 ? 1.0f : -1.0f;
    const float s0 = at(ch, start - 2), p0 = at(ch, start - 1), p1 = at(ch, end + 1), s3 = at(ch, end + 2);
    if (sg * p0 <= 0 || sg * p1 <= 0 || sg * p0 >= sg * c0 || sg * p1 >= sg * c0) return;
    const float span = (float) (runLen + 1);
    const float m0 = (p0 - s0) * span, m1 = (s3 - p1) * span;
    const float cap = std::fabs(c0) * kDeclipMaxLift;
    for (int k = 1; k <= runLen; k++) {
        const float t = (float) k / span, t2 = t * t, t3 = t2 * t;
        float y = (2 * t3 - 3 * t2 + 1) * p0 + (t3 - 2 * t2 + t) * m0 + (-2 * t3 + 3 * t2) * p1 + (t3 - t2) * m1;
        if (sg * y < sg * c0) y = c0;
        if (std::fabs(y) > cap) y = sg * cap;
        at(ch, start + k - 1) = y;
        flag(ch, start + k - 1) = 0;
    }
}

// ---- True-peak limiter ------------------------------------------------------------------------

void TruePeakLimiter::setup(double sampleRate, int channels, float ceilingDb, double lookaheadSeconds, bool letsGoAgain) {
    letsGo = letsGoAgain;
    peakC = (float) std::exp(-1.0 / (sampleRate * kBoostPeakReleaseSeconds));
    levelUpC = (float) (1.0 - std::exp(-1.0 / (sampleRate * kBoostLevelAttackSeconds)));
    levelDownC = (float) std::exp(-1.0 / (sampleRate * kBoostLevelReleaseSeconds));
    chans = std::min(std::max(channels, 1), kMaxChannels);
    factor = sampleRate <= 96000.0 ? 4 : 2;  // inter-sample overs shrink as the rate goes up
    window = std::max(8, (int) std::lround(sampleRate * lookaheadSeconds));
    ceiling = std::pow(10.0f, ceilingDb / 20.0f);
    recoverC = (float) std::pow(10.0, kLimiterSongRecoverDbPerSecond / 20.0 / sampleRate);  // per-sample growth
    // Windowed-sinc interpolator (Blackman), one phase per point between two samples, each phase
    // normalised to unity gain at DC.
    constexpr int taps = 2 * kHalfTaps;
    coeff.assign((size_t) (factor - 1) * taps, 0.0f);
    for (int p = 1; p < factor; p++) {
        double sum = 0;
        double h[taps];
        for (int i = 0; i < taps; i++) {
            const double t = (double) p / factor - (i - (kHalfTaps - 1));  // from tap i to the point
            const double pi = 3.14159265358979323846;
            const double sinc = t == 0 ? 1.0 : std::sin(pi * t) / (pi * t);
            const double w = std::fabs(t) >= kHalfTaps ? 0.0
                           : 0.42 + 0.5 * std::cos(pi * t / kHalfTaps) + 0.08 * std::cos(2 * pi * t / kHalfTaps);
            h[i] = sinc * w;
            sum += h[i];
        }
        for (int i = 0; i < taps; i++) coeff[(size_t) (p - 1) * taps + i] = (float) (h[i] / sum);
    }
    for (int c = 0; c < kMaxChannels; c++) {
        hist[c].assign(taps, 0.0f);
        audio[c].assign((size_t) delay() + 1, 0.0f);
    }
    held.assign((size_t) window + 1, 1.0f);
    heldAt.assign((size_t) window + 1, 0);
    ramp.assign((size_t) window, 1.0f);
    reset();
}

void TruePeakLimiter::reset(bool keepHold) {
    for (int c = 0; c < kMaxChannels; c++) {
        std::fill(hist[c].begin(), hist[c].end(), 0.0f);
        std::fill(audio[c].begin(), audio[c].end(), 0.0f);
    }
    if (!keepHold) {
        released = 1;
        recovering = false;
        recoverTo = 1;
        peakCut = levelCut = 0;
    }
    std::fill(ramp.begin(), ramp.end(), released);
    rampSum = (double) released * window;
    below = released < 1.0f ? window : 0;
    head = tail = 0;
    pos = 0;
    lastInterval = 0;
}

void TruePeakLimiter::seedHold(float gain) {
    gain = std::clamp(gain, 1e-3f, 1.0f);
    recoverTo = gain;
    recovering = released < gain;
    released = std::min(released, gain);  // (the box ramp takes it down within the look-ahead)
}

float TruePeakLimiter::process(float x[kMaxChannels]) {
    constexpr int taps = 2 * kHalfTaps;
    const int alen = (int) audio[0].size();
    for (int c = 0; c < chans; c++) {
        hist[c][(size_t) (pos % taps)] = x[c];
        audio[c][(size_t) (pos % alen)] = x[c];
    }
    // The sample kHalfTaps back, and the waveform between it and the next one.
    float peak = 0, interval = 0;
    if (pos >= taps - 1) {
        for (int c = 0; c < chans; c++) {
            const std::vector<float>& h = hist[c];
            peak = std::max(peak, std::fabs(h[(size_t) ((pos - kHalfTaps) % taps)]));
            for (int p = 0; p < factor - 1; p++) {
                const float* k = coeff.data() + (size_t) p * taps;
                float v = 0;
                for (int i = 0; i < taps; i++) v += k[i] * h[(size_t) ((pos - (taps - 1) + i) % taps)];
                interval = std::max(interval, std::fabs(v));
            }
        }
    }
    const float tp = std::max(peak, std::max(interval, lastInterval));
    lastInterval = interval;
    const float need = tp > ceiling ? ceiling / tp : 1.0f;
    // Smallest gain needed in the look-ahead window (monotonic deque, capacity window + 1).
    // Expired entries leave first, so it never holds more than window entries.
    const int cap = window + 1;
    while (head != tail && heldAt[(size_t) head] <= pos - window) head = (head + 1) % cap;
    while (head != tail && held[(size_t) ((tail - 1 + cap) % cap)] >= need) tail = (tail - 1 + cap) % cap;
    held[(size_t) tail] = need;
    heldAt[(size_t) tail] = pos;
    tail = (tail + 1) % cap;
    const float h = held[(size_t) head];
    if (letsGo) {
        const float cut = 1.0f - h;
        if (cut > levelCut) levelCut += levelUpC * (cut - levelCut);
        else levelCut = std::max(cut, levelCut * levelDownC);
        peakCut = std::max(cut, std::max(levelCut, peakCut * peakC));
        if (peakCut < 1e-6f) peakCut = levelCut = 0;  // exactly unity again
        released = 1.0f - peakCut;
    }
    // Down at once, and held there for the rest of the song (no pumping); after newSong() it
    // rises back to exactly 1 at 60 dB/s.
    if (recovering && !letsGo) {
        released *= recoverC;
        if (released >= recoverTo) { released = recoverTo; recovering = false; }
    }
    released = std::min(h, released);
    // Ramped in over the window (box average), so the held gain is reached when its peak comes out.
    const size_t slot = (size_t) (pos % window);
    if (ramp[slot] < 1.0f) below--;
    if (released < 1.0f) below++;
    rampSum += (double) released - ramp[slot];
    ramp[slot] = released;
    float g = 1.0f;
    if (below == 0) rampSum = window;  // exactly unity: bit-transparent
    else g = (float) std::min(1.0, rampSum / window);
    const long out = pos - delay();
    for (int c = 0; c < chans; c++) x[c] = out >= 0 ? audio[c][(size_t) (out % alen)] * g : 0.0f;
    pos++;
    return g;
}

// ---- Dynamics meter ---------------------------------------------------------------------------

// Peak-to-loudness: full restoring at or below the first, none from the second. Was 14 / 20 dB, which
// rated every rock song the user tested as fully squashed (0.97-0.99); retuned on their 9 songs
// (2026-12-21): Standard spreads them 0.60-0.97, Gentle 0.39-0.77.
constexpr float kMicroFullDb = 10.0f, kMicroNoneDb = 18.0f;
constexpr float kGentleMicroFullDb = 8.0f, kGentleMicroNoneDb = 16.5f;
constexpr float kMacroFullLu = 10.0f, kMacroNoneLu = 20.0f;   // loudness range
constexpr float kLraPerStd = 2.75f;                           // EBU LRA ~ 2.75 x std of 400 ms dB
// Restoring fades in over a song's first 8 s of music: the meter starts at full and needs 10-20 s to
// learn a song is already dynamic, so a quiet, sparse intro was restored fully (up to +3 dB louder
// than recorded) and then sounded quieter once the song picked up.
constexpr double kRestoreWarmSeconds = 8.0;
// Hold-to-compare: the engine's and the input's loudness (K-weighted: short-term LUFS) are averaged
// over ~3 s; the match is kept
// within -30..+12 dB.
constexpr double kCompareLoudnessSeconds = 3.0;
constexpr float kCompareMinDb = -30.0f, kCompareMaxDb = 12.0f;

void DynamicsMeter::setup(double sampleRate) {
    sr = sampleRate;
    peakDecay = std::pow(10.0f, -20.0f / 20.0f / (float) (3.0 * sampleRate));  // -20 dB over 3 s
    rmsC = onePole(3.0, sampleRate);
    psrC = onePole(5.0, sampleRate);
    shortC = onePole(0.4, sampleRate);
    tickEvery = std::max(1L, std::lround(sampleRate * 0.1));             // a loudness reading / 100 ms
    spreadC = (float) (1.0 / (15.0 / 0.1));                             // ~15 s of readings
    amountC = onePole(3.0, sampleRate);
    warmStep = (float) (1.0 / (kRestoreWarmSeconds * sampleRate));
    reset();
}

void DynamicsMeter::reset() {
    peak = rmsMs = shortMs = 0;
    psrDb = kMicroFullDb;
    meanDb = varDb = 0;
    tick = heard = 0;
    microAmount = macroAmount = 1;  // full restoring until the song says otherwise
    warm = 0;                       // ...faded in over the first seconds of music
}

void DynamicsMeter::start(const Start& s) {
    psrDb = s.psrDb;
    meanDb = s.meanDb;
    varDb = std::max(0.0f, s.varDb);
    microAmount = microFor(psrDb);  // (from the song's punch: the rating may have changed since it was measured)
    macroAmount = clampf(s.macro, 0.0f, 1.0f);
    heard = (long) std::lround(1.0f / spreadC);  // as if it had heard the whole spread window
    rmsMs = shortMs = std::pow(10.0f, meanDb / 10.0f);
    peak = std::sqrt(rmsMs) * std::pow(10.0f, psrDb / 20.0f);
    tick = 0;
    // Still faded in over the first 8 s, now towards the right amount: without the fade a song's
    // first hits were lifted up to +2 dB (measured on the user's songs: Impact on the first
    // attacks), which is what made quiet intros too loud.
    warm = 0;
}

void DynamicsMeter::setGentle(bool gentle) {
    microFullDb = gentle ? kGentleMicroFullDb : kMicroFullDb;
    microNoneDb = gentle ? kGentleMicroNoneDb : kMicroNoneDb;
}

float DynamicsMeter::microFor(float psr) const {
    return clampf((microNoneDb - psr) / (microNoneDb - microFullDb), 0.0f, 1.0f);
}

void DynamicsMeter::frame(const float* x, int channels) {
    float a = 0, ms = 0;
    for (int c = 0; c < channels; c++) { a = std::max(a, std::fabs(x[c])); ms += x[c] * x[c]; }
    ms /= (float) channels;
    peak = std::max(a, peak * peakDecay);
    rmsMs += rmsC * (ms - rmsMs);
    shortMs += shortC * (ms - shortMs);
    const float rmsDb = powerToDb(rmsMs + 1e-20f);
    if (rmsDb > -60.0f) psrDb += psrC * ((amplitudeToDb(peak + 1e-12f) - rmsDb) - psrDb);
    if (++tick >= tickEvery) {
        tick = 0;
        const float d = powerToDb(shortMs + 1e-20f);
        if (d > -70.0f && (heard == 0 || d > meanDb - 20.0f)) {  // gated like EBU loudness range
            heard++;
            const float c = std::max(spreadC, 1.0f / (float) heard);
            const float delta = d - meanDb;
            meanDb += c * delta;
            varDb = (1 - c) * (varDb + c * delta * delta);
        }
    }
    const float lra = kLraPerStd * std::sqrt(std::max(varDb, 0.0f));
    const float micro = microFor(psrDb);
    // The loudness range needs a few seconds of music before it means anything.
    const float macro = heard < 30 ? 1.0f : clampf((kMacroNoneLu - lra) / (kMacroNoneLu - kMacroFullLu), 0.0f, 1.0f);
    microAmount += amountC * (micro - microAmount);
    macroAmount += amountC * (macro - macroAmount);
    if (rmsDb > -60.0f) warm = std::min(1.0f, warm + warmStep);
}

// Measured on the user's songs these rarely bind (the song-following pivots already keep bands
// together); they're a guard against a single band running away.
constexpr float kCoupleCompanderDb = 3.0f, kCoupleImpactDb = 4.0f;

void Chain::coupleBands(float db[kBands], float spreadDb) {
    float out[kBands];
    for (int b = 0; b < kBands; b++) {
        // Outer bands have one neighbour and a little more freedom.
        const float near = b == 0 ? db[1] : b == kBands - 1 ? db[kBands - 2] : 0.5f * (db[b - 1] + db[b + 1]);
        const float s = (b == 0 || b == kBands - 1) ? spreadDb * 1.5f : spreadDb;
        out[b] = clampf(db[b], near - s, near + s);
    }
    for (int b = 0; b < kBands; b++) db[b] = out[b];
}

// ---- LR4 --------------------------------------------------------------------------------------

void LR4::setup(double cutoffHz, double sampleRate) {
    g = (float) std::tan(3.14159265358979323846 * cutoffHz / sampleRate);
    r2 = (float) std::sqrt(2.0);
    h = (float) (1.0 / (1.0 + r2 * g + g * g));
    reset();
}

void LR4::reset() {
    for (int c = 0; c < kMaxChannels; c++) s1[c] = s2[c] = s3[c] = s4[c] = 0;
}

void LR4::split(int ch, float x, float& low, float& high) {
    const float yH = (x - (r2 + g) * s1[ch] - s2[ch]) * h;
    const float yB = g * yH + s1[ch];
    s1[ch] = g * yH + yB;
    const float yL = g * yB + s2[ch];
    s2[ch] = g * yB + yL;
    const float yH2 = (yL - (r2 + g) * s3[ch] - s4[ch]) * h;
    const float yB2 = g * yH2 + s3[ch];
    s3[ch] = g * yH2 + yB2;
    const float yL2 = g * yB2 + s4[ch];
    s4[ch] = g * yB2 + yL2;
    low = yL2;
    high = yL - r2 * yB + yH - yL2;  // allpass - lowpass: low + high sums to the allpass
}

float LR4::allpass(int ch, float x) {
    const float yH = (x - (r2 + g) * s1[ch] - s2[ch]) * h;
    const float yB = g * yH + s1[ch];
    s1[ch] = g * yH + yB;
    const float yL = g * yB + s2[ch];
    s2[ch] = g * yB + yL;
    return yL - r2 * yB + yH;
}

void LR4::snapToZero() {
    for (int c = 0; c < kMaxChannels; c++) { snap(s1[c]); snap(s2[c]); snap(s3[c]); snap(s4[c]); }
}

// ---- Biquad / VocalState --------------------------------------------------------------------

void Biquad::setup(double cutoffHz, double sampleRate, double q) {
    const double w = 2.0 * 3.14159265358979323846 * cutoffHz / sampleRate;
    const double cw = std::cos(w), alpha = std::sin(w) / (2.0 * q), a0 = 1.0 + alpha;
    b0 = (float) ((1.0 - cw) * 0.5 / a0);
    b1 = (float) ((1.0 - cw) / a0);
    b2 = b0;
    a1 = (float) (-2.0 * cw / a0);
    a2 = (float) ((1.0 - alpha) / a0);
    reset();
}

void Biquad::setupHighpass(double cutoffHz, double sampleRate, double q) {
    const double w = 2.0 * 3.14159265358979323846 * cutoffHz / sampleRate;
    const double cw = std::cos(w), alpha = std::sin(w) / (2.0 * q), a0 = 1.0 + alpha;
    b0 = (float) ((1.0 + cw) * 0.5 / a0);
    b1 = (float) (-(1.0 + cw) / a0);
    b2 = b0;
    a1 = (float) (-2.0 * cw / a0);
    a2 = (float) ((1.0 - alpha) / a0);
}

void Biquad::snapToZero() { snap(z1); snap(z2); }

void VocalState::reset() {
    lp = bp = sideLp = sideBp = sideAirHp = envFast = envSlow = airHp = airHp2 = airEnv = 0;
    up1.reset(); up2.reset(); down1.reset(); down2.reset(); fill1.reset(); fill2.reset();
    gain = 1;
}

// ---- CutoffDetector ---------------------------------------------------------------------------

void CutoffDetector::setup(double sampleRate) {
    window = std::max(64, (int) std::lround(sampleRate * kProbeWindowSeconds));
    windowSeconds = window / sampleRate;
    decay = std::exp(-windowSeconds / kProbeAverageSeconds);
    const double step = 2.0 * 3.14159265358979323846 / window;
    cosStep = std::cos(step);
    sinStep = std::sin(step);
    probes = 0;
    if (sampleRate <= kProbeMaxRate) {
        for (int k = 0; k < kMaxProbes; k++) {
            const double f = kProbeLowHz + k * kProbeStepHz;
            if (f >= 0.45 * sampleRate) break;
            hz[probes] = (float) f;
            coeff[probes] = 2.0 * std::cos(2.0 * 3.14159265358979323846 * f / sampleRate);
            probes++;
        }
    }
    setSource(false, 0);
}

void CutoffDetector::setSource(bool isLossy, float priorHz) {
    lossy = isLossy;
    cutoff = isLossy && priorHz > 0 && priorHz < kFullRangeHz ? priorHz : 0.0f;
    candidate = -1;
    candidateRuns = 0;
    evidence = 0;
    pos = 0;
    wc = 1; ws = 0;
    for (int k = 0; k < kMaxProbes; k++) s1[k] = s2[k] = acc[k] = 0;
}

void CutoffDetector::process(float x) {
    if (probes < 2) return;
    const double w = 0.5 - 0.5 * wc;  // Hann
    const double xw = x * w;
    for (int k = 0; k < probes; k++) {
        const double s0 = xw + coeff[k] * s1[k] - s2[k];
        s2[k] = s1[k];
        s1[k] = s0;
    }
    const double c = wc * cosStep - ws * sinStep;
    ws = wc * sinStep + ws * cosStep;
    wc = c;
    if (++pos >= window) endWindow();
}

void CutoffDetector::endWindow() {
    pos = 0;
    wc = 1; ws = 0;
    // Power, normalised so a sine of amplitude A at the probe reads A^2 (Hann coherent gain 0.5).
    const double norm = 16.0 / ((double) window * window);
    double p[kMaxProbes] {};
    for (int k = 0; k < probes; k++) {
        p[k] = std::max(0.0, s1[k] * s1[k] + s2[k] * s2[k] - coeff[k] * s1[k] * s2[k]) * norm;
        s1[k] = s2[k] = 0;
    }
    if (p[0] < kLoudFloor) return;  // quiet: keep the last result
    for (int k = 0; k < probes; k++) acc[k] = acc[k] * decay + p[k];
    evidence += windowSeconds;
    if (evidence < (lossy ? kLossyEvidenceS : kLosslessEvidenceS)) return;

    const double ratio = std::pow(10.0, -(lossy ? kLossyCliffDb : kLosslessCliffDb) / 10.0);
    float found = 0;
    double above = 0;  // loudest probe above k
    for (int k = probes - 1; k >= 0; k--) {
        if (k < probes - 1 && acc[k] > kContentFloor && above < acc[k] * ratio) found = hz[k] + 500.0f;
        above = std::max(above, acc[k]);
    }
    if (found >= kFullRangeHz) found = 0;
    if (found == cutoff) { candidateRuns = 0; return; }
    if (found != candidate) { candidate = found; candidateRuns = 0; }
    if (++candidateRuns >= kCandidateRuns) { cutoff = found; candidateRuns = 0; }
}

// ---- Smoothed ---------------------------------------------------------------------------------

void Smoothed::reset(double sampleRate, double seconds) {
    steps = (int) std::floor(sampleRate * seconds);
    current = target;
    countdown = 0;
}

void Smoothed::set(float v, bool snapNow) {
    if (snapNow || steps <= 0) { current = target = v; countdown = 0; return; }
    if (v == target) return;
    target = v;
    countdown = steps;
    step = (target - current) / (float) countdown;
}

float Smoothed::next() {
    if (countdown <= 0) return target;
    if (--countdown == 0) current = target; else current += step;
    return current;
}

// ---- BandSplitter -----------------------------------------------------------------------------

int BandSplitter::allpassIndex(int band, int crossover) {
    // Allpasses for band b cover crossovers b+1 .. kBands-2, stored band by band.
    int offset = 0;
    for (int b = 0; b < band; b++) offset += (kBands - 1) - 1 - b;
    return offset + (crossover - band - 1);
}

void BandSplitter::setup(double sampleRate) {
    for (int k = 0; k < kBands - 1; k++) splits[k].setup(kCrossoverHz[k], sampleRate);
    for (int b = 0; b < kBands - 1; b++)
        for (int k = b + 1; k < kBands - 1; k++) allpasses[allpassIndex(b, k)].setup(kCrossoverHz[k], sampleRate);
}

void BandSplitter::reset() {
    for (auto& f : splits) f.reset();
    for (auto& f : allpasses) f.reset();
}

void BandSplitter::process(int ch, float x, float out[kBands]) {
    float rest = x;
    for (int k = 0; k < kBands - 1; k++) {
        float low, high;
        splits[k].split(ch, rest, low, high);
        for (int a = k + 1; a < kBands - 1; a++) low = allpasses[allpassIndex(k, a)].allpass(ch, low);
        out[k] = low;
        rest = high;
    }
    out[kBands - 1] = rest;
}

void BandSplitter::snapToZero() {
    for (auto& f : splits) f.snapToZero();
    for (auto& f : allpasses) f.snapToZero();
}

// ---- Deep Bass --------------------------------------------------------------------------------

namespace {
constexpr double kDeepUpperHz = 75.0, kDeepUpperHalfHz = 29.0;   // the upper bass it follows: 46-104 Hz
constexpr double kDeepLowerHz = 37.5, kDeepLowerHalfHz = 14.5;   // the octave below: 23-52 Hz
constexpr double kDeepHighpassHz = 24.0;
constexpr double kDeepAverageSeconds = 6.0;   // how the song's own deep bass is judged
constexpr double kDeepFillSeconds = 0.5;      // how fast the added level moves
constexpr double kDeepWarmSeconds = 2.0;      // music heard before anything is added at full
constexpr double kDeepGate = 1.0e-7;          // -70 dB: silence doesn't move the averages
constexpr double kDeepArm = 0.05;             // between notes: this far under the average level (power) ...
constexpr double kDeepArmSeconds = 0.06;      // ... for this long (two notes beating dip for less)
}  // namespace

void DeepBass::Biquad::setup(bool high, double hz, double sr, double q) {
    const double w = 2.0 * kPi * hz / sr, c = std::cos(w), alpha = std::sin(w) / (2.0 * q), a0 = 1 + alpha;
    b0 = (high ? 1 + c : 1 - c) / 2 / a0;
    b1 = (high ? -(1 + c) : 1 - c) / a0;
    b2 = b0;
    a1 = -2 * c / a0;
    a2 = (1 - alpha) / a0;
}

void DeepBass::Vector::setup(double centreHz, double halfWidthHz, double sr) {
    cosW = std::cos(2.0 * kPi * centreHz / sr);
    sinW = std::sin(2.0 * kPi * centreHz / sr);
    for (Biquad* f : {re, im}) {
        f[0].setup(false, halfWidthHz, sr, kButterQ1);
        f[1].setup(false, halfWidthHz, sr, kButterQ2);
    }
    reset();
}

void DeepBass::Vector::reset() {
    c = 1;
    s = 0;
    x = y = 0;
    for (Biquad* f : {&re[0], &re[1], &im[0], &im[1]}) f->z1 = f->z2 = 0;
}

void DeepBass::Vector::run(double v) {
    // v e^(-jwt), low-passed; x2, so the vector's length is the band's amplitude.
    x = re[1].run(re[0].run(2.0 * v * c));
    y = im[1].run(im[0].run(-2.0 * v * s));
    const double nc = c * cosW - s * sinW;
    s = s * cosW + c * sinW;
    c = nc;
    const double k = 1.5 - 0.5 * (c * c + s * s);  // (keeps the oscillator at length 1)
    c *= k;
    s *= k;
}

void DeepBass::setup(double sampleRate) {
    upper_.setup(kDeepUpperHz, kDeepUpperHalfHz, sampleRate);
    lower_.setup(kDeepLowerHz, kDeepLowerHalfHz, sampleRate);
    halfCosW_ = std::cos(kPi * kDeepUpperHz / sampleRate);
    halfSinW_ = std::sin(kPi * kDeepUpperHz / sampleRate);
    averageC_ = 1.0 / (kDeepAverageSeconds * sampleRate);
    fillC_ = 1.0 - std::exp(-1.0 / (kDeepFillSeconds * sampleRate));
    armFrames_ = std::lround(kDeepArmSeconds * sampleRate);
    warmFrames_ = kDeepWarmSeconds * sampleRate;
    high_[0].setup(true, kDeepHighpassHz, sampleRate, kButterQ1);
    high_[1].setup(true, kDeepHighpassHz, sampleRate, kButterQ2);
    reset();
}

void DeepBass::reset() {
    upper_.reset();
    lower_.reset();
    halfC_ = 1;
    halfS_ = 0;
    hx_ = 1;
    hy_ = 0;
    upperPower_ = lowerPower_ = 0;
    heard_ = 0;
    quiet_ = 0;
    fill_ = 0;
    for (Biquad& f : high_) f.z1 = f.z2 = 0;
}

float DeepBass::process(float mid, float amount) {
    mid += 1.0e-20f;  // (no denormals in the filters after the music stops)
    upper_.run(mid);
    lower_.run(mid);
    const double power = upper_.x * upper_.x + upper_.y * upper_.y;
    const double own = lower_.x * lower_.x + lower_.y * lower_.y;
    // How much deep bass the song has of its own, against its upper bass (a running mean at first).
    if (power + own > kDeepGate) {
        heard_++;
        const double c = std::max(averageC_, 1.0 / (double) heard_);
        upperPower_ += c * (power - upperPower_);
        lowerPower_ += c * (own - lowerPower_);
    }
    const double warm = std::min(1.0, (double) heard_ / warmFrames_);
    const double wanted = upperPower_ > 0 ? std::sqrt(std::max(0.0, (double) amount * amount - lowerPower_ / upperPower_)) : 0.0;
    fill_ += (float) (fillC_ * (warm * wanted - fill_));
    // Half the phase: of the vector's two square roots, the one nearer the last (so it's continuous).
    const double length = std::sqrt(power);
    double rx = std::sqrt(std::max(0.0, 0.5 * (length + upper_.x))), ry = std::sqrt(std::max(0.0, 0.5 * (length - upper_.x)));
    if (upper_.y < 0) ry = -ry;
    double sign = rx * hx_ + ry * hy_ < 0 ? -1.0 : 1.0;
    // Between notes (next to nothing to hear) it may turn over, to start the next one in step with
    // the song's own deep bass rather than against it. (lower_ and the half oscillator share a frequency.)
    if (power < kDeepArm * upperPower_) quiet_++;
    else {
        const bool gap = quiet_ > armFrames_;
        quiet_ = 0;
        if (gap && sign * (rx * lower_.x + ry * lower_.y) < 0 && own > 0.01 * lowerPower_) sign = -sign;
    }
    rx *= sign;
    ry *= sign;
    const double r = std::sqrt(length);
    double out = 0;
    if (r > 1.0e-10) {
        hx_ = rx / r;
        hy_ = ry / r;
        out = length * (hx_ * halfC_ - hy_ * halfS_);  // the band's amplitude at half its phase
    }
    const double nc = halfC_ * halfCosW_ - halfS_ * halfSinW_;
    halfS_ = halfS_ * halfCosW_ + halfC_ * halfSinW_;
    halfC_ = nc;
    const double k = 1.5 - 0.5 * (halfC_ * halfC_ + halfS_ * halfS_);
    halfC_ *= k;
    halfS_ *= k;
    return (float) high_[1].run(high_[0].run(out * fill_));
}

void Chain::runDeepBass(float x[kMaxChannels], int n) {
    const float mix = deepBassMix.next(), amount = deepBassAmount.next();
    if (mix <= 0.0f && deepBassMix.idle()) { deepBassFresh = true; return; }  // off: untouched, no work
    if (deepBassFresh) { deepBass.reset(); deepBassFresh = false; }
    float mid = 0;
    for (int c = 0; c < n; c++) mid += x[c];
    const float add = mix * deepBass.process(mid / (float) n, amount);
    for (int c = 0; c < n; c++) x[c] += add;
}

// ---- Harshness Control ------------------------------------------------------------------------

namespace {
constexpr double kHarshBellHz = 3200.0, kHarshBellQ = 0.9;      // hard upper mids
constexpr double kHarshTrebleHz = 3300.0;                       // an "s" reaches from here to ~14 kHz
constexpr double kHarshVoiceLowHz = 150.0, kHarshVoiceHighHz = 2500.0;
constexpr double kHarshBellDb = -4.0, kHarshBellSlope = 0.75, kHarshBellMostDb = 8.0;
constexpr double kHarshOverUsualDb = 12.0;                      // the treble's trigger: this much over the song's usual ...
constexpr double kHarshTriggerMinDb = -14.0, kHarshTriggerMaxDb = -5.0;  // ... within this range (dB against the voice)
constexpr double kHarshSlope = 0.9, kHarshMostDb = 20.0;
constexpr double kHarshRangeDb = 6.0;                           // the slider: this much earlier at 100 %, later at 0
constexpr double kHarshControlSeconds = 0.00025;
}  // namespace

void HarshnessControl::Split::setup(double hz, double q, double sr) {
    const double g = std::tan(kPi * hz / sr);
    k = 1.0 / q;
    a1 = 1.0 / (1.0 + g * (g + k));
    a2 = g * a1;
    a3 = g * a2;
    reset();
}

void HarshnessControl::Split::reset() {
    std::fill(std::begin(s1), std::end(s1), 0.0);
    std::fill(std::begin(s2), std::end(s2), 0.0);
}

void HarshnessControl::setup(double sr) {
    bell_.setup(kHarshBellHz, kHarshBellQ, sr);
    treble_.setup(kHarshTrebleHz, 0.71, sr);
    voiceHigh_.setup(kHarshVoiceLowHz, 0.71, sr);
    voiceLow_.setup(kHarshVoiceHighHz, 0.6, sr);
    every_ = std::max(1, (int) std::lround(kHarshControlSeconds * sr));
    auto frames = [&](double seconds) { return 1.0 - std::exp(-1.0 / (seconds * sr)); };
    auto steps = [&](double seconds) { return 1.0 - std::exp(-every_ / (seconds * sr)); };
    fastC_ = frames(0.002);
    upC_ = frames(0.15);
    downC_ = frames(1.5);
    usualC_ = steps(8.0);
    attackC_ = steps(0.0015);
    releaseC_[0] = steps(0.12);
    releaseC_[1] = steps(0.045);
    warm_ = 0.02 * sr / every_;
    shownDrop_ = 20.0 * every_ / sr;  // (dB: 20 a second)
    reset();
}

void HarshnessControl::reset() {
    for (Split* s : {&bell_, &treble_, &voiceHigh_, &voiceLow_}) s->reset();
    for (int i = 0; i < 2; i++) level_[i] = cut_[i] = 0;
    for (int i = 0; i < 3; i++) gain_[i] = step_[i] = 0;
    voice_ = voiceNow_ = 0;
    usual_ = kHarshTriggerMaxDb - kHarshOverUsualDb;
    heard_ = 0;
    left_ = 0;
    shown_ = 0;
}

/** Every 0.25 ms: how far each part is over its trigger, and the gains to move to until the next time. */
void HarshnessControl::control(float amount) {
    const double later = (0.5 - amount) * 2.0 * kHarshRangeDb;  // dB: a higher trigger under 50 %
    const double strength = std::min(1.0, amount / 0.25);       // (fades to nothing at 0 %)
    const double voice = std::max(voice_, voiceNow_);
    for (int i = 0; i < 2; i++) {
        double want = 0;
        if (level_[i] > 1.0e-9 && voice > 1.0e-8) {
            const double over = 10.0 * std::log10(level_[i] / voice);
            if (i == 0) {
                want = std::min(kHarshBellMostDb, std::max(0.0, (over - kHarshBellDb - std::max(0.0, later)) * kHarshBellSlope));
            } else {
                heard_++;
                usual_ += std::max(usualC_, 1.0 / (heard_ + warm_)) * (over - usual_);
                const double trigger = std::min(kHarshTriggerMaxDb, std::max(kHarshTriggerMinDb, usual_ + kHarshOverUsualDb)) + later;
                want = std::min(kHarshMostDb, std::max(0.0, (over - trigger) * kHarshSlope));
            }
        }
        want *= strength;
        cut_[i] += (want > cut_[i] ? attackC_ : releaseC_[i]) * (want - cut_[i]);
        if (cut_[i] < 1.0e-3 && want <= 0) cut_[i] = 0;
    }
    const double bell = std::pow(10.0, -cut_[0] / 20.0), treble = std::pow(10.0, -cut_[1] / 20.0);
    // A shelf: the part around the corner goes down half as far (dB), or the two would add up out of step.
    const double to[3] = {bell - 1.0, treble - 1.0, std::sqrt(treble) - 1.0};
    for (int i = 0; i < 3; i++) step_[i] = (to[i] - gain_[i]) / every_;
    shown_ = (float) std::min(shown_ + shownDrop_, -std::max(cut_[0], cut_[1]));
    if (shown_ > -0.05f) shown_ = 0;
}

void HarshnessControl::process(float x[kMaxChannels], int n, float mix, float amount) {
    if (left_ == 0) {
        control(amount);
        left_ = every_;
    }
    left_--;
    for (int i = 0; i < 3; i++) gain_[i] += step_[i];
    if (gain_[0] > -1.0e-7 && gain_[1] > -1.0e-7) gain_[0] = gain_[1] = gain_[2] = 0;  // idle: bit-exact
    double power[2] = {}, voice = 0;
    for (int c = 0; c < n; c++) {
        const double in = x[c] + 1.0e-20;  // (no denormals after the music stops)
        bell_.run(c, in);
        treble_.run(c, in);
        voiceHigh_.run(c, in);
        voiceLow_.run(c, voiceHigh_.high);
        power[0] += bell_.band * bell_.band;
        power[1] += treble_.high * treble_.high;
        voice += voiceLow_.low * voiceLow_.low;
        if (gain_[0] != 0 || gain_[1] != 0) x[c] += (float) (mix * (gain_[0] * bell_.band + gain_[1] * treble_.high + gain_[2] * treble_.band));
    }
    for (int i = 0; i < 2; i++) level_[i] += fastC_ * (power[i] - level_[i]);
    voice_ += (voice > voice_ ? upC_ : downC_) * (voice - voice_);
    voiceNow_ += fastC_ * (voice - voiceNow_);
}

void Chain::runHarshness(float x[kMaxChannels], int n) {
    const float mix = harshMix.next(), amount = harshAmount.next();
    if (mix <= 0.0f && harshMix.idle()) { harshFresh = true; return; }  // off: untouched, no work
    if (harshFresh) { harsh.reset(); harshFresh = false; }
    harsh.process(x, n, mix, amount);
}

// ---- Chain ------------------------------------------------------------------------------------

namespace {
// "Nothing offered" in Chain::convOffered (null means "remove the convolution").
char gNoOffer;
ConvKernel* noOffer() { return reinterpret_cast<ConvKernel*>(&gNoOffer); }
}  // namespace

Chain::Chain(double sampleRate, int channels) : sr(sampleRate), chans(std::min(std::max(channels, 1), kMaxChannels)) {
    convOffered.store(noOffer());
    compSplit.setup(sr);
    impSplit.setup(sr);
    bassSplit.setup(kBassCrossoverHz, sr);
    for (int k = 0; k < kBands - 1; k++) {
        dryComp[k].setup(kCrossoverHz[k], sr);
        dryImp[k].setup(kCrossoverHz[k], sr);
    }
    dryBass.setup(kBassCrossoverHz, sr);
    for (int b = 0; b < kBands; b++) {
        compDet[b].rmsC = onePole(kRmsSeconds[b], sr);
        compDet[b].attC = onePole(kLevelAttackSeconds[b], sr);
        compDet[b].relC = onePole(kLevelReleaseSeconds[b], sr);
        trans[b].fastAttC = onePole(kImpactAttackSeconds[b], sr);
        trans[b].gainAttC = onePole(kImpactAttackSeconds[b], sr);
        trans[b].fastRelC = onePole(kImpactFastReleaseSeconds[b], sr);
        trans[b].slowC = onePole(kImpactSlowSeconds[b], sr);
        trans[b].releaseScale = kImpactReleaseBandScale[b];
        trans[b].releaseC = 0;
    }
    bassDet.rmsC = onePole(kRmsSeconds[0], sr);  // the bass band uses Tetra's LF timings
    bassDet.attC = onePole(kLevelAttackSeconds[0], sr);
    bassDet.relC = onePole(kLevelReleaseSeconds[0], sr);
    vocLowC = onePoleHz(kVocalLowHz, sr);
    vocHighC = onePoleHz(kVocalHighHz, sr);
    airC = onePoleHz(kAirHz, sr);
    airC2 = airC2Target = onePoleHz(kAirHz, 2.0 * sr);
    airSlewC = onePole(kAirSlewSeconds, sr);
    airEnvAttC = onePole(kHarmonicAttackS, 2.0 * sr);
    airEnvRelC = onePole(kHarmonicReleaseS, 2.0 * sr);
    voc.fill1.setupHighpass(kLosslessFillHz, 2.0 * sr, kButterQ1);
    voc.fill2.setupHighpass(kLosslessFillHz, 2.0 * sr, kButterQ2);
    cutoffDet.setup(sr);
    declip.setup(sr, chans);
    cmpLen = declip.delay() + 1;
    cmpRing.assign((size_t) cmpLen * chans, 0.0f);
    loudC = 1.0 - std::exp(-1.0 / (kCompareLoudnessSeconds * sr));
    setupKWeighting();
    setupDeemphasis();
    dynMeter.setup(sr);
    deepBass.setup(sr);
    harsh.setup(sr);
    limiter.setup(sr, chans, kLimiterCeilingDb - 0.05f);  // margin for the short interpolator
    boostLimiter.setup(sr, chans, kLimiterCeilingDb - 0.05f, kBoostLookaheadSeconds, /* letsGo= */ true);
    attFast = pole(kAttFastS, sr);
    relFast = pole(kRelFastS, sr);
    attSlow = pole(kAttSlowS, sr);
    relSlow = pole(kRelSlowS, sr);
    const double aaHz = std::min(19500.0, sr * 0.44);  // below the original Nyquist
    voc.up1.setup(aaHz, 2.0 * sr, kButterQ1);
    voc.up2.setup(aaHz, 2.0 * sr, kButterQ2);
    voc.down1.setup(aaHz, 2.0 * sr, kButterQ1);
    voc.down2.setup(aaHz, 2.0 * sr, kButterQ2);
    for (Smoothed* s : {&compMix, &bassMix, &impMix, &ratioMinusOne, &transition, &hfTransition,
                        &bassRatio, &bassPivot, &impactAmount, &volumeDb, &preGainDb,
                        &vocalMix, &presence, &detail, &air, &eqMix, &eqPreamp, &convMix,
                        &declipMix, &limiterMix, &compareMix, &deltaMix, &crossfeedMix,
                        &deepBassMix, &deepBassAmount, &harshMix, &harshAmount, &boostMix, &boostDb})
        s->reset(sr, kSmoothingSeconds);
    lowVolume.reset(sr, kLowVolumeSeconds);
    reset();
}

void Chain::seedSong(const DynamicsMeter::Start* opening, float limiterDb) {
    if (opening) dynMeter.start(*opening);
    if (limiterDb <= 0) {  // handed over once the limiter runs (a fresh limiter starts with a reset)
        limiterSeed = dbToGain(limiterDb);
        limiterSeedPending = true;
    }
}

void Chain::reset() {
    compSplit.reset();
    impSplit.reset();
    bassSplit.reset();
    for (int b = 0; b < kBands; b++) {
        compDet[b].meanSquare = 0;
        compDet[b].levelDb = powerToDb(kDetectorFloor);
        trans[b].fastEnv = 0;
        trans[b].slowEnvDb = amplitudeToDb(kImpactEnvFloor);
        trans[b].gainDb = 0;
    }
    bassDet.meanSquare = 0;
    bassDet.levelDb = powerToDb(kDetectorFloor);
    voc.reset();
    for (auto& f : eqFilters) f.reset();
    declip.reset();
    boostLimiter.reset();
    limiter.reset(/* keepHold= */ true);  // a seek within the song keeps the level
    // (the dynamics meter keeps its reading too: it describes the song, not the position)
    declipRate = 0;
    std::fill(cmpRing.begin(), cmpRing.end(), 0.0f);  // (the loudness match keeps its reading, like the meter)
    compFresh = bassFresh = impFresh = vocFresh = eqFresh = convFresh = declipFresh = crossfeedFresh = deepBassFresh = harshFresh = true;  // (not the limiter: it keeps its level)
    dryCompOn = dryImpOn = dryBassOn = false;
    lowVolumeOn = false;
    m = Meters {};
}


void EqFilter::design(const EqBand& band, double fs) {
    const double fc = std::clamp((double) band.freqHz, 10.0, 0.49 * fs);
    const double q = std::clamp((double) band.q, 0.05, 50.0);
    const double gain = std::clamp((double) band.gainDb, -30.0, 30.0);
    const double A = std::pow(10.0, gain / 40.0);
    const double w = 2.0 * kPi * fc / fs;
    const double c = std::cos(w), alpha = std::sin(w) / (2.0 * q), sA = std::sqrt(A);
    double nb0, nb1, nb2, na0, na1, na2;
    switch (band.type) {
        case kEqLowShelf:
            nb0 = A * ((A + 1) - (A - 1) * c + 2 * sA * alpha);
            nb1 = 2 * A * ((A - 1) - (A + 1) * c);
            nb2 = A * ((A + 1) - (A - 1) * c - 2 * sA * alpha);
            na0 = (A + 1) + (A - 1) * c + 2 * sA * alpha;
            na1 = -2 * ((A - 1) + (A + 1) * c);
            na2 = (A + 1) + (A - 1) * c - 2 * sA * alpha;
            break;
        case kEqHighShelf:
            nb0 = A * ((A + 1) + (A - 1) * c + 2 * sA * alpha);
            nb1 = -2 * A * ((A - 1) + (A + 1) * c);
            nb2 = A * ((A + 1) + (A - 1) * c - 2 * sA * alpha);
            na0 = (A + 1) - (A - 1) * c + 2 * sA * alpha;
            na1 = 2 * ((A - 1) - (A + 1) * c);
            na2 = (A + 1) - (A - 1) * c - 2 * sA * alpha;
            break;
        case kEqLowPass:
            nb0 = (1 - c) / 2; nb1 = 1 - c; nb2 = (1 - c) / 2;
            na0 = 1 + alpha; na1 = -2 * c; na2 = 1 - alpha;
            break;
        case kEqHighPass:
            nb0 = (1 + c) / 2; nb1 = -(1 + c); nb2 = (1 + c) / 2;
            na0 = 1 + alpha; na1 = -2 * c; na2 = 1 - alpha;
            break;
        default:  // peak
            nb0 = 1 + alpha * A; nb1 = -2 * c; nb2 = 1 - alpha * A;
            na0 = 1 + alpha / A; na1 = -2 * c; na2 = 1 - alpha / A;
            break;
    }
    b0 = nb0 / na0; b1 = nb1 / na0; b2 = nb2 / na0; a1 = na1 / na0; a2 = na2 / na0;
}

double EqFilter::magnitudeDb(double hz, double fs) const {
    const double w = 2.0 * kPi * hz / fs;
    const double cr = std::cos(w), ci = -std::sin(w), c2r = std::cos(2 * w), c2i = -std::sin(2 * w);
    const double nr = b0 + b1 * cr + b2 * c2r, ni = b1 * ci + b2 * c2i;
    const double dr = 1 + a1 * cr + a2 * c2r, di = a1 * ci + a2 * c2i;
    return 10.0 * std::log10((nr * nr + ni * ni) / (dr * dr + di * di));
}

void Chain::runEq(float x[kMaxChannels], int n) {
    const float mix = eqMix.next();
    const float pre = dbToGain(eqPreamp.next());
    if (mix <= 0.0f && eqMix.idle()) { eqFresh = true; return; }  // off: untouched, no work
    if (eqFresh) {  // switching on: fresh filters (no stale ringing)
        for (int i = 0; i < kMaxEqBands; i++) eqFilters[i].reset();
        eqFresh = false;
    }
    for (int c = 0; c < n; c++) {
        double y = x[c] * (double) pre;
        for (int i = 0; i < eqCount; i++) y = eqFilters[i].process(c, y);
        x[c] += mix * ((float) y - x[c]);
    }
}

Chain::~Chain() {
    freeConvKernel(conv);
    ConvKernel* o = convOffered.exchange(noOffer());
    if (o != noOffer()) freeConvKernel(o);
    freeConvKernel(convRetired.exchange(nullptr));
}

void Chain::collectConvolution() { freeConvKernel(convRetired.exchange(nullptr)); }

void Chain::offerConvolution(ConvKernel* kernel) {
    collectConvolution();
    ConvKernel* before = convOffered.exchange(kernel);
    if (before != noOffer()) freeConvKernel(before);  // never taken by the audio thread
}

void Chain::takeOfferedConvolution() {
    if (convRetired.load(std::memory_order_acquire) != nullptr) return;  // last one not collected yet
    ConvKernel* k = convOffered.exchange(noOffer(), std::memory_order_acq_rel);
    if (k == noOffer()) return;
    if (k != nullptr && convKernelRate(k) != sr) {  // built for another rate: give it back
        convRetired.store(k, std::memory_order_release);
        return;
    }
    ConvKernel* old = conv;
    conv = k;
    convFresh = true;
    convLatency.store(convKernelLatency(k), std::memory_order_relaxed);
    if (old) convRetired.store(old, std::memory_order_release);
}

void Chain::runConv(float x[kMaxChannels], int n) {
    const float mix = convMix.next();
    if (conv == nullptr || (mix <= 0.0f && convMix.idle())) { convFresh = true; return; }
    if (convFresh) { convReset(conv); convFresh = false; }  // no stale audio from before
    float dry[kMaxChannels];
    for (int c = 0; c < n; c++) dry[c] = x[c];
    convProcessFrame(conv, x, n);
    for (int c = 0; c < n; c++) x[c] = dry[c] + mix * (x[c] - dry[c]);
}

void Chain::setParams(const Params& p) {
    const bool snapNow = first;  // the first call jumps straight to the values
    first = false;
    convMix.set(p.convOn ? 1.0f : 0.0f, snapNow);
    // Headphone EQ: redesign only the bands that changed (their state is kept, so no click).
    eqMix.set(p.eqOn ? 1.0f : 0.0f, snapNow);
    eqPreamp.set(clampf(p.eqPreampDb, -30.0f, 10.0f), snapNow);
    const int count = std::clamp(p.eqBandCount, 0, kMaxEqBands);
    for (int i = 0; i < count; i++) {
        if (i >= eqCount || !(p.eqBands[i] == eqDesigned[i])) {
            if (i >= eqCount) eqFilters[i].reset();
            eqFilters[i].design(p.eqBands[i], sr);
            eqDesigned[i] = p.eqBands[i];
        }
    }
    eqCount = count;
    compMix.set(p.companderOn ? 1.0f : 0.0f, snapNow);
    bassMix.set(p.bassOn ? 1.0f : 0.0f, snapNow);
    impMix.set(p.impactOn ? 1.0f : 0.0f, snapNow);
    ratioMinusOne.set(clampf(p.expansionPercent, -kMaxExpansionPercent, kMaxExpansionPercent) / 100.0f, snapNow);
    transition.set(p.transitionDb, snapNow);
    hfTransition.set(p.hfTransitionDb, snapNow);
    bassRatio.set(clampf(p.bassPercent, 0.0f, 100.0f) / 100.0f * kMaxBassExtraRatio, snapNow);
    bassPivot.set(p.bassTransitionDb, snapNow);
    impactAmount.set(clampf(p.impactPercent, 0.0f, 100.0f) / 100.0f, snapNow);
    volumeDb.set(p.volumeDb, snapNow);
    lowVolume.set(clampf(p.lowVolumeDb, 0.0f, kMaxLowVolumeDb), snapNow);
    preGainDb.set(p.preGainDb, snapNow);
    vocalMix.set(p.vocalOn ? 1.0f : 0.0f, snapNow);
    presence.set(clampf(p.presencePercent, 0.0f, 100.0f) / 100.0f, snapNow);
    detail.set(clampf(p.detailPercent, 0.0f, 100.0f) / 100.0f, snapNow);
    air.set(clampf(p.airPercent, 0.0f, 100.0f) / 100.0f, snapNow);
    declipMix.set(p.declipOn ? 1.0f : 0.0f, snapNow);
    limiterMix.set(p.limiterOn && !p.boostOn ? 1.0f : 0.0f, snapNow);
    boostMix.set(p.boostOn ? 1.0f : 0.0f, snapNow);
    boostDb.set(p.boostOn ? clampf(p.boostDb, 0.0f, kMaxBoostDb) - p.preGainDb : 0.0f, snapNow);
    compareMix.set(p.compare ? 1.0f : 0.0f, snapNow);
    deltaMix.set(p.delta && !p.compare ? 1.0f : 0.0f, snapNow);
    if (p.deemphasis != deemphasisOn) {  // (per song, at its start: switched, not crossfaded)
        deemphasisOn = p.deemphasis;
        for (int c = 0; c < kMaxChannels; c++) deX[c] = deY[c] = 0;
    }
    harshMix.set(p.harshOn ? 1.0f : 0.0f, snapNow);
    harshAmount.set(clampf(p.harshPercent, 0.0f, 100.0f) / 100.0f, snapNow);
    deepBassMix.set(p.deepBassOn ? 1.0f : 0.0f, snapNow);
    deepBassAmount.set(clampf(p.deepBassPercent, 0.0f, 100.0f) / 100.0f, snapNow);
    crossfeedMix.set(p.crossfeed > 0 && chans == 2 ? 1.0f : 0.0f, snapNow);
    if (p.crossfeed > 0 && p.crossfeed != crossfeedLevel) setCrossfeedLevel(p.crossfeed);
    declip.setRepair(p.declipRepair);
    dynMeter.setGentle(p.gentleRating);
    if (p.impactReleaseMs != lastReleaseMs) {
        lastReleaseMs = p.impactReleaseMs;
        for (auto& t : trans) t.releaseC = onePole(0.001 * clampf(p.impactReleaseMs, 1.0f, 10000.0f) * t.releaseScale, sr);
    }
    // Accept the order only if it's a permutation of the processors.
    bool seen[kNumProcessors] = {};
    bool ok = true;
    for (int i = 0; i < kNumProcessors; i++) {
        const int v = p.order[i];
        if (v < 0 || v >= kNumProcessors || seen[v]) { ok = false; break; }
        seen[v] = true;
    }
    if (ok) {
        // Vocal & Detail Restoration first, the others in the given order.
        int k = 0;
        order[k++] = kVocal;
        for (int i = 0; i < kNumProcessors; i++) if (p.order[i] != kVocal) order[k++] = p.order[i];
    }
}

float Chain::levelOf(Detector& d, float meanSquareIn) {
    d.meanSquare += d.rmsC * (meanSquareIn - d.meanSquare);
    const float rmsDb = powerToDb(d.meanSquare + kDetectorFloor);
    d.levelDb += (rmsDb > d.levelDb ? d.attC : d.relC) * (rmsDb - d.levelDb);
    return d.levelDb;
}

float Chain::impactOf(Transient& t, float absIn, float amount) {
    t.fastEnv += (absIn > t.fastEnv ? t.fastAttC : t.fastRelC) * (absIn - t.fastEnv);
    const float fastDb = amplitudeToDb(t.fastEnv + kImpactEnvFloor);
    t.slowEnvDb += t.slowC * (fastDb - t.slowEnvDb);
    const float target = clampf(kImpactSensitivity * (fastDb - t.slowEnvDb - kImpactDeadbandDb), 0.0f, amount * kMaxImpactDb);
    t.gainDb += (target > t.gainDb ? t.gainAttC : t.releaseC) * (target - t.gainDb);  // ramped attack
    return t.gainDb;
}

void Chain::startDetector(Detector& d) {
    d.meanSquare = 0;
    d.levelDb = -200.0f;
    d.avgDb = -200.0f;
    d.heard = 0;
}

float Chain::averageOf(Detector& d, float levelDb, float& warm) const {
    if (levelDb > kPivotSilenceDb) {
        d.heard++;
        // A running mean while it's young, then a ~5 s average.
        const double seconds = levelDb > d.avgDb ? kPivotRiseSeconds : kPivotAverageSeconds;
        const float c = std::max((float) (1.0 / (seconds * sr)), 1.0f / (float) d.heard);
        d.avgDb += c * (levelDb - d.avgDb);
    }
    warm = std::min(1.0f, (float) d.heard / (float) (kPivotWarmSeconds * sr));
    return d.avgDb;
}

// Each processor: dry in x, processed back into x, crossfaded by its on/off mix. Stereo channels
// share one detector per band (linked), so the image doesn't shift.

void Chain::runCompander(float x[kMaxChannels], int n) {
    const float mix = compMix.next();
    const float r = ratioMinusOne.next(), pivot = transition.next(), hf = hfTransition.next();
    if (mix <= 0.0f && compMix.idle()) {
        if (!compFresh) { compFresh = true; for (float& v : m.companderDb) v = 0; }
        return;
    }
    if (compFresh) {
        compFresh = false;
        compSplit.reset();
        for (auto& d : compDet) startDetector(d);
    }
    float band[kMaxChannels][kBands];
    float ms[kBands] = {};
    for (int c = 0; c < n; c++) {
        compSplit.process(c, x[c], band[c]);
        for (int b = 0; b < kBands; b++) ms[b] += band[c][b] * band[c][b];
    }
    // Expansion restores less on songs that are already dynamic (compression is left as set).
    const float rEff = r > 0 ? r * std::min(dynMeter.micro(), dynMeter.macro()) : r;
    // Coupling applies to the music-driven part only; the Transition / HF Trim offsets are the
    // user's tone settings and stay as set.
    float dyn[kBands], warm[kBands], gain[kBands];
    for (int b = 0; b < kBands; b++) {
        const float level = levelOf(compDet[b], ms[b] / (float) n);
        const float avg = averageOf(compDet[b], level, warm[b]);
        // A band that hasn't heard music yet (warm 0, no average) counts as 0 dB, so coupling
        // never pulls its neighbours toward a meaningless value.
        dyn[b] = warm[b] * clampf(rEff * (level - avg), kMaxDownDb, kMaxUpDb);
    }
    coupleBands(dyn, kCoupleCompanderDb);
    for (int b = 0; b < kBands; b++) {
        const float offset = pivot + (b == kBands - 1 ? hf : 0.0f);
        const float db = clampf(dyn[b] - warm[b] * rEff * offset, kMaxDownDb, kMaxUpDb);
        gain[b] = dbToGain(db);
        m.companderDb[b] = mix * db;
    }
    for (int c = 0; c < n; c++) {
        float y = 0;
        for (int b = 0; b < kBands; b++) y += band[c][b] * gain[b];
        x[c] += mix * (y - x[c]);
    }
}

void Chain::runBass(float x[kMaxChannels], int n) {
    const float mix = bassMix.next();
    const float r = bassRatio.next(), pivot = bassPivot.next();
    if (mix <= 0.0f && bassMix.idle()) {
        if (!bassFresh) { bassFresh = true; m.bassDb = 0; }
        return;
    }
    if (bassFresh) {
        bassFresh = false;
        bassSplit.reset();
        startDetector(bassDet);
    }
    float low[kMaxChannels], high[kMaxChannels], ms = 0;
    for (int c = 0; c < n; c++) {
        bassSplit.split(c, x[c], low[c], high[c]);
        ms += low[c] * low[c];
    }
    const float level = levelOf(bassDet, ms / (float) n);
    float warm;
    const float avg = averageOf(bassDet, level, warm);
    const float rEff = r * std::min(dynMeter.micro(), dynMeter.macro());
    const float db = warm * clampf(rEff * (level - (avg + pivot)), kMaxDownDb, kMaxUpDb);
    const float g = dbToGain(db);
    m.bassDb = mix * db;
    for (int c = 0; c < n; c++) x[c] += mix * (low[c] * g + high[c] - x[c]);
}

void Chain::runImpact(float x[kMaxChannels], int n) {
    const float mix = impMix.next();
    const float amount = impactAmount.next();
    if (mix <= 0.0f && impMix.idle()) {
        if (!impFresh) { impFresh = true; for (float& v : m.impactDb) v = 0; }
        return;
    }
    if (impFresh) {
        impFresh = false;
        impSplit.reset();
        for (auto& t : trans) { t.fastEnv = 0; t.slowEnvDb = 0.0f; t.gainDb = 0; }  // slow starts high: no false boost
    }
    float band[kMaxChannels][kBands];
    float ab[kBands] = {};
    for (int c = 0; c < n; c++) {
        impSplit.process(c, x[c], band[c]);
        for (int b = 0; b < kBands; b++) ab[b] += std::fabs(band[c][b]);
    }
    // Punch is restored less where the song is already dynamic (punchy or wide-ranging).
    const float amountEff = amount * std::min(dynMeter.micro(), dynMeter.macro());
    float dbs[kBands], gain[kBands];
    for (int b = 0; b < kBands; b++) dbs[b] = impactOf(trans[b], ab[b] / (float) n, amountEff * kImpactBandAmount[b]);
    coupleBands(dbs, kCoupleImpactDb);
    for (int b = 0; b < kBands; b++) {
        gain[b] = dbToGain(dbs[b]);
        m.impactDb[b] = mix * dbs[b];
    }
    for (int c = 0; c < n; c++) {
        float y = 0;
        for (int b = 0; b < kBands; b++) y += band[c][b] * gain[b];
        x[c] += mix * (y - x[c]);
    }
}

// One sample of the Air stage's harmonics at twice the sample rate. The source band (above ~9 kHz,
// or above half a lossy cutoff) is normalised by its own level, turned into clean 2nd and 3rd
// harmonics (Chebyshev T2, T3: a sine in gives exactly 2f and 3f out), scaled back to ~-10 dB below
// the source, and highpassed at the fill frequency (the cutoff, or 18 kHz on a full-range source)
// so they only land where the codec left nothing. Then the anti-aliasing lowpass. (The linear
// treble lift is added at the normal rate instead: through these filters it would arrive late and
// partly cancel the treble it lifts.)
float Chain::airSubSample(float x, float amount) {
    const float x2 = voc.up2.process(voc.up1.process(x));
    voc.airHp2 += airC2 * (x2 - voc.airHp2);
    const float high = x2 - voc.airHp2;
    const float a = std::fabs(high);
    voc.airEnv += (a > voc.airEnv ? airEnvAttC : airEnvRelC) * (a - voc.airEnv);
    const float peak = voc.airEnv * 1.5707963f + 1.0e-9f;  // mean |sine| x pi/2 = its peak
    const float u = clampf(high / peak, -1.0f, 1.0f);
    const float harmonics = 0.5f * (2.0f * u * u - 1.0f) + 0.5f * u * (4.0f * u * u - 3.0f);
    const float fill = voc.fill2.process(voc.fill1.process(harmonics * peak * kHarmonicLevel * amount));
    return voc.down2.process(voc.down1.process(fill));
}

void Chain::runVocal(float x[kMaxChannels], int n) {
    const float mix = vocalMix.next();
    // Presence (attack lift) and Detail (quiet-passage lift) are dynamics effects: they follow the
    // song's restore amount too. Air is a treble effect and stays as set.
    const float restore = std::min(dynMeter.micro(), dynMeter.macro());
    const float p = presence.next() * restore, d = detail.next() * restore, a = air.next();
    if (mix <= 0.0f && vocalMix.idle()) {
        if (!vocFresh) { vocFresh = true; m.vocalDb = 0; }
        return;
    }
    if (vocFresh) {
        vocFresh = false;
        voc.reset();
        voc.envFast = voc.envSlow = 1.0f;  // starts at full scale and settles: no false attack or lift
    }
    const float l = x[0], r = n > 1 ? x[1] : x[0];
    const float mid = 0.5f * (l + r), side = 0.5f * (l - r);

    // Lossy source: Air's harmonics come from the octave below the cutoff, filling above it.
    cutoffDet.process(mid);
    const float cut = cutoffDet.cutoffHz();
    if (cut != lastCutoff) {
        lastCutoff = cut;
        const double fh = cut > 0 ? std::min(kAirHz, std::max(kMinHarmonicHz, 0.5 * cut)) : kAirHz;
        airC2Target = onePoleHz(fh, 2.0 * sr);
        const double fill = cut > 0 ? cut : kLosslessFillHz;
        voc.fill1.setupHighpass(fill, 2.0 * sr, kButterQ1);
        voc.fill2.setupHighpass(fill, 2.0 * sr, kButterQ2);
    }
    airC2 += airSlewC * (airC2Target - airC2);

    // Vocal band of the mid signal (the phantom centre, where a lead vocal sits).
    voc.lp += vocLowC * (mid - voc.lp);
    voc.bp += vocHighC * ((mid - voc.lp) - voc.bp);
    const float band = voc.bp;

    const float ab = std::fabs(band);
    voc.envFast = ab > voc.envFast ? attFast * voc.envFast + (1.0f - attFast) * ab
                                   : relFast * voc.envFast + (1.0f - relFast) * ab;
    voc.envSlow = ab > voc.envSlow ? attSlow * voc.envSlow + (1.0f - attSlow) * ab
                                   : relSlow * voc.envSlow + (1.0f - relSlow) * ab;

    // Presence: consonants and attacks (fast envelope above the slow one).
    const float transientGain = 1.0f + std::max(0.0f, voc.envFast - voc.envSlow) * p * kPresenceTransientGain;
    // Detail: lift the band when it's quiet; nothing at full level, so peaks aren't pushed up.
    float lift = 1.0f;
    if (voc.envSlow > kDetailFloor && voc.envSlow < kDetailCeiling)
        lift += d * kDetailMaxLift * (1.0f - voc.envSlow / kDetailCeiling);
    voc.gain = transientGain * lift;

    // Air: the treble lift (the linear part of the saturation) at this rate, plus the harmonics at
    // 2x: the input sample (x2 for the zero-stuffing), then a zero, whose output decimation drops.
    voc.airHp += airC * (mid - voc.airHp);
    float airOut = (kAirDrive - 1.0f) * (mid - voc.airHp) * a * kAirMax;
    airOut += airSubSample(mid * 2.0f, a);
    airSubSample(0.0f, a);

    const float outMid = mid + band * (voc.gain - 1.0f) * (0.5f + 0.5f * p) + airOut;
    // The side gets the same vocal-band gain and treble lift: lifting the mid alone narrowed the
    // stereo image (-0.65 dB side/mid on the user's songs).
    float outSide = side;
    if (n > 1) {
        voc.sideLp += vocLowC * (side - voc.sideLp);
        voc.sideBp += vocHighC * ((side - voc.sideLp) - voc.sideBp);
        voc.sideAirHp += airC * (side - voc.sideAirHp);
        outSide += voc.sideBp * (voc.gain - 1.0f) * (0.5f + 0.5f * p) + (kAirDrive - 1.0f) * (side - voc.sideAirHp) * a * kAirMax;
    }
    if (n > 1) {
        x[0] += mix * ((outMid + outSide) - x[0]);
        x[1] += mix * ((outMid - outSide) - x[1]);
    } else {
        x[0] += mix * (outMid - x[0]);
    }
}

void Chain::setupDeemphasis() {
    // H(s) = (1 + s t2) / (1 + s t1), t1 = 50 us (pole, 3183 Hz), t2 = 15 us (zero, 10610 Hz): -10.5
    // dB at the top. A first-order bilinear can't follow it near 44.1 kHz's Nyquist (0.9 dB off at
    // best), so CD (and DAT) rates use a pole and zero fitted to the curve over 20 Hz - 20 kHz
    // (within 0.05 / 0.10 dB); higher rates (rips upsampled after pressing) a bilinear warped at
    // 11.25 kHz (within 0.3 dB).
    if (std::fabs(sr - 44100.0) < 1.0) { deA0 = 0.4614432779f; deA1 = -0.0918329429f; deB1 = -0.6303896650f; return; }
    if (std::fabs(sr - 48000.0) < 1.0) { deA0 = 0.4471633633f; deA1 = -0.0964136609f; deB1 = -0.6492502976f; return; }
    const double wm = 2.0 * kPi * 11250.0, c = wm / std::tan(wm / (2.0 * sr));
    const double wp = 1.0 / 50e-6, wz = 1.0 / 15e-6;
    const double b0 = 1.0 + c / wz, b1 = 1.0 - c / wz, a0 = 1.0 + c / wp, a1 = 1.0 - c / wp;
    deA0 = (float) (b0 / a0);
    deA1 = (float) (b1 / a0);
    deB1 = (float) (a1 / a0);
}

void kWeightingCoeffs(double sr, double shelf[5], double hp[5]) {
    // BS.1770's two stages for any sample rate (as libebur128 / pyloudnorm derive them): b0 b1 b2 a1 a2.
    {
        const double f0 = 1681.974450955533, gDb = 3.999843853973347, q = 0.7071752369554196;
        const double k = std::tan(kPi * f0 / sr), vh = std::pow(10.0, gDb / 20.0), vb = std::pow(vh, 0.4996667741545416);
        const double a0 = 1.0 + k / q + k * k;
        shelf[0] = (vh + vb * k / q + k * k) / a0;
        shelf[1] = 2.0 * (k * k - vh) / a0;
        shelf[2] = (vh - vb * k / q + k * k) / a0;
        shelf[3] = 2.0 * (k * k - 1.0) / a0;
        shelf[4] = (1.0 - k / q + k * k) / a0;
    }
    {
        const double f0 = 38.13547087602444, q = 0.5003270373238773;
        const double k = std::tan(kPi * f0 / sr), a0 = 1.0 + k / q + k * k;
        hp[0] = 1.0; hp[1] = -2.0; hp[2] = 1.0;  // libebur128's numerator (BS.1770's -0.691 assumes it)
        hp[3] = 2.0 * (k * k - 1.0) / a0;
        hp[4] = (1.0 - k / q + k * k) / a0;
    }
}

void Chain::setupKWeighting() {
    double sc[5], hc[5];
    kWeightingCoeffs(sr, sc, hc);
    KWeight shelf, hp;
    shelf.b0 = (float) sc[0]; shelf.b1 = (float) sc[1]; shelf.b2 = (float) sc[2]; shelf.a1 = (float) sc[3]; shelf.a2 = (float) sc[4];
    hp.b0 = (float) hc[0]; hp.b1 = (float) hc[1]; hp.b2 = (float) hc[2]; hp.a1 = (float) hc[3]; hp.a2 = (float) hc[4];
    kwEngShelf = kwOrigShelf = shelf;
    kwEngHp = kwOrigHp = hp;
}

void Chain::matchPhase(float dry[kMaxChannels]) {
    // Each band-splitting processor that runs shifts the phase like its crossovers' allpasses (its
    // bands sum back to exactly that); the same, crossfaded by its on/off mix.
    auto stage = [&](bool running, bool& on, LR4* aps, int count, float mix) {
        if (!running) { on = false; return; }
        if (!on) { for (int k = 0; k < count; k++) aps[k].reset(); on = true; }
        for (int c = 0; c < chans; c++) {
            float y = dry[c];
            for (int k = 0; k < count; k++) y = aps[k].allpass(c, y);
            dry[c] += mix * (y - dry[c]);
        }
    };
    stage(!compFresh, dryCompOn, dryComp, kBands - 1, compMix.value());
    stage(!impFresh, dryImpOn, dryImp, kBands - 1, impMix.value());
    stage(!bassFresh, dryBassOn, &dryBass, 1, bassMix.value());
}

void Chain::setCrossfeedLevel(int level) {
    // bs2b's presets: Low = Jan Meier (650 Hz, 9.5 dB), Medium = Chu Moy (700 Hz, 6 dB), High =
    // bs2b's default (700 Hz, 4.5 dB): how much quieter the crossfed lows are than the direct ones.
    static constexpr float kHz[] = {650.0f, 700.0f, 700.0f}, kFeedDb[] = {9.5f, 6.0f, 4.5f};
    crossfeedLevel = std::clamp(level, 1, 3);
    const double fcLo = kHz[crossfeedLevel - 1], feed = kFeedDb[crossfeedLevel - 1];
    const double gbLo = feed * -5.0 / 6.0 - 3.0, gbHi = feed / 6.0 - 3.0;
    const double gLo = std::pow(10.0, gbLo / 20.0), gHi = 1.0 - std::pow(10.0, gbHi / 20.0);
    const double fcHi = fcLo * std::pow(2.0, (gbLo - 20.0 * std::log10(gHi)) / 12.0);
    double x = std::exp(-2.0 * kPi * fcLo / sr);
    xfB1Lo = (float) x;
    xfA0Lo = (float) (gLo * (1.0 - x));
    x = std::exp(-2.0 * kPi * fcHi / sr);
    xfB1Hi = (float) x;
    xfA0Hi = (float) (1.0 - gHi * (1.0 - x));
    xfA1Hi = (float) -x;
    xfGain = (float) (1.0 / (1.0 - gHi + gLo));  // a mono signal comes out at its own level
}

void Chain::runCrossfeed(float x[kMaxChannels], int n) {
    const float mix = crossfeedMix.next();
    if (n < 2 || (mix <= 0.0f && crossfeedMix.idle())) { crossfeedFresh = true; return; }
    if (crossfeedFresh) {
        crossfeedFresh = false;
        for (int c = 0; c < kMaxChannels; c++) { xfLo[c] = xfHi[c] = 0; xfPrev[c] = x[c]; }
    }
    for (int c = 0; c < 2; c++) {
        xfLo[c] = xfA0Lo * x[c] + xfB1Lo * xfLo[c];
        xfHi[c] = xfA0Hi * x[c] + xfA1Hi * xfPrev[c] + xfB1Hi * xfHi[c];
        xfPrev[c] = x[c];
        snap(xfLo[c]);
        snap(xfHi[c]);
    }
    const float l = (xfHi[0] + xfLo[1]) * xfGain, r = (xfHi[1] + xfLo[0]) * xfGain;
    x[0] += mix * (l - x[0]);
    x[1] += mix * (r - x[1]);
}

/**
 * One gentle low shelf: ISO 226:2003's equal-loudness curves, taken from 80 phon down, are a shelf at
 * 155 Hz with Q 0.4 that rises 0.53 dB per dB of volume (within 0.3 dB of them from 30 Hz to 5 kHz down
 * to 24 dB below; their small rise above 8 kHz is left out).
 */
void Chain::designLowVolume(float db) {
    const float A = std::pow(10.0f, db / 40.0f), k = 1.0f / 0.4f;
    const float g = (float) (std::tan(kPi * 155.0 / sr) / std::sqrt((double) A));
    lvA1 = 1.0f / (1.0f + g * (g + k));
    lvA2 = g * lvA1;
    lvA3 = g * lvA2;
    lvM1 = k * (A - 1.0f);
    lvM2 = A * A - 1.0f;
    lvGain = 1.0f / (A * A);
}

void Chain::runLowVolume(float x[kMaxChannels], int n) {
    const float db = lowVolume.next();
    if (db <= 0 && lowVolume.idle()) { lowVolumeOn = false; return; }
    if (!lowVolumeOn) {
        lowVolumeOn = true;
        lvCount = 0;
        for (int c = 0; c < kMaxChannels; c++) lvZ1[c] = lvZ2[c] = 0;
        designLowVolume(db);
    } else if (!lowVolume.idle() || lvCount > 0) {  // moving (and once more when it has arrived)
        if (++lvCount >= 16) { designLowVolume(db); lvCount = lowVolume.idle() ? 0 : 1; }
    }
    for (int c = 0; c < n; c++) {
        const float v3 = x[c] - lvZ2[c];
        const float v1 = lvA1 * lvZ1[c] + lvA2 * v3;
        const float v2 = lvZ2[c] + lvA2 * lvZ1[c] + lvA3 * v3;
        lvZ1[c] = 2.0f * v1 - lvZ1[c];
        lvZ2[c] = 2.0f * v2 - lvZ2[c];
        snap(lvZ1[c]);
        snap(lvZ2[c]);
        x[c] = lvGain * (x[c] + lvM1 * v1 + lvM2 * v2);
    }
}

void Chain::process(float* data, int frames) {
    takeOfferedConvolution();  // a new convolution kernel, if one was handed over
    float peak = 0, minGain = 1;
    // Off and settled: skipped, and started fresh (silent delay line) when switched on again.
    const bool declipRuns = declipMix.targetValue() > 0 || !declipMix.idle();
    const bool limiterRuns = limiterMix.targetValue() > 0 || !limiterMix.idle();
    if (!declipRuns) declipFresh = true;
    else if (declipFresh) { declip.reset(); declipFresh = false; }
    if (!limiterRuns) limiterFresh = true;
    else if (limiterFresh) { limiter.reset(); limiterFresh = false; }
    if (limiterRuns && limiterSeedPending) { limiter.seedHold(limiterSeed); limiterSeedPending = false; }
    const bool boostRuns = boostMix.targetValue() > 0 || !boostMix.idle() || !boostDb.idle();
    if (!boostRuns) boostFresh = true;
    else if (boostFresh) { boostLimiter.reset(); boostFresh = false; }
    const float matchGain = dbToGain(compareDb);  // (per call: it moves over seconds)
    for (int i = 0; i < frames; i++) {
        float* f = data + (long) i * chans;
        float x[kMaxChannels] = {f[0], chans > 1 ? f[1] : 0.0f};
        if (deemphasisOn) {  // a pre-emphasised CD: its treble boost undone, before anything hears it
            for (int c = 0; c < chans; c++) {
                const float y = deA0 * x[c] + deA1 * deX[c] - deB1 * deY[c];
                deX[c] = x[c];
                deY[c] = y;
                snap(deY[c]);
                x[c] = y;
            }
        }
        // The untouched input, delayed as much as the De-clipper delays the engine while it runs.
        float orig[kMaxChannels] = {};
        {
            float* slot = cmpRing.data() + (size_t) cmpPos * chans;
            const int back = declipRuns ? cmpLen - 1 : 0;
            const float* from = cmpRing.data() + (size_t) ((cmpPos + cmpLen - back) % cmpLen) * chans;
            for (int c = 0; c < chans; c++) slot[c] = x[c];
            for (int c = 0; c < chans; c++) orig[c] = from[c];
            cmpPos = (cmpPos + 1) % cmpLen;
        }
        // Pre-gain: headroom before anything raises the level (identical samples stay identical,
        // so the De-clipper still finds clips).
        const float pre = dbToGain(preGainDb.next());
        if (pre != 1.0f) for (int c = 0; c < chans; c++) x[c] *= pre;
        dynMeter.frame(x, chans);
        if (declipRuns) {  // first: repair the waveform before anything else works on it
            const float d = declipMix.next();
            for (int c = 0; c < chans; c++) {
                const float y = declip.process(c, x[c]);
                x[c] = d >= 1.0f ? y : x[c] + d * (y - x[c]);  // fully on: exactly the de-clipper's output
            }
            declip.endFrame();
        }
        for (int slot = 0; slot < kNumProcessors; slot++) {
            switch (order[slot]) {
                case kCompander: runCompander(x, chans); break;
                case kBass: runBass(x, chans); break;
                case kImpact: runImpact(x, chans); break;
                case kVocal: runVocal(x, chans); break;
            }
        }
        runDeepBass(x, chans);
        runHarshness(x, chans);
        // Hold to hear the changes: the engine's output minus the input as it would come out of an
        // engine that changes nothing (Pre-gain, the De-clipper's delay, the band splits' phase).
        {
            const float dm = deltaMix.next();
            if (dm > 0 || !deltaMix.idle()) {
                float dry[kMaxChannels] = {orig[0] * pre, orig[1] * pre};
                matchPhase(dry);
                for (int c = 0; c < chans; c++) x[c] += dm * ((x[c] - dry[c]) - x[c]);
            } else {
                dryCompOn = dryImpOn = dryBassOn = false;  // (started fresh when next held)
            }
        }
        runCrossfeed(x, chans);  // headphones: before their EQ
        runEq(x, chans);    // headphone correction last, before volume and the limiter
        runConv(x, chans);  // (convolution EQ right after the parametric one)
        // Hold-to-compare: the input, untouched by the engine, crossfeed and the EQs, at their
        // loudness instead. Both loudnesses are measured all the time.
        {
            float e = 0, o = 0;
            for (int c = 0; c < chans; c++) {
                const float ke = kwEngHp.process(c, kwEngShelf.process(c, x[c]));
                const float ko = kwOrigHp.process(c, kwOrigShelf.process(c, orig[c]));
                e += ke * ke;
                o += ko * ko;
            }
            if (deltaMix.value() <= 0) {  // (not while the changes play instead of the music)
                engPower += loudC * (e - engPower);
                origPower += loudC * (o - origPower);
            }
            const float cm = compareMix.next();
            if (cm > 0) for (int c = 0; c < chans; c++) x[c] += cm * (matchGain * orig[c] - x[c]);
        }
        runLowVolume(x, chans);
        const float vol = dbToGain(volumeDb.next());
        for (int c = 0; c < chans; c++) x[c] *= vol;
        if (limiterRuns) {
            const float l = limiterMix.next();
            float y[kMaxChannels] = {x[0], x[1]};
            const float g = limiter.process(y);
            for (int c = 0; c < chans; c++) x[c] = l >= 1.0f ? y[c] : x[c] + l * (y[c] - x[c]);
            minGain = std::min(minGain, 1.0f - l * (1.0f - g));
        }
        if (boostRuns) {
            const float l = boostMix.next(), boost = dbToGain(boostDb.next());
            for (int c = 0; c < chans; c++) x[c] *= boost;
            float y[kMaxChannels] = {x[0], x[1]};
            const float g = boostLimiter.process(y);
            for (int c = 0; c < chans; c++) x[c] = l >= 1.0f ? y[c] : x[c] + l * (y[c] - x[c]);
            minGain = std::min(minGain, 1.0f - l * (1.0f - g));
        }
        for (int c = 0; c < chans; c++) {
            f[c] = x[c];
            peak = std::max(peak, std::fabs(x[c]));
        }
    }
    if (frames > 0) {
        const double seconds = frames / sr;
        const float runs = (float) declip.takeRepaired() / chans;  // per channel
        declipRate += (float) (1.0 - std::exp(-seconds)) * ((float) (runs / seconds) - declipRate);
        if (!declipRuns) declipRate = 0;
    }
    m.declipPerSecond = declipRate;
    m.limiterDb = amplitudeToDb(minGain);
    m.restoreAmount = dynMeter.measured();  // (not the fade-in: the screen says what the song gets)
    if (origPower > 1e-12 && engPower > 1e-12)  // (silence: keep the last match)
        compareDb = clampf((float) (10.0 * std::log10(engPower / origPower)), kCompareMinDb, kCompareMaxDb);
    m.compareDb = compareDb;
    m.harshDb = harshFresh ? 0.0f : harshMix.value() * harsh.shownDb();
    m.deepBassDb = deepBassFresh ? kDeepBassNone : std::max(kDeepBassNone, amplitudeToDb(deepBassMix.value() * deepBass.fill() + 1.0e-6f));
    compSplit.snapToZero();
    impSplit.snapToZero();
    bassSplit.snapToZero();
    for (float* v : {&voc.lp, &voc.bp, &voc.sideLp, &voc.sideBp, &voc.sideAirHp, &voc.envFast, &voc.envSlow, &voc.airHp, &voc.airHp2}) snap(*v);
    voc.up1.snapToZero(); voc.up2.snapToZero(); voc.down1.snapToZero(); voc.down2.snapToZero();
    voc.fill1.snapToZero(); voc.fill2.snapToZero(); snap(voc.airEnv);
    for (int i = 0; i < eqCount; i++)
        for (int c = 0; c < kMaxChannels; c++) {
            if (std::fabs(eqFilters[i].z1[c]) < 1e-30) eqFilters[i].z1[c] = 0;
            if (std::fabs(eqFilters[i].z2[c]) < 1e-30) eqFilters[i].z2[c] = 0;
        }
    for (KWeight* k : {&kwEngShelf, &kwEngHp, &kwOrigShelf, &kwOrigHp})
        for (int c = 0; c < kMaxChannels; c++) { snap(k->z1[c]); snap(k->z2[c]); }
    m.vocalDb = vocFresh ? 0.0f : vocalMix.value() * amplitudeToDb(voc.gain);
    m.airCutoffHz = cutoffDet.cutoffHz();
    m.outputPeak = peak;
}

}  // namespace allmeyn::dsp
