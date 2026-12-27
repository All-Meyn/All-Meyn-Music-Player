// Host tests for the DSP chain (app/src/main/cpp/dsp). Modelled on Tetra-Expand's DspTests.
#include <string>
#include "dsp_chain.h"
#include "song_analysis.h"

#include <algorithm>
#include <cmath>
#include <thread>
#include <atomic>
#include <cstdio>
#include <vector>

using namespace allmeyn::dsp;

static int failures = 0;
static void check(bool ok, const char* what, double v) {
    std::printf("%s  %-62s (%.3f)\n", ok ? "PASS" : "FAIL", what, v);
    if (!ok) failures++;
}

static const double SR = 48000.0;
static const double PI = 3.14159265358979323846;

/** Stereo sine at [rmsDb] dBFS RMS, [seconds] long. */
static std::vector<float> sine(double hz, double rmsDb, double seconds) {
    const int n = (int) (SR * seconds);
    const double amp = std::pow(10.0, rmsDb / 20.0) * std::sqrt(2.0);
    std::vector<float> v(2 * n);
    for (int i = 0; i < n; i++) v[2 * i] = v[2 * i + 1] = (float) (amp * std::sin(2 * PI * hz * i / SR));
    return v;
}

static float dbToGainTest(float db) { return std::pow(10.0f, db / 20.0f); }

static double rmsDb(const std::vector<float>& v, double fromSec, double toSec) {
    const int a = (int) (fromSec * SR), b = (int) (toSec * SR);
    double s = 0;
    for (int i = a; i < b; i++) s += (double) v[2 * i] * v[2 * i];
    return 10.0 * std::log10(s / (b - a) + 1e-30);
}

static std::vector<float> run(Params p, std::vector<float> in, int block = 512) {
    Chain c(SR, 2);
    c.setParams(p);
    for (size_t i = 0; i < in.size(); i += 2 * block) {
        const int frames = (int) std::min<size_t>(block, (in.size() - i) / 2);
        c.process(in.data() + i, frames);
    }
    return in;
}

/** Seconds until restoring has faded in at the start of a song (8 s of music, see the chain). */
static const double WARM = 9.0;

/** Steady-state gain (dB) of a tone through the chain, once restoring has faded in. */
static double gainDb(Params p, double hz, double level) {
    auto in = sine(hz, level, WARM + 2.0);
    auto out = run(p, in);
    return rmsDb(out, WARM + 1.0, WARM + 2.0) - rmsDb(in, WARM + 1.0, WARM + 2.0);
}

#include <complex>
#include <functional>

/** In-place radix-2 FFT (inverse when inv). */
static void fft(std::vector<std::complex<double>>& a, bool inv) {
    const size_t n = a.size();
    for (size_t i = 1, j = 0; i < n; i++) {
        size_t bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) std::swap(a[i], a[j]);
    }
    for (size_t len = 2; len <= n; len <<= 1) {
        const double ang = 2 * PI / len * (inv ? 1 : -1);
        const std::complex<double> wl(std::cos(ang), std::sin(ang));
        for (size_t i = 0; i < n; i += len) {
            std::complex<double> w(1);
            for (size_t k = 0; k < len / 2; k++) {
                const auto u = a[i + k], v = a[i + k + len / 2] * w;
                a[i + k] = u + v;
                a[i + k + len / 2] = u - v;
                w *= wl;
            }
        }
    }
}

/**
 * Stereo (identical channels) noise whose amplitude spectrum follows [shape](Hz), ~0.1 RMS, plus
 * a -100 dBFS white floor: Hann-windowed random-phase frames, 50 % overlap-add.
 */
static std::vector<float> shapedNoise(const std::function<double(double)>& shape, double sr, double seconds, unsigned seed) {
    const int n = 8192, hop = n / 2, total = (int) (sr * seconds);
    std::vector<double> mono(total + n, 0.0);
    unsigned s = seed * 2654435761u + 1;
    auto rnd = [&] { s = s * 1664525u + 1013904223u; return (s >> 8) / 16777216.0; };
    std::vector<std::complex<double>> spec(n);
    for (int start = 0; start < total; start += hop) {
        for (int k = 0; k < n; k++) spec[k] = 0;
        for (int k = 1; k < n / 2; k++) {
            const double m = shape(k * sr / n), ph = 2 * PI * rnd();
            spec[k] = std::polar(m, ph);
            spec[n - k] = std::conj(spec[k]);
        }
        fft(spec, true);
        for (int i = 0; i < n; i++) mono[start + i] += spec[i].real() * (0.5 - 0.5 * std::cos(2 * PI * i / n));
    }
    double rms = 0;
    for (int i = 0; i < total; i++) rms += mono[i] * mono[i];
    rms = std::sqrt(rms / total);
    std::vector<float> v(2 * (size_t) total);
    for (int i = 0; i < total; i++) {
        const float x = (float) (0.1 * mono[i] / rms + 1e-5 * (2 * rnd() - 1) * 1.732);
        v[2 * i] = v[2 * i + 1] = x;
    }
    return v;
}

int main() {
    // 1. Everything off: bit-exact pass-through.
    {
        auto in = sine(1000, -12, 0.5);
        auto out = run(Params {}, in);
        double maxDiff = 0;
        for (size_t i = 0; i < in.size(); i++) maxDiff = std::fmax(maxDiff, std::fabs(out[i] - in[i]));
        check(maxDiff == 0.0, "all processors off: output identical to input", maxDiff);
    }

    // 2. Neutral settings with every processor on: bands sum back flat (allpass only).
    {
        Params p; p.companderOn = p.bassOn = p.impactOn = p.vocalOn = true;
        p.expansionPercent = 0; p.bassPercent = 0; p.impactPercent = 0;
        p.presencePercent = p.detailPercent = p.airPercent = 0;
        double worst = 0;
        for (double hz : {40.0, 150.0, 400.0, 1000.0, 3000.0, 6000.0, 15000.0}) worst = std::fmax(worst, std::fabs(gainDb(p, hz, -20)));
        check(worst < 0.05, "neutral chain is flat 40 Hz - 15 kHz (max |dB|)", worst);
    }

    // 3/4. Expansion and compression follow each band's own average level in the song: a steady
    // tone sits at its average, so it's only changed by the Transition offset (gain = ratio x
    // (level - (average + offset))), whatever its level. (A tone also leaks into neighbouring bands,
    // which see it lower and their own average lower by the same amount: same gain.)
    const double hz = 387;
    for (double level : {-10.0, -30.0}) {
        Params p; p.companderOn = true; p.expansionPercent = 50; p.transitionDb = -10;  // pivot 10 dB under the average
        const double got = gainDb(p, hz, level);
        check(std::fabs(got - 5.0) < 0.3, level > -20 ? "expansion 50 %, pivot -10 dB: steady tone +5 dB (at -10 dBFS)" : "...and the same at -30 dBFS", got);
    }
    {
        Params p; p.companderOn = true; p.expansionPercent = -50; p.transitionDb = -10;
        const double got = gainDb(p, hz, -20);
        check(std::fabs(got + 5.0) < 0.3, "compression -50 %, pivot -10 dB: steady tone -5 dB", got);
        Params z = p; z.transitionDb = 0;
        check(std::fabs(gainDb(z, hz, -20)) < 0.3, "pivot at the average: a steady tone is left as it is", gainDb(z, hz, -20));
    }
    // Dynamics: a tone that drops 12 dB is pushed further down while it's below its average
    // (expansion deepens the quiet moments), recovering over seconds; a tone that jumps up 12 dB
    // is not lifted (the average follows it up at once: peaks need no headroom).
    {
        Params p; p.companderOn = true; p.expansionPercent = 50;
        auto in = sine(hz, -18, 9.0);
        for (int i = (int) (6 * SR); i < (int) (9 * SR); i++) { in[2 * i] *= 0.25f; in[2 * i + 1] *= 0.25f; }
        auto out = run(p, in);
        const double dip = (rmsDb(out, 6.6, 7.0) - rmsDb(in, 6.6, 7.0)) - (rmsDb(out, 5.0, 5.8) - rmsDb(in, 5.0, 5.8));
        check(dip < -4 && dip > -6.5, "expansion 50 %: a -12 dB drop is pushed down about 0.5 x 12 dB (0.6-1 s after)", dip);
        auto up = sine(hz, -30, 8.0);
        for (int i = (int) (6 * SR); i < (int) (8 * SR); i++) { up[2 * i] *= 4; up[2 * i + 1] *= 4; }
        auto outUp = run(p, up);
        const double lift = (rmsDb(outUp, 6.05, 6.3) - rmsDb(up, 6.05, 6.3)) - (rmsDb(outUp, 5.0, 5.8) - rmsDb(up, 5.0, 5.8));
        check(std::fabs(lift) < 0.5, "expansion 50 %: a +12 dB jump isn't lifted above the original", lift);
    }
    // A band coming in after a quiet intro doesn't make the held limiter turn the song down
    // (the user's settings on a Journey-like song at 88.2 kHz used to hold -11.4 dB).
    {
        const double sr = 88200;
        const int n = (int) (sr * 24);
        std::vector<float> song(2 * n);
        unsigned seed = 9;
        auto rnd = [&] { seed = seed * 1664525u + 1013904223u; return (seed >> 8) / 16777216.0 - 0.5; };
        double v1 = 0, v2 = 0;
        for (int i = 0; i < n; i++) {
            const double t = i / sr, band = t > 12 ? 1.0 : 0.0, tk = std::fmod(t, 0.5);
            const double synth = 0.12 * std::sin(2 * PI * 220 * t) * std::sin(2 * PI * 0.5 * t) + 0.08 * std::sin(2 * PI * 330 * t);
            const double kick = band * 0.7 * std::exp(-tk / 0.12) * std::sin(2 * PI * (55 + 30 * std::exp(-tk * 30)) * tk);
            v1 = 0.97 * v1 + 0.03 * rnd() * 3.4; v2 = 0.6 * v2 + 0.4 * v1;
            song[2 * i] = song[2 * i + 1] = (float) (std::tanh((synth + kick + band * 0.25 * std::sin(2 * PI * 82 * t) + band * (v1 - v2) * 3.0) * 1.3) * 0.95);
        }
        Params p; p.preGainDb = -6; p.limiterOn = true; p.declipOn = true; p.companderOn = true; p.expansionPercent = 33;
        p.vocalOn = true; p.detailPercent = 60; p.bassOn = true; p.bassTransitionDb = 1.5f; p.impactOn = true; p.impactPercent = 30;
        Chain c(sr, 2);
        c.setParams(p);
        float held = 0;
        for (int i = 0; i < n; i += 1024) { c.process(song.data() + 2 * i, std::min(1024, n - i)); held = std::fmin(held, c.meters().limiterDb); }
        check(held > -1.0f, "a band entering after a quiet intro: the limiter holds (next to) nothing", held);
    }
    // ...and the tonal balance of a song is kept, dark or bright, quiet or loud.
    {
        Params p; p.companderOn = p.bassOn = true;
        for (double tilt : {-6.0, 3.0}) for (double scale : {0.05, 0.5}) {
            auto in = shapedNoise([&](double f) { return std::pow(f / 1000.0, (tilt - 3) / 6.0) * (f < 20 ? 0 : 1); }, SR, 6.0, (unsigned) (tilt + 10));
            for (auto& v : in) v *= (float) scale;
            auto out = run(p, in);
            double worst = 0;
            const double total = rmsDb(out, 2, 6) - rmsDb(in, 2, 6);
            for (double f : {60.0, 400.0, 2500.0, 10000.0}) {
                // band level via a narrow one-pole bandpass pair around f
                auto bandRms = [&](const std::vector<float>& v) {
                    const double a1 = std::exp(-2 * PI * f * 0.7 / SR), a2 = std::exp(-2 * PI * f * 1.4 / SR);
                    double h = 0, hp = 0, l = 0, e = 0; int cnt = 0;
                    for (size_t i = 0; i < v.size() / 2; i++) {
                        const double x = v[2 * i];
                        h = a1 * (h + x - hp); hp = x; l = (1 - a2) * h + a2 * l;
                        if (i > 2 * SR) { e += l * l; cnt++; }
                    }
                    return 10 * std::log10(e / cnt);
                };
                worst = std::fmax(worst, std::fabs(bandRms(out) - bandRms(in) - total));
            }
            check(worst < 1.0, "compressor/expander + bass keep a song's tonal balance (max dB off, per band)", worst);
        }
    }
    // 5. Gain limits: upward capped at +12 dB.
    {
        Params p; p.companderOn = true; p.expansionPercent = -50; p.transitionDb = 40;
        const double got = gainDb(p, hz, -30);
        check(got < 12.3 && got > 10.5, "upward gain capped at +12 dB", got);
    }
    // 6. HF Transition only moves the top band.
    {
        Params a; a.companderOn = true; a.expansionPercent = 50;
        Params b = a; b.hfTransitionDb = 10;
        const double hfShift = gainDb(a, 12000, -20) - gainDb(b, 12000, -20);
        const double midShift = gainDb(a, hz, -20) - gainDb(b, hz, -20);
        check(std::fabs(hfShift - 5.0) < 0.5 && std::fabs(midShift) < 0.1, "HF Transition +10 dB lowers HF gain by 5 dB only", hfShift);
    }

    // 7. Bass Restoration: 100 % adds ratio +0.5 below 150 Hz around its own average; mids untouched.
    {
        Params p; p.bassOn = true; p.bassPercent = 100; p.bassTransitionDb = -10;
        const double got = gainDb(p, 50, -10);
        check(std::fabs(got - 5.0) < 0.6, "bass 100 %, pivot -10 dB: steady 50 Hz +5 dB", got);
        const double quiet = gainDb(p, 50, -30);
        check(std::fabs(quiet - 5.0) < 0.6, "...the same at -30 dBFS (follows the song)", quiet);
        check(std::fabs(gainDb(p, 2000, -10)) < 0.1, "bass restoration leaves 2 kHz alone", gainDb(p, 2000, -10));
    }

    // 8. Impact Restoration: no boost on steady tones, a boost on sudden attacks, capped.
    {
        Params p; p.impactOn = true; p.impactPercent = 100;
        check(std::fabs(gainDb(p, 1000, -20)) < 0.3, "impact: steady tone gets no boost", gainDb(p, 1000, -20));
        // the tone (restoring fades in), silence, then a burst: compare the burst's first 10 ms
        auto in = sine(1000, -20, WARM + 1.0);
        for (int i = (int) (WARM * SR); i < (int) ((WARM + 0.5) * SR); i++) in[2 * i] = in[2 * i + 1] = 0;
        Chain c(SR, 2); c.setParams(p);
        auto out = in; c.process(out.data(), (int) (out.size() / 2));
        const double boost = rmsDb(out, WARM + 0.501, WARM + 0.511) - rmsDb(in, WARM + 0.501, WARM + 0.511);
        // (the gain itself is capped at 12 dB, see the meter; a 10 ms window at the onset also
        // catches the filters' attack ringing, so allow a little over)
        check(boost > 3 && boost < 12.5, "impact 100 %: attack boosted (dB, about 12 max)", boost);
        double maxImp = 0;
        for (int b = 0; b < kBands; b++) maxImp = std::fmax(maxImp, c.meters().impactDb[b]);
        check(maxImp <= 12.0f, "impact meter never exceeds +12 dB", maxImp);
        Params half = p; half.impactPercent = 50;
        Chain c2(SR, 2); c2.setParams(half);
        auto out2 = in; c2.process(out2.data(), (int) (out2.size() / 2));
        const double boost2 = rmsDb(out2, WARM + 0.501, WARM + 0.511) - rmsDb(in, WARM + 0.501, WARM + 0.511);
        check(boost2 <= 6.5 && boost2 < boost - 4, "impact 50 %: boost about +6 dB at most", boost2);
    }

    // 8b. Impact doesn't distort a kick: a click-free 52 Hz kick gains (next to) no energy above
    // 300 Hz relative to its total (the instant 0.5 ms attack used to add +2.4 dB at 50 %).
    {
        const int n = (int) (SR * 3);
        std::vector<float> kick(2 * n);
        for (int i = 0; i < n; i++) {
            const double t = std::fmod(i / SR, 0.5), on = t < 0.004 ? 0.5 - 0.5 * std::cos(PI * t / 0.004) : 1;
            kick[2 * i] = kick[2 * i + 1] = (float) (0.5 * on * std::exp(-t / 0.15) * std::sin(2 * PI * 52 * t));
        }
        Params p; p.impactOn = true; p.impactPercent = 50;
        auto out = run(p, kick);
        auto hfShare = [&](const std::vector<float>& v) {
            const double a = std::exp(-2 * PI * 300 / SR);
            double s[4] = {}, pv[4] = {}, e = 0, tot = 0;
            for (int i = 0; i < n; i++) {
                double x = v[2 * i];
                tot += x * x;
                for (int k = 0; k < 4; k++) { const double o = a * (s[k] + x - pv[k]); pv[k] = x; s[k] = o; x = o; }
                e += x * x;
            }
            return 10 * std::log10(e / tot);
        };
        const double added = hfShare(out) - hfShare(kick);
        check(added < 0.0, "impact 50 %: no added distortion on a kick (dB above 300 Hz)", added);
        p.impactPercent = 100;
        auto out100 = run(p, kick);
        const double added100 = hfShare(out100) - hfShare(kick);
        check(added100 < 1.0, "impact 100 %: under 1 dB added above 300 Hz", added100);
    }

    // 9. Switching a processor on mid-tone doesn't click (crossfaded).
    {
        auto in = sine(1000, -12, 1.0);
        Chain c(SR, 2);
        Params p; c.setParams(p);
        auto out = in;
        const int half = (int) (out.size() / 4);
        c.process(out.data(), half);
        p.companderOn = true; p.expansionPercent = 50; p.transitionDb = -40;  // +big gain once on
        c.setParams(p);
        c.process(out.data() + 2 * half, (int) (out.size() / 2) - half);
        double maxStep = 0, steady = 0;
        for (size_t i = 2; i < out.size(); i += 2) {
            const double d = std::fabs(out[i] - out[i - 2]);
            if ((int) (i / 2) > half - 100 && (int) (i / 2) < half + 4800) maxStep = std::fmax(maxStep, d);
            if ((int) (i / 2) > (int) (0.9 * SR)) steady = std::fmax(steady, d);
        }
        check(maxStep <= steady * 1.05, "turning the compander on: no step bigger than steady state", maxStep / steady);
    }

    // 10. Order: a valid permutation is used, an invalid one ignored.
    {
        Params a; a.companderOn = a.impactOn = true; a.expansionPercent = 50; a.impactPercent = 100;
        auto burst = sine(200, -15, 1.0);
        for (int i = 0; i < (int) (0.5 * SR); i++) burst[2 * i] = burst[2 * i + 1] = 0;
        Params b = a; b.order[0] = kImpact; b.order[1] = kBass; b.order[2] = kCompander; b.order[3] = kVocal;
        auto x = run(a, burst), y = run(b, burst);
        double diff = 0;
        for (size_t i = 0; i < x.size(); i++) diff = std::fmax(diff, std::fabs(x[i] - y[i]));
        check(diff > 1e-4, "changing the processor order changes the result", diff);
        Params bad = a; bad.order[0] = kBass; bad.order[1] = kBass; bad.order[2] = kBass; bad.order[3] = kBass;
        auto z = run(bad, burst);
        double same = 0;
        for (size_t i = 0; i < x.size(); i++) same = std::fmax(same, std::fabs(x[i] - z[i]));
        check(same == 0.0, "an invalid order is ignored (default order kept)", same);
    }

    // 11. Volume.
    {
        Params p; p.volumeDb = -6;
        check(std::fabs(gainDb(p, 1000, -20) + 6) < 0.01, "volume -6 dB", gainDb(p, 1000, -20));
    }

    // 12. Mono input works.
    {
        Params p; p.companderOn = true; p.expansionPercent = 50;
        const int n = (int) (SR * 2);
        std::vector<float> mono(n);
        for (int i = 0; i < n; i++) mono[i] = (float) (0.3 * std::sin(2 * PI * hz * i / SR));
        Chain c(SR, 1); c.setParams(p);
        c.process(mono.data(), n);
        bool finite = true;
        for (float v : mono) finite = finite && std::isfinite(v);
        check(finite, "mono: processes and stays finite", 0);
    }

    // 13. High sample rate (DSD -> PCM 176.4 kHz, 768 kHz PCM): stable and flat.
    for (double rate : {176400.0, 768000.0}) {
        Params p; p.companderOn = p.bassOn = p.impactOn = p.vocalOn = true;
        p.expansionPercent = 0; p.bassPercent = 0; p.impactPercent = 0;
        p.presencePercent = p.detailPercent = p.airPercent = 0;
        Chain c(rate, 2); c.setParams(p);
        const int n = (int) rate;
        std::vector<float> v(2 * n);
        for (int i = 0; i < n; i++) v[2 * i] = v[2 * i + 1] = (float) (0.1 * std::sin(2 * PI * 1000 * i / rate));
        c.process(v.data(), n);
        double s = 0;
        for (int i = n / 2; i < n; i++) s += (double) v[2 * i] * v[2 * i];
        const double db = 10 * std::log10(s / (n / 2)) - 20 * std::log10(0.1 / std::sqrt(2.0));
        char label[80];
        std::snprintf(label, sizeof label, "neutral chain flat at %.1f kHz (dB)", rate / 1000);
        check(std::fabs(db) < 0.05, label, db);
    }

    // 14. Vocal & Detail Restoration.
    {
        // Neutral (all 0 %) is flat and effectively untouched.
        Params n; n.vocalOn = true; n.presencePercent = n.detailPercent = n.airPercent = 0;
        double worst = 0;
        for (double f : {100.0, 1000.0, 3000.0, 12000.0}) worst = std::fmax(worst, std::fabs(gainDb(n, f, -20)));
        check(worst < 0.001, "vocal: all 0 % is flat (max |dB|)", worst);
        auto in = sine(1000, -12, 0.5);
        auto out = run(n, in);
        double maxDiff = 0;
        for (size_t i = 0; i < in.size(); i++) maxDiff = std::fmax(maxDiff, std::fabs(out[i] - in[i]));
        check(maxDiff < 1e-6, "vocal: all 0 % output equals input (max diff)", maxDiff);
    }
    {
        // The vocal stage listens to the mid (the phantom centre) but applies the same gain to the
        // side, so the stereo image keeps its width: side-only content (L = -R) gets no presence or
        // detail of its own (the mid is silent), only Air's treble lift, like the mid would.
        Params p; p.vocalOn = true; p.presencePercent = p.detailPercent = 100; p.airPercent = 0;
        auto in = sine(2000, -20, 3.0);
        for (size_t i = 0; i < in.size(); i += 2) in[i + 1] = -in[i];
        auto out = run(p, in);
        double maxDiff = 0;  // after the detectors settle (they start at full scale)
        for (size_t i = in.size() * 2 / 3; i < in.size(); i++) maxDiff = std::fmax(maxDiff, std::fabs(out[i] - in[i]));
        check(maxDiff < 1e-6, "vocal: side-only signal untouched with Air off, once settled (max diff)", maxDiff);
        // A centred vocal-band tone with some side: the side/mid ratio is unchanged by presence.
        Params q; q.vocalOn = true; q.presencePercent = 100; q.detailPercent = 100; q.airPercent = 0;
        auto st = sine(1500, -30, 2.0);
        for (size_t i = 0; i < st.size(); i += 2) { const float m = st[i]; st[i] = 1.3f * m; st[i + 1] = 0.7f * m; }
        auto o2 = run(q, st);
        auto width = [&](const std::vector<float>& v) { double mm = 0, ss = 0; for (size_t i = v.size() / 2; i < v.size(); i += 2) { const double M = v[i] + v[i + 1], S = v[i] - v[i + 1]; mm += M * M; ss += S * S; } return 10 * std::log10(ss / mm); };
        check(std::fabs(width(o2) - width(st)) < 0.05, "vocal: keeps the stereo width (side/mid change, dB)", width(o2) - width(st));
    }
    {
        // Detail lifts a quiet vocal-band tone, leaves a loud one alone, and ignores bass.
        Params p; p.vocalOn = true; p.presencePercent = 0; p.detailPercent = 100; p.airPercent = 0;
        const double quiet = gainDb(p, 1000, -40), loud = gainDb(p, 1000, -6), bass = gainDb(p, 60, -40);
        check(quiet > 1.0 && quiet < 3.3, "vocal detail 100 %: quiet 1 kHz lifted (dB)", quiet);
        check(std::fabs(loud) < 0.05, "vocal detail 100 %: loud 1 kHz unchanged (dB)", loud);
        check(bass < quiet - 0.5, "vocal detail 100 %: 60 Hz lifted less than 1 kHz (dB)", bass);
    }
    {
        // Presence lifts a burst's attack more than its steady part.
        Params p; p.vocalOn = true; p.presencePercent = 100; p.detailPercent = 0; p.airPercent = 0;
        auto in = sine(1500, -20, WARM + 1.0);
        for (int i = (int) (WARM * SR); i < (int) ((WARM + 0.5) * SR); i++) in[2 * i] = in[2 * i + 1] = 0;
        auto out = run(p, in);
        const double onset = rmsDb(out, WARM + 0.502, WARM + 0.512) - rmsDb(in, WARM + 0.502, WARM + 0.512);
        const double steady = rmsDb(out, WARM + 0.9, WARM + 1.0) - rmsDb(in, WARM + 0.9, WARM + 1.0);
        check(onset > steady + 0.5, "vocal presence 100 %: attack lifted more than steady tone (dB)", onset - steady);
    }
    {
        // Air lifts 12 kHz and leaves 200 Hz (nearly) alone.
        Params p; p.vocalOn = true; p.presencePercent = 0; p.detailPercent = 0; p.airPercent = 100;
        const double hi = gainDb(p, 12000, -20), lo = gainDb(p, 200, -20);
        check(hi > 2.0, "vocal air 100 %: 12 kHz lifted (dB)", hi);
        check(std::fabs(lo) < 0.3, "vocal air 100 %: 200 Hz nearly unchanged (dB)", lo);
    }
    {
        // Air at 44.1 kHz: a loud 15 kHz tone's 3rd harmonic (45 kHz) would fold to 900 Hz without
        // oversampling. Measure what lands at 900 Hz relative to the tone.
        const double sr = 44100.0;
        Params p; p.vocalOn = true; p.presencePercent = 0; p.detailPercent = 0; p.airPercent = 100;
        Chain c(sr, 2); c.setParams(p);
        const int n = (int) sr;
        std::vector<float> v(2 * n);
        for (int i = 0; i < n; i++) v[2 * i] = v[2 * i + 1] = (float) (0.5 * std::sin(2 * PI * 15000 * i / sr));
        c.process(v.data(), n);
        auto goertzel = [&](double f) {
            double re = 0, im = 0;
            for (int i = n / 2; i < n; i++) { re += v[2 * i] * std::cos(2 * PI * f * i / sr); im += v[2 * i] * std::sin(2 * PI * f * i / sr); }
            return 20 * std::log10(std::sqrt(re * re + im * im) / (n / 4) + 1e-12);
        };
        const double alias = goertzel(900) - goertzel(15000);
        check(alias < -40, "vocal air at 44.1 kHz: folded 3rd harmonic below -40 dB", alias);
    }
    {
        // Turning it on mid-tone doesn't click.
        auto in = sine(1000, -12, 1.0);
        Chain c(SR, 2);
        Params p; c.setParams(p);
        auto out = in;
        const int half = (int) (out.size() / 4);
        c.process(out.data(), half);
        p.vocalOn = true; p.presencePercent = p.detailPercent = p.airPercent = 100;
        c.setParams(p);
        c.process(out.data() + 2 * half, (int) (out.size() / 2) - half);
        double maxStep = 0, steady = 0;
        for (size_t i = 2; i < out.size(); i += 2) {
            const double d = std::fabs(out[i] - out[i - 2]);
            if ((int) (i / 2) > half - 100 && (int) (i / 2) < half + 4800) maxStep = std::fmax(maxStep, d);
            if ((int) (i / 2) > (int) (0.9 * SR)) steady = std::fmax(steady, d);
        }
        check(maxStep <= steady * 1.05, "turning vocal restoration on: no step bigger than steady state", maxStep / steady);
    }
    {
        // Always first: asking for it last gives the same result as asking for it first.
        Params a; a.vocalOn = a.companderOn = true; a.expansionPercent = 50; a.presencePercent = 100;
        a.order[0] = kVocal; a.order[1] = kCompander; a.order[2] = kBass; a.order[3] = kImpact;
        Params b = a; b.order[0] = kCompander; b.order[1] = kBass; b.order[2] = kImpact; b.order[3] = kVocal;
        auto burst = sine(1500, -15, 1.0);
        for (int i = 0; i < (int) (0.5 * SR); i++) burst[2 * i] = burst[2 * i + 1] = 0;
        auto x = run(a, burst), y = run(b, burst);
        double diff = 0;
        for (size_t i = 0; i < x.size(); i++) diff = std::fmax(diff, std::fabs(x[i] - y[i]));
        check(diff == 0.0, "vocal restoration always runs first, whatever the order", diff);
    }
    // Stable and finite from 44.1 kHz to 768 kHz, mono too.
    for (double rate : {44100.0, 768000.0}) {
        for (int ch : {1, 2}) {
            Params p; p.vocalOn = true; p.presencePercent = p.detailPercent = p.airPercent = 100;
            Chain c(rate, ch); c.setParams(p);
            const int n = (int) rate;
            std::vector<float> v((size_t) ch * n);
            for (int i = 0; i < n; i++)
                for (int k = 0; k < ch; k++) v[(size_t) ch * i + k] = (float) (0.5 * std::sin(2 * PI * (300 + 9000 * (i % 997) / 997.0) * i / rate));
            c.process(v.data(), n);
            bool ok = true;
            for (float x : v) ok = ok && std::isfinite(x) && std::fabs(x) < 4.0f;
            char label[80];
            std::snprintf(label, sizeof label, "vocal 100 %% stable at %.1f kHz, %d ch", rate / 1000, ch);
            check(ok, label, 0);
        }
    }

    // 15. Lossy cutoff detection and Air on lossy sources (44.1 kHz, noise-like "music").
    {
        const double sr = 44100.0;
        auto tone = [](double f) { return f > 10.0 ? 1.0 / std::sqrt(f) : 0.0; };  // pinkish
        auto lossy = [&](double cut) { return [=](double f) { return f < cut ? tone(f) : 0.0; }; };
        auto natural = [&](double f) { return f > 8000 ? tone(f) * std::pow(8000 / f, 2.0) : tone(f); };  // -12 dB/oct
        auto steep = [&](double f) { return f > 12000 ? tone(f) * std::pow(10.0, -(f - 12000) / 1000 * 10 / 20) : tone(f); };  // -10 dB/kHz
        Params p; p.vocalOn = true; p.presencePercent = p.detailPercent = 0; p.airPercent = 0;
        auto feed = [&](Chain& c, const std::vector<float>& v) {
            std::vector<float> w = v;
            for (size_t i = 0; i < w.size(); i += 2 * 512) c.process(w.data() + i, (int) std::min<size_t>(512, (w.size() - i) / 2));
            return w;
        };
        auto cutoffAfter = [&](auto shape, bool isLossy, float prior, double seconds) {
            Chain c(sr, 2); c.setParams(p); c.setSource(isLossy, prior);
            feed(c, shapedNoise(shape, sr, seconds, 11));
            return (double) c.meters().airCutoffHz;
        };

        Chain c(sr, 2); c.setParams(p); c.setSource(true, 16000);
        feed(c, shapedNoise(lossy(15300), sr, 0.5, 1));
        check(c.meters().airCutoffHz == 16000, "cutoff: lossy file starts from its bitrate guess (Hz)", c.meters().airCutoffHz);
        feed(c, shapedNoise(lossy(15300), sr, 3.5, 2));
        const double found = c.meters().airCutoffHz;
        check(found >= 15000 && found <= 16000, "cutoff: lossy cliff at 15.3 kHz found (Hz)", found);
        feed(c, std::vector<float>((size_t) (2 * sr * 10), 0.0f));
        check(c.meters().airCutoffHz == found, "cutoff: 10 s of silence keeps the result (Hz)", c.meters().airCutoffHz);
        c.setSource(false, 0);
        feed(c, std::vector<float>(1024, 0.0f));
        check(c.meters().airCutoffHz == 0, "cutoff: a new lossless song starts as full range (Hz)", c.meters().airCutoffHz);

        check(cutoffAfter(lossy(16300), false, 0, 3.0) == 0, "cutoff: lossless file isn't judged before 5 s of music", cutoffAfter(lossy(16300), false, 0, 3.0));
        const double transcode = cutoffAfter(lossy(16300), false, 0, 8.0);
        check(transcode >= 16000 && transcode <= 17000, "cutoff: lossless file made from an MP3 caught (Hz)", transcode);
        check(cutoffAfter(natural, false, 0, 8.0) == 0, "cutoff: natural -12 dB/oct treble = full range", cutoffAfter(natural, false, 0, 8.0));
        check(cutoffAfter(steep, false, 0, 8.0) == 0, "cutoff: steep -10 dB/kHz treble (lossless) = full range", cutoffAfter(steep, false, 0, 8.0));
        check(cutoffAfter(steep, true, 16000, 8.0) == 0, "cutoff: lossy file without a cliff = full range", cutoffAfter(steep, true, 16000, 8.0));
        const double low = cutoffAfter(lossy(11300), true, 14000, 4.0);
        check(low >= 11000 && low <= 12000, "cutoff: low-bitrate cliff at 11.3 kHz found (Hz)", low);

        // Air on a lossy song fills the empty band above its cutoff.
        auto in = shapedNoise(lossy(15300), sr, 4.0, 3);
        Params a = p; a.airPercent = 100;
        Chain ca(sr, 2); ca.setParams(a); ca.setSource(true, 15500);
        auto out = feed(ca, in);
        auto bandDb = [&](const std::vector<float>& v, double f) {
            const int n = 8192, from = (int) (3.0 * sr);
            double re = 0, im = 0;
            for (int i = 0; i < n; i++) {
                const double w = 0.5 - 0.5 * std::cos(2 * PI * i / n);
                re += w * v[2 * (from + i)] * std::cos(2 * PI * f * i / sr);
                im += w * v[2 * (from + i)] * std::sin(2 * PI * f * i / sr);
            }
            return 10 * std::log10(re * re + im * im + 1e-30);
        };
        double gain = 0;
        for (double f : {16500.0, 17500.0, 18500.0}) gain += (bandDb(out, f) - bandDb(in, f)) / 3;
        check(gain > 20, "air on lossy: band above the cutoff filled (dB more than input)", gain);
        const double rel = bandDb(out, 17500) - bandDb(in, 14000);
        check(rel > -35 && rel < -5, "air on lossy: fill sits below the music under the cutoff (dB)", rel);
    }

    // ---- Headphone EQ (parametric) ----
    // AutoEq's Sennheiser HD 650 profile (oratory1990, ParametricEQ.txt): our filters must give the
    // same curve as AutoEq's own (reference values computed with AutoEq's biquad formulas, 44.1 kHz).
    Params hd650;
    hd650.eqOn = true;
    hd650.eqPreampDb = -6.1f;
    {
        const EqBand b[] = {
            {kEqLowShelf, 105, 6.4f, 0.70f}, {kEqPeak, 8800, 5.1f, 1.42f}, {kEqPeak, 118, -3.1f, 0.50f},
            {kEqPeak, 37, 0.7f, 3.96f}, {kEqPeak, 3169, -1.7f, 3.89f}, {kEqHighShelf, 10000, -2.1f, 0.70f},
            {kEqPeak, 1227, -1.2f, 2.53f}, {kEqPeak, 2055, 1.2f, 3.23f}, {kEqPeak, 587, 0.4f, 1.19f},
            {kEqPeak, 5332, -1.1f, 5.75f}};
        hd650.eqBandCount = 10;
        for (int i = 0; i < 10; i++) hd650.eqBands[i] = b[i];
    }
    {
        const double ref[][2] = {{20, 6.07}, {100, 0.493}, {1000, -0.541}, {3169, -1.347}, {8800, 4.364}, {15000, -1.464}};
        double worst = 0;
        for (auto& r : ref) {
            double sum = 0;
            for (int i = 0; i < hd650.eqBandCount; i++) {
                EqFilter f;
                f.design(hd650.eqBands[i], 44100.0);
                sum += f.magnitudeDb(r[0], 44100.0);
            }
            worst = std::fmax(worst, std::fabs(sum - r[1]));
        }
        check(worst < 0.002, "EQ: AutoEq HD 650 profile matches AutoEq's own curve (max |dB| off)", worst);
    }
    // Through the chain (48 kHz): a tone's gain = preamp + the filters' response there.
    {
        auto expectDb = [&](double hz) {
            double sum = hd650.eqPreampDb;
            for (int i = 0; i < hd650.eqBandCount; i++) { EqFilter f; f.design(hd650.eqBands[i], SR); sum += f.magnitudeDb(hz, SR); }
            return sum;
        };
        double worst = 0;
        for (double hz : {60.0, 1000.0, 8800.0}) worst = std::fmax(worst, std::fabs(gainDb(hd650, hz, -20) - expectDb(hz)));
        check(worst < 0.05, "EQ: tones through the chain get preamp + filter response (max |dB| off)", worst);
    }
    // Off = untouched (bit-exact), even with bands set.
    {
        Params p = hd650; p.eqOn = false;
        auto in = sine(1000, -12, 0.3);
        auto out = run(p, in);
        double maxDiff = 0;
        for (size_t i = 0; i < in.size(); i++) maxDiff = std::fmax(maxDiff, std::fabs(out[i] - in[i]));
        check(maxDiff == 0.0, "EQ off: output identical to input", maxDiff);
    }
    // Low/high pass: -3 dB at the corner with Q 0.707, steep beyond.
    {
        EqFilter lp, hp;
        lp.design({kEqLowPass, 1000, 0, 0.7071f}, SR);
        hp.design({kEqHighPass, 1000, 0, 0.7071f}, SR);
        const double a = lp.magnitudeDb(1000, SR), b = hp.magnitudeDb(1000, SR), c = lp.magnitudeDb(4000, SR);
        check(std::fabs(a + 3.01) < 0.05 && std::fabs(b + 3.01) < 0.05 && c < -23, "EQ: low/high pass -3 dB at the corner, -24 dB two octaves past", c);
    }
    // A 20 Hz shelf at 384 kHz stays exact (double precision) and stable.
    {
        EqFilter f;
        f.design({kEqLowShelf, 20, 6.0f, 0.7f}, 384000.0);
        check(std::fabs(f.magnitudeDb(5, 384000.0) - 6.0) < 0.1 && std::fabs(f.magnitudeDb(2000, 384000.0)) < 0.05,
              "EQ: 20 Hz low shelf at 384 kHz: +6 dB below, flat above", f.magnitudeDb(5, 384000.0));
        Chain c(384000.0, 2);
        Params p; p.eqOn = true; p.eqBandCount = 1; p.eqBands[0] = {kEqLowShelf, 20, 6.0f, 0.7f};
        c.setParams(p);
        std::vector<float> buf(2 * 4096);
        double peak = 0;
        for (int blk = 0; blk < 200; blk++) {
            for (int i = 0; i < 4096; i++) buf[2 * i] = buf[2 * i + 1] = (float) (0.5 * std::sin(2 * PI * 30 * (blk * 4096 + i) / 384000.0));
            c.process(buf.data(), 4096);
            if (blk >= 150) for (float v : buf) peak = std::fmax(peak, std::fabs(v));  // steady state
        }
        const double want = 0.5 * std::pow(10.0, f.magnitudeDb(30, 384000.0) / 20.0);
        check(std::fabs(peak / want - 1.0) < 0.02, "EQ: stable at 384 kHz (30 Hz tone through the shelf: peak / expected)", peak / want);
    }
    // Switching the EQ on mid-stream doesn't click: no sample-to-sample jump bigger than the tone's own.
    {
        Chain c(SR, 2);
        Params off = hd650; off.eqOn = false;
        c.setParams(off);
        auto in = sine(200, -10, 1.0);
        double worstStep = 0, toneStep = 0;
        float last = 0;
        for (size_t i = 0, blk = 0; i < in.size(); i += 2 * 480, blk++) {
            if (blk == 50) c.setParams(hd650);
            c.process(in.data() + i, 480);
            for (size_t k = i; k < i + 2 * 480; k += 2) {
                const double step = std::fabs(in[k] - last);
                if (blk < 50) toneStep = std::fmax(toneStep, step); else worstStep = std::fmax(worstStep, step);
                last = in[k];
            }
        }
        check(worstStep < toneStep * 1.6, "EQ: switching on fades in (largest step vs the tone's own)", worstStep / toneStep);
    }

    // ---- Convolution EQ ----
    // FFT: matches a plain DFT, and forward + inverse gives the input back.
    {
        const int n = 64;
        Fft f(n);
        std::vector<cfloat> a(n), b;
        for (int i = 0; i < n; i++) a[i] = cfloat((float) std::sin(i * 0.37), (float) std::cos(i * 1.3) * 0.5f);
        b = a;
        f.transform(b.data(), false);
        double worst = 0;
        for (int k = 0; k < n; k++) {
            std::complex<double> sum = 0;
            for (int i = 0; i < n; i++) sum += std::complex<double>(a[i]) * std::polar(1.0, -2 * PI * i * k / n);
            worst = std::fmax(worst, std::abs(sum - std::complex<double>(b[k])));
        }
        f.transform(b.data(), true);
        double back = 0;
        for (int i = 0; i < n; i++) back = std::fmax(back, std::abs(b[i] / (float) n - a[i]));
        check(worst < 1e-4 && back < 1e-5, "FFT: matches a direct DFT; inverse restores the input", worst);
    }
    auto noiseIr = [](int len, unsigned seed, double decay) {
        std::vector<float> h(len);
        unsigned r = seed;
        for (int i = 0; i < len; i++) { r = r * 1664525u + 1013904223u; h[i] = (float) ((((r >> 8) & 0xFFFF) / 32768.0 - 1.0) * std::exp(-i / decay)); }
        return h;
    };
    // Partitioned convolution = direct convolution, B samples later, each channel its own filter.
    {
        ConvSource src;
        src.irChannels = 2; src.irRate = SR;
        src.ir[0] = noiseIr(3000, 1, 600);
        src.ir[1] = noiseIr(1700, 2, 300);
        ConvKernel* k = buildConvKernel(src, SR);
        const int B = convKernelLatency(k);
        auto in = sine(997, -6, 0.5);
        for (size_t i = 0; i < in.size(); i += 2) in[i + 1] = in[i] * 0.5f + 0.1f * (float) std::sin(i * 0.01);  // different right
        std::vector<float> out(in);
        for (size_t i = 0; i < out.size(); i += 2) convProcessFrame(k, &out[i], 2);
        double worst = 0, peak = 0;
        const int frames = (int) in.size() / 2;
        for (int n = B; n < frames; n += 37) {
            for (int c = 0; c < 2; c++) {
                double ref = 0;
                const auto& h = src.ir[c];
                for (int t = 0; t < (int) h.size() && n - B - t >= 0; t++) ref += h[t] * in[2 * (n - B - t) + c];
                worst = std::fmax(worst, std::fabs(ref - out[2 * n + c]));
                peak = std::fmax(peak, std::fabs(ref));
            }
        }
        check(B == 256 && worst < 1e-4 * peak, "convolution: partitioned = direct, per channel, 256 samples late at 48 kHz (max error / peak)", worst / peak);
        // Mono audio with a stereo filter: the left one.
        convReset(k);
        std::vector<float> mono(4096, 0.0f);
        mono[0] = 1.0f;
        for (int i = 0; i < 4096; i++) convProcessFrame(k, &mono[i], 1);
        double e = 0;
        for (int t = 0; t < 3000 && B + t < 4096; t++) e = std::fmax(e, std::fabs(mono[B + t] - src.ir[0][t]));
        check(e < 1e-5, "convolution: mono audio gets the left filter (impulse in = filter out)", e);
        freeConvKernel(k);
    }
    // Resampling a response keeps its frequency response: a peak filter's impulse response at
    // 44.1 kHz, used at 96 kHz.
    {
        EqFilter pk;
        pk.design({kEqPeak, 3000, 6.0f, 1.0f}, 44100.0);
        ConvSource src;
        src.irChannels = 1; src.irRate = 44100;
        src.ir[0].resize(4096);
        EqFilter run1 = pk;
        for (int i = 0; i < 4096; i++) src.ir[0][i] = (float) run1.process(0, i == 0 ? 1.0 : 0.0);
        const auto taps = designConvFilter(src, 96000.0);
        auto magDb = [&](const std::vector<float>& h, double hz, double fs) {
            std::complex<double> sum = 0;
            for (size_t i = 0; i < h.size(); i++) sum += (double) h[i] * std::polar(1.0, -2 * PI * hz * i / fs);
            return 20 * std::log10(std::abs(sum));
        };
        double worst = 0;
        for (double hz : {100.0, 1000.0, 3000.0, 8000.0, 15000.0}) worst = std::fmax(worst, std::fabs(magDb(taps[0], hz, 96000.0) - pk.magnitudeDb(hz, 44100.0)));
        check(worst < 0.05, "convolution: a 44.1 kHz response resampled to 96 kHz keeps its curve (max |dB| off)", worst);
        // GraphicEQ: a minimum-phase filter following the points (log-frequency interpolation).
        ConvSource g;
        for (double f = 20; f <= 20000; f *= 1.06) { g.graphicHz.push_back((float) f); g.graphicDb.push_back((float) (pk.magnitudeDb(f, 48000.0) - 4.0)); }
        const auto h = designConvFilter(g, 48000.0)[0];
        double gw = 0;
        for (double hz : {40.0, 200.0, 1000.0, 3000.0, 6000.0, 12000.0}) gw = std::fmax(gw, std::fabs(magDb(h, hz, 48000.0) - (pk.magnitudeDb(hz, 48000.0) - 4.0)));
        double early = 0, total = 0;
        for (size_t i = 0; i < h.size(); i++) { total += h[i] * h[i]; if (i < h.size() / 20) early += h[i] * h[i]; }
        check(gw < 0.1 && h.size() == 4800, "convolution: GraphicEQ points -> 100 ms filter with that curve (max |dB| off)", gw);
        check(early / total > 0.99, "convolution: the GraphicEQ filter is minimum phase (energy in the first 5 %)", early / total);
        ConvSource louder = g;
        louder.gainDb = -6.0f;
        const auto hq = designConvFilter(louder, 48000.0)[0];
        check(std::fabs(magDb(hq, 1000, 48000.0) - magDb(h, 1000, 48000.0) + 6.0) < 0.01, "convolution: gain applies", magDb(hq, 1000, 48000.0) - magDb(h, 1000, 48000.0));
    }
    // In the chain: on = the filtered audio (latency reported); a kernel for another rate is refused;
    // off = untouched; kernels swapped from another thread while it plays (TSan).
    {
        ConvSource src;
        src.irChannels = 1; src.irRate = SR;
        src.ir[0] = {0.5f};  // -6 dB, no colour
        Chain c(SR, 2);
        Params p; p.convOn = true;
        c.setParams(p);
        c.offerConvolution(buildConvKernel(src, SR));
        auto in = sine(1000, -12, 0.5);
        std::vector<float> out(in);
        for (size_t i = 0; i < out.size(); i += 2 * 480) c.process(out.data() + i, (int) std::min<size_t>(480, (out.size() - i) / 2));
        const int B = c.convolutionLatency();
        double worst = 0;
        for (size_t n = 2 * B + 4800; n < out.size(); n++) worst = std::fmax(worst, std::fabs(out[n] - 0.5f * in[n - 2 * B]));
        check(B == 256 && worst < 1e-5, "convolution in the chain: filtered and 256 samples late", worst);
        Chain d(96000.0, 2);
        d.setParams(p);
        d.offerConvolution(buildConvKernel(src, SR));  // built for 48 kHz
        auto in2 = sine(1000, -12, 0.1);
        std::vector<float> out2(in2);
        d.process(out2.data(), (int) out2.size() / 2);
        check(d.convolutionLatency() == 0 && out2 == in2, "convolution: a kernel for another sample rate is refused (audio untouched)", d.convolutionLatency());
        Chain e(SR, 2);
        e.setParams(Params {});
        e.offerConvolution(buildConvKernel(src, SR));
        std::vector<float> out3(in2);
        e.process(out3.data(), (int) out3.size() / 2);
        check(out3 == in2, "convolution off: output identical to input", 0);
        std::atomic<bool> stop {false};
        std::thread offer([&] {
            for (int i = 0; !stop; i++) { src.ir[0] = {i % 2 ? 0.5f : 0.25f}; c.offerConvolution(buildConvKernel(src, SR)); std::this_thread::sleep_for(std::chrono::microseconds(300)); }
        });
        std::vector<float> buf(2 * 480);
        bool finite = true;
        for (int blk = 0; blk < 2000; blk++) {
            for (int i = 0; i < 480; i++) buf[2 * i] = buf[2 * i + 1] = (float) (0.3 * std::sin(i * 0.1));
            c.process(buf.data(), 480);
            for (float v : buf) finite &= std::isfinite(v) && std::fabs(v) < 1.0f;
        }
        stop = true;
        offer.join();
        check(finite, "convolution: kernels swapped from another thread while playing (no crash, finite)", 0);
    }

    // Pre-gain: -6 dB, first.
    {
        Params p; p.preGainDb = -6;
        check(std::fabs(gainDb(p, 1000, -20) + 6) < 0.01, "pre-gain -6 dB", gainDb(p, 1000, -20));
    }

    // De-clipper: rebuilds hard-clipped peaks, leaves everything else alone.
    {
        Declipper probe; probe.setup(SR, 2);
        const int D = probe.delay();
        const int n = (int) (SR * 1.0);
        // A 997 Hz sine at 1.6 clipped at 1.0 (4 dB of clipping), as a loud master would be.
        std::vector<float> orig(2 * n), clipped(2 * n);
        for (int i = 0; i < n; i++) {
            const double v = 1.6 * std::sin(2 * PI * 997 * i / SR);
            orig[2 * i] = orig[2 * i + 1] = (float) v;
            clipped[2 * i] = clipped[2 * i + 1] = (float) std::fmax(-1.0, std::fmin(1.0, v));
        }
        Params p; p.declipOn = true;
        auto out = run(p, clipped);
        double errClip = 0, errOut = 0;
        int count = 0;
        for (int i = 2000; i < n - 2000; i++) {
            if (std::fabs(clipped[2 * i]) < 1.0f) continue;  // only where the clip was
            errClip += std::pow(clipped[2 * i] - orig[2 * i], 2);
            errOut += std::pow(out[2 * (i + D)] - orig[2 * i], 2);
            count++;
        }
        const double reduction = 10 * std::log10(errClip / std::fmax(errOut, 1e-30));
        check(count > 0 && reduction > 10, "de-clip: clipped 997 Hz sine rebuilt (error down by dB)", reduction);
        float outPeak = 0;
        for (int i = 2000; i < n - 2000; i++) outPeak = std::fmax(outPeak, std::fabs(out[2 * i]));
        check(outPeak > 1.3f && outPeak <= 2.0f, "de-clip: rebuilt peaks rise above the clip, at most +6 dB", outPeak);

        // Music-like (several tones), clipped 3 dB: the sparse rebuild gets much closer to the
        // original than the clipped signal (the old curve through the neighbouring samples gave
        // +0.5 to +0.8 dB on the user's songs).
        {
            const double f[] = {110, 440, 1250, 2900, 5100}, a[] = {0.5, 0.35, 0.25, 0.15, 0.1};
            std::vector<float> mo(2 * n), mc(2 * n);
            double pk = 0;
            for (int i = 0; i < n; i++) {
                double v = 0;
                for (int k = 0; k < 5; k++) v += a[k] * std::sin(2 * PI * f[k] * i / SR + k * 1.3);
                mo[2 * i] = mo[2 * i + 1] = (float) v;
                pk = std::fmax(pk, std::fabs(v));
            }
            const float th = (float) (pk * std::pow(10.0, -3 / 20.0));
            for (int i = 0; i < 2 * n; i++) mc[i] = std::fmax(-th, std::fmin(th, mo[i]));
            auto mr = run(p, mc);
            double eClip = 0, eOut = 0;
            for (int i = 2000; i < n - 2000; i++) {
                if (std::fabs(mc[2 * i]) < th) continue;
                eClip += std::pow(mc[2 * i] - mo[2 * i], 2);
                eOut += std::pow(mr[2 * (i + D)] - mo[2 * i], 2);
            }
            const double gain = 10 * std::log10(eClip / std::fmax(eOut, 1e-30));
            check(gain > 6, "de-clip: several tones clipped 3 dB, rebuilt sparsely (error down by dB)", gain);
        }

        // Unclipped music-like signal: identical, only delayed.
        std::vector<float> music(2 * n);
        for (int i = 0; i < n; i++)
            music[2 * i] = music[2 * i + 1] = (float) (0.6 * std::sin(2 * PI * 220 * i / SR) + 0.3 * std::sin(2 * PI * 3100 * i / SR));
        auto m2 = run(p, music);
        double diff = 0;
        for (int i = 0; i + D < n; i++) diff = std::fmax(diff, std::fabs(m2[2 * (i + D)] - music[2 * i]));
        check(diff == 0.0, "de-clip: unclipped audio comes out identical (delayed)", diff);

        // A full-scale 40 Hz sine quantised to 16 bits repeats samples at its peaks: next to no change.
        std::vector<float> bass(2 * n);
        for (int i = 0; i < n; i++)
            bass[2 * i] = bass[2 * i + 1] = (float) (std::round(32767 * std::sin(2 * PI * 40 * i / SR)) / 32768.0);
        auto b2 = run(p, bass);
        double bdiff = 0;
        for (int i = 0; i + D < n; i++) bdiff = std::fmax(bdiff, std::fabs(b2[2 * (i + D)] - bass[2 * i]));
        check(bdiff < 0.001, "de-clip: quantised full-scale bass peaks barely touched", bdiff);

        // A 100 Hz square wave's flat tops are too long to be clips: untouched.
        std::vector<float> sq(2 * n);
        for (int i = 0; i < n; i++) sq[2 * i] = sq[2 * i + 1] = std::sin(2 * PI * 100 * i / SR) >= 0 ? 0.9f : -0.9f;
        auto s2 = run(p, sq);
        double sdiff = 0;
        for (int i = 0; i + D < n; i++) sdiff = std::fmax(sdiff, std::fabs(s2[2 * (i + D)] - sq[2 * i]));
        check(sdiff == 0.0, "de-clip: square wave left alone", sdiff);

        // Meter: clipped peaks per second (997 Hz, both half-cycles, ~1994/s).
        Chain c(SR, 2);
        c.setParams(p);
        auto buf = clipped;
        for (int i = 0; i < n; i += 480) c.process(buf.data() + 2 * i, std::min(480, n - i));
        check(c.meters().declipPerSecond > 1000 && c.meters().declipPerSecond < 1994, "de-clip: meter counts rebuilt peaks per second (rising to ~1994)", c.meters().declipPerSecond);
    }

    // True-peak limiter: at or below -1 dBTP, untouched below it.
    {
        TruePeakLimiter probe; probe.setup(SR, 2, -1.0f);
        const int D = probe.delay();
        // True peak of a mono track: 16x oversampled with a long windowed sinc.
        auto truePeakDb = [](const std::vector<float>& v, int from) {
            const int L = 16, half = 32;
            double tp = 0;
            const int n = (int) v.size() / 2;
            for (int i = from + half; i < n - half; i++)
                for (int ph = 0; ph < L; ph++) {
                    double acc = 0;
                    for (int k = -half + 1; k <= half; k++) {
                        const double t = (double) ph / L - k;
                        const double sinc = t == 0 ? 1 : std::sin(PI * t) / (PI * t);
                        const double w = 0.5 + 0.5 * std::cos(PI * t / half);
                        acc += v[2 * (i + k)] * sinc * w;
                    }
                    tp = std::fmax(tp, std::fabs(acc));
                }
            return 20 * std::log10(tp);
        };
        Params p; p.limiterOn = true;
        const int n = (int) (SR * 0.5);
        // fs/4 at 45 degrees: samples at 0.707 of the waveform's peak; peak +3 dBTP.
        std::vector<float> isp(2 * n);
        for (int i = 0; i < n; i++) isp[2 * i] = isp[2 * i + 1] = (float) (1.41 * std::sin(PI / 2 * i + PI / 4));
        const double inTp = truePeakDb(isp, 0);
        auto o1 = run(p, isp);
        const double outTp = truePeakDb(o1, 4800);
        check(inTp > 2.5 && outTp <= -1.0, "limiter: inter-sample peak +3 dBTP held to -1 dBTP", outTp);
        // A loud 1 kHz tone with bursts 6 dB over.
        std::vector<float> loud(2 * n);
        for (int i = 0; i < n; i++) {
            const double burst = (i / 2400) % 3 == 0 ? 2.0 : 1.0;
            loud[2 * i] = loud[2 * i + 1] = (float) (0.9 * burst * std::sin(2 * PI * 1000 * i / SR));
        }
        auto o2 = run(p, loud);
        const double loudTp = truePeakDb(o2, 4800);
        check(loudTp <= -1.0, "limiter: bursts 6 dB over held to -1 dBTP", loudTp);
        // Quiet audio: bit-identical, only delayed.
        auto quiet = sine(1000, -12, 0.5);
        auto o3 = run(p, quiet);
        double diff = 0;
        for (int i = 0; i + D < n; i++) diff = std::fmax(diff, std::fabs(o3[2 * (i + D)] - quiet[2 * i]));
        check(diff == 0.0, "limiter: audio below the ceiling comes out identical (delayed)", diff);
        // After a burst the level stays down (no pumping) for the rest of the song...
        std::vector<float> after(2 * n);
        for (int i = 0; i < n; i++) after[2 * i] = after[2 * i + 1] = (float) ((i < 4800 ? 1.8 : 0.25) * std::sin(2 * PI * 500 * i / SR));
        {
            Chain c(SR, 2);
            c.setParams(p);
            auto buf = after;
            for (int i = 0; i < n; i += 480) c.process(buf.data() + 2 * i, std::min(480, n - i));
            // Ratio out/in over the quiet part: constant, at the burst's reduction (0.891 x 0.989 / 1.8).
            double lo = 1e9, hi = 0;
            for (int i = (int) (0.15 * SR); i + D < n; i++) {
                const double in = after[2 * i];
                if (std::fabs(in) < 0.1) continue;
                const double r = buf[2 * (i + D)] / in;
                lo = std::fmin(lo, r); hi = std::fmax(hi, r);
            }
            check(hi - lo < 1e-5 && hi < 0.5, "limiter: holds its lowest level after a burst (no pumping)", hi);
            // ...a seek keeps it...
            c.reset();
            auto q2 = sine(500, -12, 0.2);
            c.process(q2.data(), (int) q2.size() / 2);
            check(c.meters().limiterDb < -5.5f, "limiter: a seek within the song keeps the held level", c.meters().limiterDb);
            // ...and the next song starts back at exactly unity (after ~100 ms).
            c.newSong();
            auto next = sine(500, -12, 0.5);
            const auto nextIn = next;
            c.process(next.data(), (int) next.size() / 2);
            double tail = 0;
            for (int i = (int) (0.3 * SR); i + D < (int) next.size() / 2; i++) tail = std::fmax(tail, std::fabs(next[2 * (i + D)] - nextIn[2 * i]));
            check(tail == 0.0, "limiter: the next song is back to exactly unity", tail);
        }
        // Meter shows the reduction.
        Chain c(SR, 2);
        c.setParams(p);
        auto buf = loud;
        float deepest = 0;
        for (int i = 0; i < n; i += 480) { c.process(buf.data() + 2 * i, std::min(480, n - i)); deepest = std::fmin(deepest, c.meters().limiterDb); }
        check(deepest < -5 && deepest > -8, "limiter: meter shows about -7 dB on bursts 6 dB over", deepest);
        // Switching it on and off while playing: no jumps bigger than the music's own steps.
        Chain t(SR, 2);
        auto tone = sine(440, -6, 1.0);
        float prev = 0, maxStep = 0;
        for (int blk = 0; blk * 480 < (int) tone.size() / 2; blk++) {
            Params q; q.limiterOn = (blk / 20) % 2 == 0;
            t.setParams(q);
            const int fr = std::min(480, (int) tone.size() / 2 - blk * 480);
            t.process(tone.data() + 2 * blk * 480, fr);
            for (int i = 0; i < fr; i++) { const float v = tone[2 * (blk * 480 + i)]; maxStep = std::fmax(maxStep, std::fabs(v - prev)); prev = v; }
        }
        const float steady = (float) (std::pow(10.0, -6 / 20.0) * std::sqrt(2.0) * 2 * PI * 440 / SR);
        check(maxStep <= steady * 1.5f, "limiter: switching on/off while playing doesn't click", maxStep / steady);
    }

    // Dynamics detection: a squashed song gets full restoring; a wide-ranging one (quiet and loud
    // sections) or a very punchy one gets next to none, and its expansion and Impact stay near 0 dB.
    {
        const int n = (int) (SR * 30);
        unsigned seed = 3;
        auto rnd = [&] { seed = seed * 1664525u + 1013904223u; return (seed >> 8) / 16777216.0 - 0.5; };
        std::vector<float> squashed(2 * n), wide(2 * n), punchy(2 * n);
        double lp = 0;
        for (int i = 0; i < n; i++) {
            lp = 0.7 * lp + 0.3 * rnd();
            const double v = std::tanh(lp * 12.0) * 0.6;                       // dense, flat-topped
            squashed[2 * i] = squashed[2 * i + 1] = (float) v;
            const double sec = std::fmod(i / SR, 8.0) < 4.0 ? 1.0 : 0.03;          // +-15 dB sections
            wide[2 * i] = wide[2 * i + 1] = (float) (lp * 0.8 * sec);
            const double t = std::fmod(i / SR, 0.5);                               // sharp hits over quiet
            punchy[2 * i] = punchy[2 * i + 1] = (float) (0.9 * std::exp(-t / 0.01) * std::sin(2 * PI * 200 * t) + 0.02 * lp);
        }
        Params p; p.companderOn = true; p.expansionPercent = 50; p.impactOn = true; p.impactPercent = 50;
        auto amountOf = [&](std::vector<float> v, float* maxComp, float* maxImp) {
            Chain c(SR, 2);
            c.setParams(p);
            *maxComp = 0; *maxImp = 0;
            for (int i = 0; i < n; i += 512) {
                c.process(v.data() + 2 * i, std::min(512, n - i));
                if (i > n / 2) for (int b = 0; b < kBands; b++) {
                    *maxComp = std::fmax(*maxComp, std::fabs(c.meters().companderDb[b]));
                    *maxImp = std::fmax(*maxImp, c.meters().impactDb[b]);
                }
            }
            return c.meters().restoreAmount;
        };
        float mc, mi;
        const float sq = amountOf(squashed, &mc, &mi);
        check(sq > 0.95f, "dynamics detection: a squashed song gets full restoring", sq);
        const float wd = amountOf(wide, &mc, &mi);
        check(wd < 0.15f, "dynamics detection: a wide-ranging song gets next to none", wd);
        check(mc < 1.5f, "...and its expansion stays near 0 dB (max |dB|, 2nd half)", mc);
        // Restoring fades in over a song's first 8 s of music, and again after newSong(). A steady
        // tone with Transition -10 dB is expanded +5 dB once faded in.
        {
            Params e; e.companderOn = true; e.expansionPercent = 50; e.transitionDb = -10;
            Chain c(SR, 2);
            c.setParams(e);
            auto tone = sine(1000, -20, 12.0);
            float early = 0, warmed = 0;
            const int frames = (int) (tone.size() / 2);
            for (int i = 0; i + 512 <= frames; i += 512) {
                c.process(tone.data() + 2 * i, 512);
                if (i < (int) SR) early = c.meters().companderDb[2];
                warmed = c.meters().companderDb[2];
            }
            check(early < 1.0f, "restore fades in: expansion after 1 s of music (dB, full is +5)", early);
            check(warmed > 4.5f, "...and is full after ~9 s", warmed);
            check(c.meters().restoreAmount > 0.95f, "...the screen shows what the song gets, not the fade", c.meters().restoreAmount);
            c.newSong();
            auto again = sine(1000, -20, 0.5);
            c.process(again.data(), (int) (again.size() / 2));
            check(c.meters().companderDb[2] < 1.0f, "...and it starts over at the next song", c.meters().companderDb[2]);
        }
        // The Gentle rating restores less: a song with ~12 dB of peak-to-loudness (Standard: 10-18 dB,
        // Gentle: 8-16.5 dB).
        {
            std::vector<float> mid(2 * n);
            uint32_t seed = 7; double lp2 = 0;
            for (int i = 0; i < n; i++) {
                seed = seed * 1664525u + 1013904223u;
                lp2 += 0.2 * (((seed >> 8) / 8388608.0 - 1.0) - lp2);
                const double t = std::fmod(i / SR, 0.25);
                mid[2 * i] = mid[2 * i + 1] = (float) (0.25 * lp2 + 0.5 * std::exp(-t / 0.004) * std::sin(2 * PI * 150 * t));
            }
            const float standard = amountOf(mid, &mc, &mi);
            p.gentleRating = true;
            const float gentle = amountOf(mid, &mc, &mi);
            p.gentleRating = false;
            check(gentle < standard - 0.1f, "dynamics rating: Gentle restores a mid-punch song less (Standard - Gentle)", standard - gentle);
            check(standard > 0.05f && standard < 0.95f, "...which Standard rates in between", standard);
        }
        const float pu = amountOf(punchy, &mc, &mi);
        check(pu < 0.15f, "dynamics detection: a very punchy song gets next to none", pu);
        check(mi < 1.0f, "...and Impact stays near 0 dB (max dB, 2nd half)", mi);
    }

    // Band coupling: a band can't stray more than the spread from its neighbours (outer bands 1.5x).
    {
        float db[kBands] = {0.0f, 8.0f, 0.0f, -9.0f};
        Chain::coupleBands(db, 3.0f);
        check(std::fabs(db[1] - (-4.5f + 3.0f)) < 1e-4f || db[1] <= 3.0f + 1e-4f, "band coupling: a band 8 dB above its neighbours is held to +3 dB", db[1]);
        check(db[3] >= -4.5f - 1e-4f, "band coupling: the top band may stray 1.5 x (4.5 dB)", db[3]);
        float flat[kBands] = {2.0f, 2.5f, 1.5f, 2.0f};
        Chain::coupleBands(flat, 3.0f);
        check(flat[0] == 2.0f && flat[1] == 2.5f && flat[2] == 1.5f && flat[3] == 2.0f, "band coupling: neighbouring gains within the spread are untouched", 0);
    }

    // Hold-to-compare: the input untouched (only scaled) at the engine's loudness, in time with the
    // engine also when the De-clipper delays it.
    {
        const int n = (int) (12.0 * SR);
        std::vector<float> music(2 * n);
        unsigned rng = 12345;
        for (int i = 0; i < n; i++) {
            rng = rng * 1664525u + 1013904223u;
            const float noise = ((rng >> 8) / 16777216.0f - 0.5f) * 0.5f;
            const float am = 0.55f + 0.45f * (float) std::sin(2 * PI * 2.0 * i / SR);  // beats
            music[2 * i] = noise * am;
            music[2 * i + 1] = 0.8f * noise * am;
        }
        for (bool declip : {false, true}) {
            Params e; e.preGainDb = -8; e.companderOn = true; e.expansionPercent = 50;
            e.impactOn = true; e.impactPercent = 30; e.vocalOn = true; e.presencePercent = 50; e.detailPercent = 25;
            e.declipOn = declip;
            Params cmp = e; cmp.compare = true;
            auto engine = music, compared = music;
            Chain ce(SR, 2), cc(SR, 2);
            ce.setParams(e); cc.setParams(cmp);
            for (int i = 0; i + 512 <= n; i += 512) { ce.process(engine.data() + 2 * i, 512); cc.process(compared.data() + 2 * i, 512); }
            const double matchDb = cc.meters().compareDb;
            const char* tag = declip ? " (De-clipper on)" : "";
            const double levelDiff = rmsDb(compared, 10.0, 12.0) - rmsDb(engine, 10.0, 12.0);
            check(std::fabs(levelDiff) < 0.5, (std::string("compare: the original plays at the engine's loudness (dB apart)") + tag).c_str(), levelDiff);
            check(matchDb < -6.0 && matchDb > -10.0, (std::string("compare: matched by turning the original down ~8 dB (Pre-gain)") + tag).c_str(), matchDb);
            // the original, delayed by the lag that fits best, times the match: nothing else changed
            const double g = std::pow(10.0, matchDb / 20.0);
            int best = -1; double bestErr = 1e30;
            const int a0 = (int) (11.0 * SR), a1 = a0 + (int) (0.05 * SR);
            for (int L = 0; L <= 4096; L++) {
                double err = 0;
                for (int i = a0; i < a1; i++) { const double d = compared[2 * i] - g * music[2 * (i - L)]; err += d * d; }
                if (err < bestErr) { bestErr = err; best = L; }
            }
            double sig = 0;
            for (int i = a0; i < a1; i++) sig += (double) compared[2 * i] * compared[2 * i];
            const double errDb = 10.0 * std::log10(bestErr / sig + 1e-30);
            check(errDb < -40.0, (std::string("compare: the original is untouched, only scaled (error dB)") + tag).c_str(), errDb);
            check(declip ? best > 0 : best == 0, (std::string("compare: delayed only as much as the engine (samples)") + tag).c_str(), best);
            // the engine's output lines up with the same delay (its strongest match to the input)
            double bestCorr = -1; int engBest = -1;
            for (int L = 0; L <= 4096; L++) {
                double xy = 0;
                for (int i = a0; i < a1; i++) xy += (double) engine[2 * i] * music[2 * (i - L)];
                if (xy > bestCorr) { bestCorr = xy; engBest = L; }
            }
            check(std::abs(engBest - best) <= 2, (std::string("compare: in time with the engine (samples apart)") + tag).c_str(), engBest - best);
        }
    }

    // Hold to hear the changes: the engine's output minus the input as an engine that changes
    // nothing would play it. Every stage on but set to change nothing: (next to) silence; with
    // restoring: what it adds, well below the music.
    {
        const int n = (int) (14.0 * SR);
        std::vector<float> music(2 * n);
        unsigned rng = 777;
        for (int i = 0; i < n; i++) {
            rng = rng * 1664525u + 1013904223u;
            const float noise = ((rng >> 8) / 16777216.0f - 0.5f) * 0.5f;
            const double t = std::fmod(i / SR, 0.5);
            const float hit = (float) (0.6 * std::exp(-t / 0.02) * std::sin(2 * PI * 90 * t));
            music[2 * i] = noise * 0.4f + hit;
            music[2 * i + 1] = noise * 0.3f + hit;
        }
        for (bool declip : {false, true}) {
            Params none; none.preGainDb = -8; none.declipOn = declip;
            none.companderOn = true; none.expansionPercent = 0;
            none.bassOn = true; none.bassPercent = 0;
            none.impactOn = true; none.impactPercent = 0;
            none.vocalOn = true; none.presencePercent = 0; none.detailPercent = 0; none.airPercent = 0;
            none.delta = true;
            auto out = run(none, music);
            const double nullDb = rmsDb(out, 10.0, 14.0) - rmsDb(music, 10.0, 14.0);
            check(nullDb < -60.0, declip ? "changes: an engine that changes nothing plays silence (dB) (De-clipper on)"
                                         : "changes: an engine that changes nothing plays silence (dB)", nullDb);
        }
        Params on; on.preGainDb = -8; on.companderOn = true; on.expansionPercent = 50;
        on.impactOn = true; on.impactPercent = 50; on.vocalOn = true; on.presencePercent = 50; on.detailPercent = 25; on.airPercent = 5;
        Params held = on; held.delta = true;
        const auto eng = run(on, music), changes = run(held, music);
        const double ch = rmsDb(changes, 10.0, 14.0) - rmsDb(eng, 10.0, 14.0);
        check(ch < -6.0 && ch > -60.0, "changes: restoring plays what it adds, well below the music (dB)", ch);
        Params both = held; both.compare = true;  // the original wins
        const auto cmp = run(both, music);
        check(rmsDb(cmp, 10.0, 14.0) - rmsDb(eng, 10.0, 14.0) > -1.0, "changes: hold-to-compare wins when both are held (dB)",
              rmsDb(cmp, 10.0, 14.0) - rmsDb(eng, 10.0, 14.0));
    }

    // De-emphasis (a pre-emphasised CD): the 50/15 us curve, -0.37 dB at 1 kHz, -7.6 at 10 kHz, at 44.1 and 48 kHz.
    {
        for (double rate : {44100.0, 48000.0}) {
            auto level = [&](double hz) {
                const int n = (int) rate * 2;
                std::vector<float> v(2 * (size_t) n);
                for (int i = 0; i < n; i++) v[2 * (size_t) i] = v[2 * (size_t) i + 1] = (float) (0.1 * std::sin(2 * PI * hz * i / rate));
                Params p; p.deemphasis = true;
                Chain c(rate, 2);
                c.setParams(p);
                for (int i = 0; i + 512 <= n; i += 512) c.process(v.data() + 2 * (size_t) i, 512);
                double s = 0;
                for (int i = n / 2; i < n; i++) s += (double) v[2 * (size_t) i] * v[2 * (size_t) i];
                return 10 * std::log10(s / (n / 2)) - 10 * std::log10(0.005);
            };
            auto want = [](double hz) { return 10 * std::log10((1 + std::pow(hz / 10610.3, 2)) / (1 + std::pow(hz / 3183.1, 2))); };
            double worst = 0;
            for (double hz : {100.0, 1000.0, 5000.0, 10000.0, 16000.0}) worst = std::max(worst, std::fabs(level(hz) - want(hz)));
            check(worst < 0.15, rate > 45000 ? "de-emphasis: the 50/15 us curve at 48 kHz (worst dB off)" : "de-emphasis: the 50/15 us curve at 44.1 kHz (worst dB off)", worst);
        }
    }

    // Crossfeed: a mono signal comes out unchanged in level; a left-only bass tone reaches the right
    // ear the chosen amount quieter (Low 9.5, Medium 6, High 4.5 dB), the treble barely at all.
    {
        Params p; p.crossfeed = 2;
        const auto mono = run(p, sine(100, -20, 2.0));
        check(std::fabs(rmsDb(mono, 1.0, 2.0) - (-20.0)) < 0.2, "crossfeed: mono stays at its level (dB)", rmsDb(mono, 1.0, 2.0) + 20.0);
        const double want[] = {9.5, 6.0, 4.5};
        for (int level = 1; level <= 3; level++) {
            for (double hz : {60.0, 8000.0}) {
                auto tone = sine(hz, -20, 2.0);
                for (size_t i = 1; i < tone.size(); i += 2) tone[i] = 0;  // left only
                Params x; x.crossfeed = level;
                const auto out = run(x, tone);
                double l = 0, r = 0;
                for (int i = (int) SR; i < (int) (2 * SR); i++) { l += (double) out[2 * i] * out[2 * i]; r += (double) out[2 * i + 1] * out[2 * i + 1]; }
                const double sep = 10.0 * std::log10(l / (r + 1e-30));
                if (hz < 100) check(std::fabs(sep - want[level - 1]) < 1.0, "crossfeed: bass reaches the other ear this much quieter (dB)", sep);
                else check(sep > want[level - 1] + 10.0, "crossfeed: treble stays mostly on its side (dB)", sep);
            }
        }
    }

    // Hold-to-compare with the Headphone EQ on (engine off): the original without the EQ, at the
    // EQ's loudness.
    {
        auto noise = shapedNoise([](double) { return 1.0; }, SR, 8.0, 99);
        Params eq; eq.eqOn = true; eq.eqBandCount = 1; eq.eqBands[0] = EqBand{kEqPeak, 1000.0f, 9.0f, 0.7f};
        Params cmp = eq; cmp.compare = true;
        const auto withEq = run(eq, noise), compared = run(cmp, noise);
        const double levelDiff = rmsDb(compared, 6.0, 8.0) - rmsDb(withEq, 6.0, 8.0);
        check(std::fabs(levelDiff) < 1.0, "compare: with the EQ on, the original at the EQ's loudness (RMS dB apart; matched as LUFS)", levelDiff);
        // its spectrum is the original's: the 1 kHz boost is gone (compare the ratio 1 kHz / 100 Hz)
        auto bandRatio = [&](const std::vector<float>& v) {
            Params lo; lo.eqOn = true; lo.eqBandCount = 1;
            (void) lo;
            double a = 0, b = 0;
            // crude: correlate with 1 kHz and 100 Hz probes over 1 s
            for (double hz : {1000.0, 100.0}) {
                double re = 0, im = 0;
                for (int i = (int) (6 * SR); i < (int) (7 * SR); i++) { re += v[2 * i] * std::cos(2 * PI * hz * i / SR); im += v[2 * i] * std::sin(2 * PI * hz * i / SR); }
                (hz > 500 ? a : b) = re * re + im * im;
            }
            return 10.0 * std::log10(a / b);
        };
        const double boost = bandRatio(withEq) - bandRatio(noise), held = bandRatio(compared) - bandRatio(noise);
        check(boost > 6.0 && std::fabs(held) < 1.0, "compare: the EQ's boost is gone while held (dB left of +9)", held);
    }

    // The match is loudness as heard (K-weighted, BS.1770), not plain RMS: a sub-bass boost counts
    // for less than its RMS, a treble boost for more.
    {
        auto noise = shapedNoise([](double f) { return 1000.0 / std::max(f, 20.0); }, SR, 8.0, 5);  // pink-ish
        auto matchFor = [&](int type, float hz, float db, double& rmsDiff) {
            Params eq; eq.eqOn = true; eq.eqBandCount = 1; eq.eqBands[0] = EqBand{type, hz, db, 0.7f};
            Chain c(SR, 2);
            c.setParams(eq);
            auto out = noise;
            for (size_t i = 0; i + 1024 <= out.size(); i += 1024) c.process(out.data() + i, 512);
            rmsDiff = rmsDb(out, 6.0, 8.0) - rmsDb(noise, 6.0, 8.0);
            return (double) c.meters().compareDb;
        };
        double rmsBass, rmsTreble;
        const double bass = matchFor(kEqLowShelf, 50.0f, 12.0f, rmsBass), treble = matchFor(kEqHighShelf, 3000.0f, 9.0f, rmsTreble);
        check(bass < rmsBass - 1.0, "compare: a sub-bass boost counts for less than its RMS (dB below)", rmsBass - bass);
        check(treble > rmsTreble + 0.5, "compare: a treble boost counts for more than its RMS (dB above)", treble - rmsTreble);
    }

    // True resolution (pass 1): bits used and where the treble stops dead.
    {
        struct Mem : SongReader {
            std::vector<float> v; size_t pos = 0;
            int read(float* out, int maxFrames) override {
                const int n = (int) std::min<size_t>((size_t) maxFrames, (v.size() - pos) / 2);
                std::copy(v.begin() + (long) pos, v.begin() + (long) (pos + 2 * (size_t) n), out);
                pos += 2 * (size_t) n;
                return n;
            }
            bool rewind() override { pos = 0; return true; }
        };
        // Sines every 100 Hz up to [topHz] (random phases), [rollOff] dB/octave above 10 kHz, on a [bits] grid (0: none).
        auto tones = [](double sr, double topHz, double rollOff, int bits, double seconds) {
            Mem m;
            const int n = (int) (sr * seconds);
            m.v.assign(2 * (size_t) n, 0.0f);
            unsigned rng = 4242;
            std::vector<double> freqs, amps, phases;
            for (double f = 100; f <= topHz; f += 100) {
                rng = rng * 1664525u + 1013904223u;
                freqs.push_back(f);
                amps.push_back(0.004 * (f > 10000 ? std::pow(10.0, -rollOff * std::log2(f / 10000) / 20) : 1.0));
                phases.push_back(2 * PI * (rng >> 8) / 16777216.0);
            }
            for (size_t k = 0; k < freqs.size(); k++) {
                const double w = 2 * PI * freqs[k] / sr;
                for (int i = 0; i < n; i++) m.v[2 * (size_t) i] += (float) (amps[k] * std::sin(w * i + phases[k]));
            }
            for (int i = 0; i < n; i++) {
                float x = m.v[2 * (size_t) i];
                if (bits > 0) x = (float) (std::nearbyint((double) x * std::ldexp(1.0, bits - 1)) / std::ldexp(1.0, bits - 1));
                m.v[2 * (size_t) i] = m.v[2 * (size_t) i + 1] = x;
            }
            return m;
        };
        auto up = tones(96000, 21900, 0, 24, 4.0);
        const auto mu = measureSong(up, 96000, 2, 0.0f);
        check(std::fabs(mu.cliffHz - 22000) <= 800, "resolution: a 96 kHz file with nothing above 22 kHz (upsampled) (Hz)", mu.cliffHz);
        check(mu.bitsUsed == 24, "resolution: 24-bit samples use 24 bits", mu.bitsUsed);
        auto hi = tones(96000, 47000, 0, 24, 4.0);
        const auto mh = measureSong(hi, 96000, 2, 0.0f);
        check(mh.cliffHz == 0, "resolution: real hi-res (content to the top): no cliff (Hz)", mh.cliffHz);
        auto soft = tones(96000, 47000, 12, 24, 4.0);
        const auto ms = measureSong(soft, 96000, 2, 0.0f);
        check(ms.cliffHz == 0, "resolution: a gradual roll-off isn't a cliff (Hz)", ms.cliffHz);
        auto lossy = tones(44100, 16000, 0, 16, 4.0);
        const auto ml = measureSong(lossy, 44100, 2, 0.0f);
        check(std::fabs(ml.cliffHz - 16000) <= 800, "resolution: a lossy-looking cliff at 16 kHz (Hz)", ml.cliffHz);
        check(ml.bitsUsed == 16, "resolution: 16-bit samples use 16 bits", ml.bitsUsed);
        auto f32 = tones(48000, 20000, 0, 0, 1.0);
        check(measureSong(f32, 48000, 2, 0.0f).bitsUsed == 32, "resolution: float samples are finer than 24-bit", 0);
    }

    // Integrated loudness (BS.1770-4), for ReplayGain from the analysis.
    {
        struct Mem : SongReader {
            std::vector<float> v; size_t pos = 0;
            int read(float* out, int maxFrames) override {
                const int n = (int) std::min<size_t>((size_t) maxFrames, (v.size() - pos) / 2);
                std::copy(v.begin() + (long) pos, v.begin() + (long) (pos + 2 * (size_t) n), out);
                pos += 2 * (size_t) n;
                return n;
            }
            bool rewind() override { pos = 0; return true; }
        };
        // A 1 kHz sine at peak 0.1 on both channels: -20.0 LUFS (K-weighting is ~+0.69 dB at 1 kHz,
        // which BS.1770's -0.691 cancels). Gating: added silence and a quiet passage don't count.
        // Expected values from pyloudnorm (a reference BS.1770 implementation) for the same
        // signals: -20.03, -20.17, -20.17 (the blocks across each edge count too).
        auto sine = [](double sr, double amp, double seconds, double silence) {
            Mem m;
            const long n = std::lround(sr * seconds), q = std::lround(sr * silence);
            for (long i = 0; i < n + q; i++) {
                const float v = i < n ? (float) (amp * std::sin(2.0 * 3.14159265358979 * 1000.0 * i / sr)) : 0.0f;
                m.v.push_back(v); m.v.push_back(v);
            }
            return m;
        };
        auto a = sine(48000, 0.1, 5.0, 0.0);
        const float la = measureSong(a, 48000, 2, 0.0f).loudnessLufs;
        check(std::fabs(la + 20.03f) < 0.1f, "loudness: 1 kHz at -20 dBFS peak, stereo = -20 LUFS", la);
        auto b = sine(44100, 0.1, 5.0, 5.0);
        const float lb = measureSong(b, 44100, 2, 0.0f).loudnessLufs;
        check(std::fabs(lb + 20.17f) < 0.1f, "loudness: silence is gated out (absolute gate)", lb);
        // Loud part + a part 20 dB quieter: the quiet part falls under the relative gate.
        Mem c = sine(48000, 0.1, 5.0, 0.0);
        auto quiet = sine(48000, 0.01, 5.0, 0.0);
        c.v.insert(c.v.end(), quiet.v.begin(), quiet.v.end());
        const float lc = measureSong(c, 48000, 2, 0.0f).loudnessLufs;
        check(std::fabs(lc + 20.17f) < 0.1f, "loudness: a passage 20 dB down is gated out (relative gate)", lc);
        auto none = sine(48000, 0.0, 2.0, 0.0);
        check(measureSong(none, 48000, 2, 0.0f).loudnessLufs <= -199.0f, "loudness: digital silence has none", 0);
        // The gain the analysis plays with doesn't change the file's own loudness.
        auto d = sine(48000, 0.1, 5.0, 0.0);
        const float ld = measureSong(d, 48000, 2, -6.0f).loudnessLufs;
        check(std::fabs(ld + 20.03f) < 0.1f, "loudness: measured before the analysis gain", ld);
    }

    // Song analysis: a song in memory, read like a file.
    {
        struct MemReader : SongReader {
            const std::vector<float>& v; size_t pos = 0;
            explicit MemReader(const std::vector<float>& s) : v(s) {}
            int read(float* out, int maxFrames) override {
                const int n = (int) std::min<size_t>((size_t) maxFrames, (v.size() - pos) / 2);
                std::copy(v.begin() + (long) pos, v.begin() + (long) (pos + 2 * (size_t) n), out);
                pos += 2 * (size_t) n;
                return n;
            }
            bool rewind() override { pos = 0; return true; }
        };
        // 30 s: a quiet passage, then loud hits that need the limiter after 20 s.
        const int n = (int) (30.0 * SR);
        std::vector<float> song(2 * n);
        unsigned rng = 777;
        for (int i = 0; i < n; i++) {
            rng = rng * 1664525u + 1013904223u;
            const float noise = ((rng >> 8) / 16777216.0f - 0.5f);
            const double t = (double) i / SR;
            const float level = t < 20.0 ? 0.25f : 1.9f;  // peaks at -0.4 dBFS after 20 s
            const float am = 0.6f + 0.4f * (float) std::sin(2 * PI * 2.0 * t);
            song[2 * i] = song[2 * i + 1] = level * noise * am;
        }
        Params e; e.companderOn = true; e.expansionPercent = 50; e.impactOn = true; e.impactPercent = 30; e.limiterOn = true;
        MemReader reader(song);
        const SongMeasure m = measureSong(reader, SR, 2, e.preGainDb);
        check(m.ok && m.hasOpening, "analysis: the song's opening is learned", m.ok);
        check(m.clipsPerSecond == 0.0f, "analysis: an unclipped song has no clips", m.clipsPerSecond);
        const float hold = limiterHoldFor(reader, SR, 2, e, 1.0f, &m.opening);
        check(hold < -0.5f, "analysis: the limiter level the song will need (dB)", hold);
        // Live, as today: the limiter steps down after 20 s. Started from the analysis: no step.
        for (bool seeded : {false, true}) {
            auto live = song;
            Chain c(SR, 2);
            c.setParams(e);
            if (seeded) c.seedSong(&m.opening, hold);
            float first = 1, last = 0;
            for (int i = 0; i + 512 <= n; i += 512) {
                c.process(live.data() + 2 * i, 512);
                if (i < (int) SR && i > (int) (0.1 * SR)) first = std::min(first, c.meters().limiterDb);
                last = c.meters().limiterDb;
            }
            if (seeded) {
                check(std::fabs(first - hold) < 0.05f, "analysis: the limiter holds the song's level from its start (dB)", first);
                check(std::fabs(last - hold) < 0.05f, "...and still at the end: no step mid-song (dB)", last);
            } else {
                check(first > -0.01f && last < -0.5f, "analysis: without it, the limiter steps down mid-song (dB at the end)", last);
            }
        }
        // Effects: nothing processing = nothing measured; the engine at work = measured changes.
        {
            auto quiet = song;
            for (float& v : quiet) v *= 0.25f;  // (the limiter always runs here: below its ceiling)
            MemReader quietReader(quiet);
            Params off;
            const SongEffects none = playThrough(quietReader, SR, 2, off, 1.0f, nullptr);
            const float most = std::max({std::fabs(none.hiDb), std::fabs(none.subDb), std::fabs(none.presenceDb), std::fabs(none.topDb), std::fabs(none.lraDb)});
            check(none.ok && most < 0.05f, "effects: an untouched song measures no change (largest dB)", most);
            Params busy = e; busy.impactPercent = 100; busy.expansionPercent = 50;
            const SongEffects some = playThrough(quietReader, SR, 2, busy, 1.0f, &m.opening);
            check(some.ok && some.subDb > 0.4f, "effects: Impact at 100 % lifts the sub-bass on beats (dB, the auto rule's trigger)", some.subDb);
            check(std::fabs(some.holdDb - limiterHoldFor(quietReader, SR, 2, busy, 1.0f, &m.opening)) < 1e-6f, "effects: the same limiter level as limiterHoldFor", some.holdDb);
            // Bass Restoration's own cost to the bass body, only when asked for; the rest stays the same.
            const SongEffects bass = playThrough(quietReader, SR, 2, busy, 1.0f, &m.opening, nullptr, 0, 0, true);
            check(some.bassBodyDb == 0.0f && bass.bassBodyDb < -0.02f && bass.bassBodyDb > -3.0f, "effects: what Bass Restoration takes from the bass body (dB)", bass.bassBodyDb);
            check(bass.holdDb == some.holdDb && bass.subDb == some.subDb && bass.restore == some.restore, "effects: ...measured without changing the others", bass.subDb);
            // The level change, Pre-gain aside.
            check(std::fabs(none.levelDb) < 0.01f, "effects: an untouched song keeps its level (dB)", none.levelDb);
            // Hits every 0.4 s over a steady tone: that's the gap; without them there's none.
            std::vector<float> beat((size_t) (20 * SR) * 2), steady((size_t) (20 * SR) * 2);
            for (size_t i = 0; i < beat.size() / 2; i++) {
                const double t = (double) i / SR, hit = std::fmod(t, 0.4);
                steady[2 * i] = steady[2 * i + 1] = (float) (0.05 * std::sin(2 * PI * 440 * t));
                beat[2 * i] = beat[2 * i + 1] = (float) (steady[2 * i] + 0.4 * std::exp(-hit * 25.0) * std::sin(2 * PI * 100 * t));
            }
            MemReader beatReader(beat), steadyReader(steady);
            const float gap = playThrough(beatReader, SR, 2, off, 1.0f, nullptr).hitGapMs;
            check(std::fabs(gap - 400.0f) < 11.0f, "effects: the time between hits (ms)", gap);
            check(playThrough(steadyReader, SR, 2, off, 1.0f, nullptr).hitGapMs == 0.0f, "effects: a steady tone has no hits", 0);
            // Transition is a level: down by itself x Dynamics x the restore amount (what auto divides by).
            Params lower; lower.companderOn = true; lower.expansionPercent = 40; lower.preGainDb = -8;
            const float at0 = playThrough(steadyReader, SR, 2, lower, 1.0f, nullptr).levelDb;
            lower.transitionDb = 3;
            const SongEffects moved = playThrough(steadyReader, SR, 2, lower, 1.0f, nullptr);
            const float want = -3.0f * 0.4f * moved.restore;
            check(want < -0.3f && std::fabs(moved.levelDb - at0 - want) < 0.25f, "effects: Transition turns the song down as reckoned (dB)", moved.levelDb - at0);
            // A section: only it is played (the loud part after 20 s needs the limiter, the quiet start doesn't).
            const SongEffects early = playThrough(reader, SR, 2, e, 1.0f, nullptr, nullptr, 2.0, 10.0);
            const SongEffects late = playThrough(reader, SR, 2, e, 1.0f, nullptr, nullptr, 22.0, 6.0);
            check(early.ok && early.holdDb > -0.01f, "effects: a quiet section alone isn't limited (dB)", early.holdDb);
            check(late.ok && late.holdDb < -0.5f, "effects: a loud section alone is (dB)", late.holdDb);
        }
        // A clipped song: the De-clipper's detection counts its clips.
        auto clipped = song;
        for (float& v : clipped) v = std::clamp(v * 2.0f, -0.5f, 0.5f);
        MemReader clippedReader(clipped);
        const SongMeasure mc = measureSong(clippedReader, SR, 2, 0.0f);
        check(mc.clipsPerSecond >= kAutoDeclipPerSecond, "analysis: a clipped song's clips per second (Auto threshold 1)", mc.clipsPerSecond);
        // De-clipper Auto on an unclipped song: the stage runs (same delay) but rebuilds nothing.
        Params d; d.declipOn = true; d.declipRepair = false;
        auto out = clipped;
        {
            Chain c(SR, 2); c.setParams(d);
            for (int i = 0; i + 512 <= n; i += 512) c.process(out.data() + 2 * i, 512);
        }
        Chain probe(SR, 2);
        Params on; on.declipOn = true; probe.setParams(on);
        const int delay = (int) std::lround(std::pow(2.0, std::round(std::log2(0.0116 * SR))));
        double maxDiff = 0;
        const int processed = n / 512 * 512;
        for (int i = delay + 10; i < processed; i++) maxDiff = std::max(maxDiff, (double) std::fabs(out[2 * i] - clipped[2 * (i - delay)]));
        check(maxDiff == 0.0, "De-clipper Auto, unclipped song: the audio passes delayed, untouched", maxDiff);
    }

    // The limiter seeded lower than the previous song rises to it; seeded below a hold it goes down.
    {
        TruePeakLimiter l;
        l.setup(SR, 2, -1.05f);
        float x[kMaxChannels] = {0.1f, 0.1f};
        l.seedHold(dbToGainTest(-3.0f));
        float g = 1;
        for (int i = 0; i < 1000; i++) { x[0] = x[1] = 0.1f; g = l.process(x); }
        check(std::fabs(20 * std::log10(g) + 3.0) < 0.01, "limiter seed: held at the seeded level on quiet audio (dB)", 20 * std::log10(g));
        l.newSong();
        l.seedHold(dbToGainTest(-1.0f));
        for (int i = 0; i < (int) (0.2 * SR); i++) { x[0] = x[1] = 0.1f; g = l.process(x); }
        check(std::fabs(20 * std::log10(g) + 1.0) < 0.01, "limiter seed: rises to the next song's level (dB)", 20 * std::log10(g));
    }

    // Deep Bass: the octave below the upper bass, only as far as the song lacks it.
    {
        // Level (dB) of [hz] in [v]'s left channel from 6 s on.
        auto level = [](const std::vector<float>& v, double hz) {
            const size_t from = (size_t) (6 * SR), n = v.size() / 2 - from;
            double c = 0, s = 0;
            for (size_t i = 0; i < n; i++) {
                const double w = 0.5 - 0.5 * std::cos(2 * PI * (double) i / (double) n), x = v[2 * (from + i)] * w, a = 2 * PI * hz * (double) i / SR;
                c += x * std::cos(a);
                s += x * std::sin(a);
            }
            return 20 * std::log10(4 * std::sqrt(c * c + s * s) / (double) n + 1e-9);
        };
        Params p; p.deepBassOn = true; p.deepBassPercent = 50;
        const auto note = sine(80, -20, 12);
        const auto out = run(p, note);
        const double in80 = level(note, 80), sub40 = level(out, 40);
        check(std::fabs(sub40 - (in80 - 6.02)) < 0.5, "deep bass: 80 Hz gets 40 Hz, 6 dB under it at 50 % (dB)", sub40 - in80);
        check(std::fabs(level(out, 80) - in80) < 0.001, "deep bass: the note itself is untouched (dB)", level(out, 80) - in80);
        const double other = std::max({level(out, 20), level(out, 120), level(out, 160)}) - in80;
        check(other < -55, "deep bass: a clean tone, no harmonics (dB)", other);
        // The song has its own 40 Hz at that level: nothing added, bit for bit.
        auto full = note;
        const auto low = sine(40, -24, 12);
        for (size_t i = 0; i < full.size(); i++) full[i] += low[i];
        const auto kept = run(p, full);
        double diff = 0;
        for (size_t i = (size_t) (2 * 8 * SR); i < full.size(); i++) diff = std::fmax(diff, std::fabs(kept[i] - full[i]));
        check(diff < 1e-5, "deep bass: a song with enough of its own gets nothing", diff);
        // Voices and treble: nothing below them.
        const auto voice = sine(300, -20, 12);
        const auto same = run(p, voice);
        diff = 0;
        for (size_t i = 0; i < voice.size(); i++) diff = std::fmax(diff, std::fabs(same[i] - voice[i]));
        check(diff < 1e-4, "deep bass: 300 Hz makes none", diff);
        // Hold to hear the changes: only the added tone.
        Params d = p; d.delta = true;
        const auto only = run(d, note);
        check(level(only, 80) - in80 < -80 && std::fabs(level(only, 40) - sub40) < 0.01, "deep bass: the changes alone are the added tone (80 Hz left, dB)", level(only, 80) - in80);
        // A gapless join under a held note: no step in what's added, and learned again.
        Chain c(SR, 2);
        c.setParams(p);
        auto held = sine(80, -20, 14);
        const int half = (int) (7 * SR);
        c.process(held.data(), half);
        c.newSong();
        c.process(held.data() + 2 * half, (int) held.size() / 2 - half);
        double step = 0;
        for (int i = half - 200; i < half + 200; i++) step = std::fmax(step, std::fabs(held[2 * (i + 1)] - 2 * held[2 * i] + held[2 * (i - 1)]));
        check(step < 2.5e-5, "deep bass: no click at a gapless join (2nd difference)", step);
        check(std::fabs(level(held, 40) - sub40) < 3, "deep bass: ...and the next song gets its own amount", level(held, 40) - in80);
        check(c.meters().deepBassDb > -7 && c.meters().deepBassDb < -5.5, "deep bass: the meter reads what's added (dB)", c.meters().deepBassDb);
        // Mono, and at the hi-res rates.
        for (double rate : {44100.0, 192000.0}) {
            Chain h(rate, 1);
            h.setParams(p);
            double e = 0;
            float block[256];
            long at = 0;
            for (; at < (long) (10 * rate);) {
                for (float& v : block) v = (float) (0.1 * std::sin(2 * PI * 80 * (double) at++ / rate));
                float dry[256];
                std::copy(block, block + 256, dry);
                h.process(block, 256);
                if (at > (long) (8 * rate)) for (int k = 0; k < 256; k++) e += (block[k] - dry[k]) * (block[k] - dry[k]);
            }
            const double db = 10 * std::log10(e / (2 * rate) / (0.1 * 0.1 / 2));
            check(std::fabs(db + 6.0) < 0.6, rate < 50000 ? "deep bass: mono at 44.1 kHz (dB)" : "deep bass: ...and at 192 kHz (dB)", db);
        }
    }

    // Harshness Control: only what sticks out against the voice, and nothing else.
    {
        Params p; p.harshOn = true; p.harshPercent = 50;
        // A voice (300 Hz) with a 0.2 s "s" (noise, 5-9 kHz) once a second from 2 s on, [sDb] against it.
        auto song = [](double sDb, double seconds) {
            auto v = sine(300, -20, seconds);
            uint32_t r = 1;
            double l1 = 0, l2 = 0, b1 = 0;  // a resonator at 7 kHz over white noise
            const double w = 2 * PI * 7000 / SR, rr = 0.8;
            for (size_t i = 0; i < v.size() / 2; i++) {
                r = r * 1664525u + 1013904223u;
                const double white = (double) (int32_t) r / 2147483648.0;
                const double y = white + 2 * rr * std::cos(w) * l1 - rr * rr * l2;
                l2 = l1; l1 = y;
                const double hp = y - b1; b1 = y;
                const double t = (double) i / SR, in = std::fmod(t, 1.0);
                const double s = t >= 2 && in < 0.2 ? 0.1 * std::pow(10.0, sDb / 20) * 0.6 * hp * std::min(1.0, std::min(in, 0.2 - in) / 0.005) : 0.0;
                v[2 * i] += (float) s; v[2 * i + 1] += (float) s;
            }
            return v;
        };
        // The power above the voice (first difference: 300 Hz falls away), in the "s" or between them.
        auto treble = [](const std::vector<float>& v, bool inS) {
            double e = 0; long n = 0;
            for (size_t i = (size_t) (4 * SR); i + 2 < v.size() / 2; i++) {
                const double in = std::fmod((double) i / SR, 1.0);
                if (inS ? (in < 0.03 || in > 0.17) : (in < 0.5 || in > 0.95)) continue;
                const double d = v[2 * i + 2] - 2.0 * v[2 * i] + v[2 * i - 2];
                e += d * d; n++;
            }
            return 10 * std::log10(e / (double) n + 1e-20);
        };
        const auto sharp = song(6, 12);
        const auto soft = run(p, sharp);
        const double cut = treble(soft, true) - treble(sharp, true);
        check(cut < -6 && cut > -20, "harshness: a sharp s is turned down (dB)", cut);
        double diff = 0;
        for (size_t i = (size_t) (4 * SR); i < sharp.size() / 2; i++) {
            const double in = std::fmod((double) i / SR, 1.0);
            if (in > 0.7 && in < 0.99) diff = std::fmax(diff, std::fabs(soft[2 * i] - sharp[2 * i]));
        }
        check(diff < 1e-5, "harshness: ...and the voice between them comes through (-80 dB)", diff);
        Params strong = p; strong.harshPercent = 100;
        Params weak = p; weak.harshPercent = 10;
        Params none = p; none.harshPercent = 0;
        const double more = treble(run(strong, sharp), true) - treble(sharp, true), less = treble(run(weak, sharp), true) - treble(sharp, true);
        check(more < cut - 2 && less > cut + 2, "harshness: more acts harder, less softer (dB)", more);
        const auto zero = run(none, sharp);
        diff = 0;
        for (size_t i = 0; i < sharp.size(); i++) diff = std::fmax(diff, std::fabs(zero[i] - sharp[i]));
        check(diff == 0, "harshness: 0 % does nothing", diff);
        // An ordinary s, well under the voice, stays; so does a steady bright sound at a usual level.
        const auto mild = song(-22, 12);
        const auto kept = run(p, mild);
        diff = 0;
        for (size_t i = (size_t) (2 * SR); i < mild.size(); i++) diff = std::fmax(diff, std::fabs(kept[i] - mild[i]));
        check(diff < 1e-6, "harshness: a mild s is left alone", diff);
        // Music starting out of silence isn't taken for an s: its attack stays (within -45 dB).
        diff = 0;
        for (size_t i = 0; i < (size_t) SR; i++) diff = std::fmax(diff, std::fabs(kept[i] - mild[i]));
        check(diff < 0.1 * 0.0056, "harshness: an attack after silence stays", diff);
        // Quieter music is treated the same: it's the balance that counts.
        auto quiet = sharp;
        for (float& v : quiet) v *= 0.05f;
        const double cutQuiet = treble(run(p, quiet), true) - treble(quiet, true);
        check(std::fabs(cutQuiet - cut) < 0.3, "harshness: the same at -26 dB (dB)", cutQuiet);
        // Both channels alike, so the voice doesn't move: an s in the left only is cut by one gain.
        auto left = sharp;
        for (size_t i = 0; i < left.size() / 2; i++) left[2 * i + 1] *= 0.5f;
        const auto l = run(p, left);
        diff = 0;
        for (size_t i = 0; i < left.size() / 2; i++) diff = std::fmax(diff, std::fabs(l[2 * i] - 2.0 * l[2 * i + 1]));
        check(diff < 1e-6, "harshness: the stereo picture holds", diff);
        Chain c(SR, 2);
        c.setParams(p);
        auto m = sharp;
        c.process(m.data(), (int) (4.1 * SR));
        check(c.meters().harshDb < -3, "harshness: the meter shows the cut (dB)", c.meters().harshDb);
    }

    // Low-volume listening: the bass kept, the rest lowered, as ISO 226 asks; never louder.
    {
        auto gainAt = [](double hz, float shelf, double rate) {
            Params p; p.companderOn = p.impactOn = p.bassOn = p.vocalOn = p.limiterOn = false; p.preGainDb = 0; p.lowVolumeDb = shelf;
            Chain c(rate, 2);
            c.setParams(p);
            std::vector<float> v((size_t) (2 * rate) * 2);
            for (size_t i = 0; i < v.size() / 2; i++) v[2 * i] = v[2 * i + 1] = (float) (0.5 * std::sin(2 * PI * hz * (double) i / rate));
            c.process(v.data(), (int) v.size() / 2);
            double e = 0;
            for (size_t i = (size_t) rate; i < v.size() / 2; i++) e += (double) v[2 * i] * v[2 * i];
            return 10 * std::log10(e / rate / 0.125);
        };
        // 20 dB below the usual volume, in full: against 1 kHz, the standard's own values.
        for (double rate : {44100.0, 192000.0}) {
            const double mid = gainAt(1000, 10.6f, rate);
            check(std::fabs(gainAt(63, 10.6f, rate) - mid - 7.6) < 0.35, "low volume: 63 Hz as ISO 226 (dB)", gainAt(63, 10.6f, rate) - mid);
            check(std::fabs(gainAt(125, 10.6f, rate) - mid - 5.5) < 0.35, "low volume: 125 Hz (dB)", gainAt(125, 10.6f, rate) - mid);
            check(std::fabs(gainAt(315, 10.6f, rate) - mid - 2.5) < 0.35, "low volume: 315 Hz (dB)", gainAt(315, 10.6f, rate) - mid);
        }
        double most = -100;
        for (double hz : {20.0, 40.0, 80.0, 160.0, 640.0, 2560.0, 10000.0, 18000.0}) most = std::fmax(most, gainAt(hz, 12, 48000));
        check(most <= 0.01, "low volume: nothing gets louder (dB)", most);
        check(std::fabs(gainAt(10000, 12, 48000) + 12) < 0.3, "low volume: the rest is lowered by the shelf (dB)", gainAt(10000, 12, 48000));
        check(gainAt(63, 0, 48000) == gainAt(63, -5, 48000) && std::fabs(gainAt(63, 0, 48000)) < 1e-6, "low volume: at the usual volume nothing changes", gainAt(63, 0, 48000));
        // The volume turned while a low tone plays: no click (the steps between samples stay the tone's).
        Params p; p.companderOn = p.impactOn = p.bassOn = p.vocalOn = p.limiterOn = false; p.preGainDb = 0;
        Chain c(SR, 2);
        c.setParams(p);
        auto v = sine(60, -6, 3);
        double step = 0, before = 0, last = 0;
        const int block = 480, blocks = (int) (v.size() / 2) / block;
        for (int b = 0; b < blocks; b++) {
            if (b == 100) p.lowVolumeDb = 12;
            if (b == 200) p.lowVolumeDb = 0;
            c.setParams(p);
            c.process(v.data() + (size_t) b * block * 2, block);
            for (int i = 0; i < block; i++) {
                const double y = v[((size_t) b * block + (size_t) i) * 2];
                if (b > 0 || i > 0) (b < 100 ? before : step) = std::fmax(b < 100 ? before : step, std::fabs(y - last));
                last = y;
            }
        }
        check(step < before * 1.1, "low volume: turning the volume makes no click", step / before);
        auto clean = sine(60, -6, 3);
        double diff = 0;
        for (size_t i = v.size() - 2 * (size_t) SR / 2; i < v.size(); i++) diff = std::fmax(diff, std::fabs(v[i] - clean[i]));
        check(diff == 0, "low volume: back at the usual volume the music is untouched again", diff);
    }

    // Loudness boost: makes up for Pre-gain, never over -1 dBTP, and lets go after a peak.
    {
        auto boosted = [](float pre, float extra) {
            Params p; p.companderOn = p.impactOn = p.bassOn = p.vocalOn = false; p.limiterOn = true;
            p.preGainDb = pre; p.boostOn = true; p.boostDb = extra;
            return p;
        };
        const double quiet = rmsDb(run(boosted(-8, 0), sine(1000, -30, 2)), 1, 2);
        check(std::fabs(quiet + 30) < 0.01, "boost: Normal plays at the level of the engine off (dB)", quiet);
        const double strong = rmsDb(run(boosted(-8, 3), sine(1000, -30, 2)), 1, 2);
        check(std::fabs(strong + 27) < 0.01, "boost: Strong plays 3 dB louder (dB)", strong);
        for (double hz : {50.0, 997.0, 11025.0}) {  // (11025: peaks between the samples)
            auto out = run(boosted(-8, 6), sine(hz, -3.5, 3));
            Chain meter(SR, 2);  // the holding limiter as a true-peak meter: exactly -1 dBTP needs nothing
            Params q; q.companderOn = q.impactOn = q.bassOn = q.vocalOn = false; q.limiterOn = true; q.preGainDb = 0;
            meter.setParams(q);
            const int from = (int) SR / 2;  // (the tone's hard start rings in any true-peak meter)
            meter.process(out.data() + 2 * from, (int) out.size() / 2 - from);
            check(meter.meters().limiterDb > -0.1f, "boost: at or below -1 dBTP (dB over it)", meter.meters().limiterDb);
        }
        // A loud burst in quiet music: turned down for it, back up after.
        auto v = sine(1000, -30, 6), burst = sine(1000, -4, 6);
        for (size_t i = 2 * (size_t) (2 * SR); i < 2 * (size_t) (2.05 * SR); i++) v[i] = burst[i];
        auto out = run(boosted(0, 6), v);
        check(rmsDb(out, 2.01, 2.04) < -3.5, "boost: the burst is limited (dB)", rmsDb(out, 2.01, 2.04));
        check(std::fabs(rmsDb(out, 3, 4) + 24) < 0.3 && std::fabs(rmsDb(out, 5, 6) + 24) < 0.05, "boost: back up a second later, not held for the song (dB)", rmsDb(out, 3, 4));
        // Switched while playing: no click, and off again the music is untouched.
        Params off = boosted(0, 0); off.boostOn = off.limiterOn = false;
        Chain c(SR, 2);
        c.setParams(off);
        auto t = sine(60, -20, 6);
        const auto clean = t;
        double step = 0, last = 0;
        const int block = 480;
        for (int b = 0; b < (int) (t.size() / 2) / block; b++) {
            if (b == 100) c.setParams(boosted(0, 6));
            if (b == 300) c.setParams(off);
            c.process(t.data() + (size_t) b * block * 2, block);
            for (int i = 0; i < block; i++) { const double y = t[((size_t) b * block + i) * 2]; step = std::fmax(step, std::fabs(y - last)); last = y; }
        }
        const double tone = 2 * PI * 60 / SR * std::pow(10, -14 / 20.0) * std::sqrt(2.0);
        check(step < tone * 1.5, "boost: switching it makes no click (steps against the tone's)", step / tone);
        double diff = 0;
        for (size_t i = t.size() - (size_t) SR; i < t.size(); i++) diff = std::fmax(diff, std::fabs(t[i] - clean[i]));
        check(diff == 0, "boost: off again, the music is untouched", diff);
    }

    std::printf(failures ? "%d DSP test(s) FAILED\n" : "DSP tests passed\n", failures);
    return failures ? 1 : 0;
}
