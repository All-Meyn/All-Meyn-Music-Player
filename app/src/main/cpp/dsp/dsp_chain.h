// All-Meyn DSP chain: Pre-gain and a De-clipper first, then Compressor/Expander (4 bands), Bass Restoration,
// Impact Restoration, Vocal & Detail Restoration, and an output stage (Volume, True-peak limiter).
// Each processor has its own crossovers and detectors, its own on/off (crossfaded, so toggling never
// clicks), and the processors run in the order given (the app sends a fixed one).
//
// The De-clipper rebuilds the tops of hard-clipped waveforms (runs of identical samples at the
// song's loudest level) with a curve that follows the slopes going into and out of the clip. The
// True-peak limiter keeps the output, including the peaks between samples (4x / 2x oversampled),
// at or below -1 dBTP with a 1.5 ms look-ahead, and holds the lowest level it needed until the
// next song (no pumping); until it first needs to, it leaves the audio untouched. Both
// delay the audio slightly while on (about 1.5 ms each) and crossfade with the undelayed audio when
// switched, so the chain is not delayed at all with them off.
//
// Vocal & Detail Restoration works on the mid (L+R) signal only, so the stereo image is kept:
// Presence lifts consonant attacks in the 300 Hz - 4.5 kHz vocal band, Detail gently raises that
// band when it's quiet (upward expansion, up to about +3 dB), and Air adds harmonics and lift
// above about 9 kHz, generated at twice the sample rate so they don't alias. On lossy sources
// (MP3, AAC...) the harmonics come from the octave below the codec's treble cutoff, so they fill
// the empty band above it; the cutoff comes from the file's bitrate (setSource) and is confirmed
// or corrected by CutoffDetector.
//
// Headphone EQ (parametric, after the processors and before the output stage): up to kMaxEqBands
// RBJ-cookbook biquads (peak, low/high shelf, low/high pass) plus a preamp, in double precision so
// low shelves stay exact at high sample rates. The same filters AutoEq and EqualizerAPO use, so an
// imported ParametricEQ.txt sounds as intended.
//
// The maths and constants are ported from Tetra-Expand (github.com/All-Meyn/Tri-Expand,
// Source/DSP/MultiBandExpander.* and ExpanderConstants.h, GPLv3) without JUCE: the
// Linkwitz-Riley filters reproduce juce::dsp::LinkwitzRileyFilter's TPT structure and the
// parameter smoothing reproduces juce::SmoothedValue (linear, 50 ms). Differences from the plugin:
// impact and bass restoration are separate processors instead of terms in the expander's band
// gain; Expansion goes down to -50 % (compression, ratio down to 1:0.5); no Auto Transition and
// no Auto Headroom.
//
// Real-time safe: process() never allocates.
#pragma once

#include <atomic>
#include <vector>

#include "convolver.h"

namespace allmeyn::dsp {

/** ITU BS.1770 K-weighting at [sampleRate]: the treble shelf and the 38 Hz highpass, each b0 b1 b2 a1 a2. */
void kWeightingCoeffs(double sampleRate, double shelf[5], double highpass[5]);

constexpr int kBands = 4;
constexpr int kMaxChannels = 2;

constexpr int kMaxEqBands = 20;

/** Headphone EQ filter types (EqualizerAPO PK, LSC, HSC, LPQ, HPQ). */
enum EqType : int { kEqPeak = 0, kEqLowShelf = 1, kEqHighShelf = 2, kEqLowPass = 3, kEqHighPass = 4 };

struct EqBand {
    int   type = kEqPeak;
    float freqHz = 1000.0f;
    float gainDb = 0.0f;   // peak and shelves only
    float q = 0.707f;
    bool operator==(const EqBand& o) const { return type == o.type && freqHz == o.freqHz && gainDb == o.gainDb && q == o.q; }
};

/** Which processor sits in a chain slot. */
enum Processor : int { kCompander = 0, kBass = 1, kImpact = 2, kVocal = 3, kNumProcessors = 4 };

struct Params {
    // Compressor / Expander
    bool  companderOn = false;
    float expansionPercent = 25.0f;  // -50..+50: ratio 1:0.5 .. 1:1.5 (negative = compression)
    float transitionDb = 0.0f;       // pivot: dB from each band's own average level in the song
    float hfTransitionDb = 0.0f;     // offset on the top band's pivot
    // Bass Restoration
    bool  bassOn = false;
    float bassPercent = 50.0f;       // 0..100: expansion ratio +0..+0.5 below 150 Hz
    float bassTransitionDb = 0.0f;   // pivot of the bass band: dB from its average level in the song
    // Impact Restoration
    bool  impactOn = false;
    float impactPercent = 50.0f;     // 0..100: ceiling of the boost, 100 % = +12 dB
    float impactReleaseMs = 200.0f;  // 25..1500
    // Vocal & Detail Restoration
    bool  vocalOn = false;
    float presencePercent = 50.0f;   // 0..100: consonant / attack lift in the vocal band
    float detailPercent = 50.0f;     // 0..100: upward expansion of the quiet vocal band
    float airPercent = 25.0f;        // 0..100: harmonics and lift above ~9 kHz
    // Convolution EQ (after the parametric EQ); the kernel itself comes via Chain::offerConvolution
    bool  convOn = false;
    // Headphone EQ (after the processors, before the output stage)
    bool  eqOn = false;
    float eqPreampDb = 0.0f;         // -30..+10, usually negative to leave headroom for boosts
    int   eqBandCount = 0;           // 0..kMaxEqBands
    EqBand eqBands[kMaxEqBands];
    // Pre-gain (first: headroom for everything after it) and De-clipper (before the processors)
    float preGainDb = 0.0f;          // -12..0
    bool  declipOn = false;
    // Output
    float volumeDb = 0.0f;           // -40..+10
    bool  limiterOn = false;         // true-peak limiter at -1 dBTP, last
    // Hold-to-compare: plays the input untouched by the Restoration Engine (as with it off; the
    // EQs, Volume and the limiter still apply) turned down or up to the engine's loudness.
    bool  compare = false;
    // De-clipper Auto: the stage runs (its delay stays the same from song to song), but rebuilds
    // clips only when this is on (on for songs the analysis found clipped, and with the switch on).
    bool  declipRepair = true;
    // The dynamics rating's ramp (auto settings per song): Standard restores fully up to 10 dB of
    // peak-to-loudness and not at all from 18 dB; Gentle from 8 to 16.5 dB (less for every song).
    bool  gentleRating = false;
    // Crossfeed (headphones: some of each channel into the other, low frequencies only, like
    // speakers), before the Headphone EQ, independent of the engine: 0 off, 1 Low, 2 Medium, 3 High.
    int   crossfeed = 0;
    // Hold to hear the changes: only what the Restoration Engine adds (its output minus the input,
    // time- and phase-aligned, at the engine's Pre-gain), in place of the music.
    bool  delta = false;
    // This song was mastered with 50/15 us pre-emphasis (CD FLAGS PRE): de-emphasised first.
    bool  deemphasis = false;
    // Deep Bass (after the processors, before crossfeed and the EQs): adds the octave below the upper
    // bass, only as far as the song lacks it.
    bool  deepBassOn = false;
    float deepBassPercent = 75.0f;   // 0..100: the deep bass aimed for, against the upper bass (100 % = as loud)
    // Harshness Control (last of the engine's stages, so it also catches what they sharpen): turns down
    // only the moments that stick out, sharp "s" sounds above all.
    bool  harshOn = false;
    float harshPercent = 50.0f;      // 0..100: how early it acts (0 = never)
    // Low-volume listening (after the EQs and hold-to-compare, beside Volume; independent of the
    // engine): how much stronger the bass is made against the rest, dB. The rest is lowered by it.
    float lowVolumeDb = 0;           // 0..kMaxLowVolumeDb
    // Loudness boost (last, after Volume; independent of the engine): makes up for Pre-gain and adds
    // boostDb on top, into a limiter that lets go again after each peak (in place of the holding one).
    bool  boostOn = false;
    float boostDb = 0;               // 0..kMaxBoostDb
    // Processing order of the processors (a permutation of 0..kNumProcessors-1). Vocal & Detail
    // Restoration always runs first: setParams moves it to the front whatever order is given.
    int   order[kNumProcessors] = {kVocal, kCompander, kBass, kImpact};
};

/** Readings for the UI. */
struct Meters {
    float companderDb[kBands];  // expansion (+) / compression or downward expansion (-) per band
    float bassDb;               // Bass Restoration gain
    float impactDb[kBands];     // impact boost per band
    float outputPeak;           // largest |output| in the last call
    float vocalDb;              // Vocal & Detail Restoration gain on the vocal band
    float airCutoffHz;          // treble cutoff Air is working with; 0 = full-range source
    float declipPerSecond;      // clipped peaks rebuilt per second (smoothed)
    float limiterDb;            // the limiter's deepest gain reduction in the last call (<= 0)
    float restoreAmount;        // 0..1: how much restoring the song gets (less when it's already dynamic)
    float compareDb;            // gain that matches the untouched input to the engine's loudness (dB)
    float deepBassDb;           // what Deep Bass adds, against the upper bass (dB); kDeepBassNone = nothing
    float harshDb;              // Harshness Control's latest cut (dB, <= 0; falls back slowly to be readable)
};
constexpr int kMeterCount = kBands + 1 + kBands + 1 + 1 + 1 + 1 + 1 + 1 + 1 + 1 + 1;
constexpr float kDeepBassNone = -60.0f;

/** juce::dsp::LinkwitzRileyFilter (LR4, TPT): both outputs, or the matching allpass. */
class LR4 {
public:
    void setup(double cutoffHz, double sampleRate);
    void reset();
    void split(int ch, float x, float& low, float& high);
    float allpass(int ch, float x);
    void snapToZero();
private:
    float g = 0, r2 = 1.41421356f, h = 1;
    float s1[kMaxChannels] {}, s2[kMaxChannels] {}, s3[kMaxChannels] {}, s4[kMaxChannels] {};
};

/** juce::SmoothedValue<float> with linear ramps. */
class Smoothed {
public:
    void reset(double sampleRate, double seconds);
    void set(float v, bool snap);
    float next();
    float value() const { return current; }
    float targetValue() const { return target; }
    bool idle() const { return countdown == 0; }
private:
    float current = 0, target = 0, step = 0;
    int steps = 0, countdown = 0;
};

/** Splits into kBands phase-aligned bands (crossover tree + allpasses) that sum back flat. */
class BandSplitter {
public:
    void setup(double sampleRate);
    void reset();
    void process(int ch, float x, float out[kBands]);
    void snapToZero();
private:
    LR4 splits[kBands - 1];
    LR4 allpasses[(kBands - 1) * (kBands - 2) / 2];
    static int allpassIndex(int band, int crossover);
};

/** 2nd-order lowpass or highpass (RBJ cookbook), transposed direct form II, one channel. */
class Biquad {
public:
    void setup(double cutoffHz, double sampleRate, double q);           // lowpass
    void setupHighpass(double cutoffHz, double sampleRate, double q);   // keeps the state
    void reset() { z1 = z2 = 0; }
    float process(float x) {
        const float y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return y;
    }
    void snapToZero();
private:
    float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
};

/** One RBJ-cookbook biquad in double precision, transposed direct form II, per channel. */
struct EqFilter {
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
    double z1[kMaxChannels] {}, z2[kMaxChannels] {};
    /** Coefficients for [band] at [sampleRate]; keeps the state (no click when a band is adjusted). */
    void design(const EqBand& band, double sampleRate);
    double process(int ch, double x) {
        const double y = b0 * x + z1[ch];
        z1[ch] = b1 * x - a1 * y + z2[ch];
        z2[ch] = b2 * x - a2 * y;
        return y;
    }
    void reset() { for (int c = 0; c < kMaxChannels; c++) z1[c] = z2[c] = 0; }
    /** Magnitude in dB at [hz] (for tests and the UI's curve). */
    double magnitudeDb(double hz, double sampleRate) const;
};

/**
 * Finds a lossy codec's treble cutoff: a cliff in the spectrum above which there's (almost)
 * nothing. Hann-windowed Goertzel probes at 10, 11 ... 21 kHz measure ~50 ms windows; their power
 * is averaged over ~3 s, weighted by loudness. A cutoff is a probe whose every higher neighbour is
 * [cliff dB] below it; a natural treble roll-off is a few dB per kHz and never qualifies. Quiet
 * windows don't count, so a quiet passage keeps the last result. Cliffs at 19 kHz and above count
 * as full range (Air's harmonics stop at ~19.5 kHz anyway).
 */
class CutoffDetector {
public:
    static constexpr int kMaxProbes = 12;
    void setup(double sampleRate);
    /** A new song: lossy (with the bitrate's [priorHz] guess, 0 = none) or lossless. Clears evidence. */
    void setSource(bool lossy, float priorHz);
    void process(float x);
    float cutoffHz() const { return cutoff; }
private:
    void endWindow();
    int probes = 0, window = 0, pos = 0;
    double windowSeconds = 0, decay = 0;
    double coeff[kMaxProbes] {}, s1[kMaxProbes] {}, s2[kMaxProbes] {}, acc[kMaxProbes] {};
    float hz[kMaxProbes] {};
    double wc = 1, ws = 0, cosStep = 1, sinStep = 0;  // Hann window phasor
    double evidence = 0;      // seconds of loud audio seen for this song
    bool lossy = false;
    float cutoff = 0, candidate = -1;
    int candidateRuns = 0;
};

/** Vocal & Detail Restoration state (mid signal only). */
struct VocalState {
    float lp = 0, bp = 0;              // vocal band: highpass ~300 Hz, then lowpass ~4.5 kHz
    float sideLp = 0, sideBp = 0;      // the same band of the side signal (gets the same gain)
    float sideAirHp = 0;               // the side's air highpass (gets the same treble lift)
    float envFast = 0, envSlow = 0;    // attack (1 ms / 15 ms) and body (35 ms / 120 ms) followers
    float airHp = 0, airHp2 = 0;       // air highpass ~9 kHz, at 1x and at 2x rate
    float airEnv = 0;                  // level of the harmonic source band (2x rate)
    Biquad up1, up2, down1, down2;     // 4th-order Butterworth anti-imaging / anti-aliasing at 2x
    Biquad fill1, fill2;               // keeps only harmonics above the fill frequency (2x)
    float gain = 1;                    // last vocal-band gain, for the meter
    void reset();
};

/**
 * Rebuilds hard-clipped peaks. A clip is a run of 3 or more identical samples (same sign) within
 * 0.1 dB of the loudest level of the last few seconds; runs longer than ~1.5 ms are left alone
 * (square waves, DC).
 *
 * Reconstruction is sparse (A-SPADE, Kitić et al. 2015 / Záviška et al. 2019; the approach CEDAR's
 * real-time Declip 2 builds on): for each clipped spot, a ~11.6 ms Hann window around it is
 * re-expressed with as few frequencies as possible (8 more per step, 30 steps) while every
 * unclipped sample stays exactly as it was and every clipped one stays at or above the clip
 * level; the clipped samples in the window's middle half are replaced. On the user's songs,
 * clipped 1-6 dB, the clipped regions came out +1.4 to +14 dB closer to the original (the earlier
 * curve through the 2 samples either side: +0.5 to +0.8 dB). Rebuilt peaks are capped at +6 dB
 * over the clip. Very short clips (< 0.2 ms) and windows more than 20 % clipped get the simple
 * curve through the neighbouring samples instead (measured better there). A budget of 60 solves
 * per second per channel (fewer above 96 kHz) keeps it real-time on a phone; beyond it a spot gets
 * the simple curve. Delays its channel by delay() samples (~12 ms).
 */
class Declipper {
public:
    void setup(double sampleRate, int channels);
    void reset();
    /** One sample of channel [ch] in; the sample delay() samples earlier out (rebuilt if it was clipped). */
    float process(int ch, float x);
    /** Called once per frame after every channel, so the ceiling follows all channels together. */
    void endFrame();
    int delay() const { return window; }
    /** Clipped runs rebuilt since the last call (and cleared). */
    int takeRepaired() { const int n = repaired; repaired = 0; return n; }
    /** Off: clips are left as they are (the stage still delays the audio by delay()). */
    void setRepair(bool on) { repair = on; }
    /** With repair off: clipped runs found since the last call (and cleared); song analysis counts them. */
    long takeDetected() { const long n = detected; detected = 0; return n; }
private:
    struct Run { long start; int len; };
    void solve(int ch, long p);                 // sparse rebuild of the clips in [p, p + window/2)
    void curve(int ch, long start, int runLen);  // the simple fallback
    float& at(int ch, long i) { return buf[ch][(size_t) (i % len)]; }
    float& input(int ch, long i) { return orig[ch][(size_t) (i % len)]; }
    signed char& flag(int ch, long i) { return clip[ch][(size_t) (i % len)]; }
    std::vector<float> buf[kMaxChannels];
    std::vector<float> orig[kMaxChannels];        // the input as it came (solves read this, not repairs)
    std::vector<signed char> clip[kMaxChannels];  // +1 / -1 = part of a detected clip
    std::vector<Run> runs[kMaxChannels];          // detected, not yet rebuilt (oldest first)
    bool repair = true;
    long detected = 0;
    int len = 1, maxRun = 0, window = 256, minSparseRun = 3;
    long n[kMaxChannels] {};
    long runStart[kMaxChannels] {};
    int runLen[kMaxChannels] {};
    float ceiling = 0, frameMax = 0, ceilingDecay = 1;
    int repaired = 0;
    // Solve budget (tokens per channel).
    float tokens[kMaxChannels] {}, tokenRate = 0;
    // Sparse solver scratch (allocated in setup).
    Fft fft;
    std::vector<float> hann, wx, wb, lo, hi;
    std::vector<signed char> kind;
    std::vector<cfloat> spec, u, z, c;
    std::vector<float> mag, sorted;
};

/**
 * Keeps the output's true peak (the waveform between samples too) at or below [ceiling]: true peak
 * estimated with a 4x (2x above 96 kHz) windowed-sinc interpolator, then the gain needed for the
 * loudest peak in the next 1.5 ms is held and ramped in over those 1.5 ms (a box average of the
 * held gain), so it's always reached in time. It never comes back up during a song (user's choice:
 * the level steps down at a loud peak and stays there, so the volume doesn't pump); newSong() lets
 * it rise back to 1 over ~100 ms. One gain for all channels. Gain exactly 1 (bit-transparent,
 * apart from the delay) until it first needs to limit.
 */
class TruePeakLimiter {
public:
    static constexpr int kHalfTaps = 6;       // 12 taps per interpolated point
    /** [letsGo]: comes back up after each peak (the loudness boost's) instead of holding its level for the song. */
    void setup(double sampleRate, int channels, float ceilingDb, double lookaheadSeconds = 0.0015, bool letsGo = false);
    /** Clears the audio; [keepHold] keeps the level held so far (a seek within the song). */
    void reset(bool keepHold = false);
    /** A new song begins: the held level rises back to 1 (unless the new song needs it lower). */
    void newSong() { recovering = true; recoverTo = 1.0f; }
    /**
     * A new song whose level is known (song analysis): held at [gain] from its start, so it never
     * steps down mid-song. Rises to it at 60 dB/s from a lower level, or goes straight down to it.
     */
    void seedHold(float gain);
    /** One frame in place: the frame delay() frames earlier, limited. Returns the gain applied. */
    float process(float x[kMaxChannels]);
    int delay() const { return window - 1 + kHalfTaps; }
private:
    int chans = 1, factor = 4, window = 1;
    float ceiling = 1, recoverC = 1;
    std::vector<float> coeff;                 // (factor - 1) phases x 2*kHalfTaps
    std::vector<float> hist[kMaxChannels];    // last 2*kHalfTaps input samples
    std::vector<float> audio[kMaxChannels];   // delay line, delay() + 1
    std::vector<float> held;                  // monotonic deque of required gains (values)
    std::vector<long> heldAt;                 //   and their positions
    std::vector<float> ramp;                  // released gains in the box window
    int below = 0;                            //   how many of them are below 1
    int head = 0, tail = 0;                   // deque [head, tail) mod (window + 1)
    long pos = 0;
    double rampSum = 0;
    float released = 1, lastInterval = 0;     // released = the held level
    float recoverTo = 1;                      // where newSong() / seedHold() let it rise to
    bool recovering = false;
    // Letting go: the gain taken away (0..1) by the last peaks, and by the level of the last second or so.
    bool letsGo = false;
    float peakCut = 0, levelCut = 0, peakC = 0, levelUpC = 0, levelDownC = 0;
};

/**
 * How dynamic the song already is, measured as it plays (Stereo Tool's "Dynamics Detection" idea:
 * restore less where nothing is missing). Two measures, from the chain's input:
 *  - punch: peak-to-loudness (3 s peak hold vs 3 s RMS, averaged over ~5 s). Brickwalled ~9 dB,
 *    80s rock ~14 dB, open acoustic / classical 17-20 dB.
 *  - loudness range: the spread of 400 ms loudness (~15 s), x 2.75 ~ EBU loudness range
 *    (calibrated on the user's songs: rock 3-10 LU, a symphony 21 LU).
 * micro() = 1 up to 10 dB of peak-to-loudness, 0 at 18 dB (Gentle: 8 and 16.5 dB, setGentle);
 * macro() = 1 up to 10 LU, 0 at 20 LU.
 */
class DynamicsMeter {
public:
    void setup(double sampleRate);
    void reset();
    void frame(const float* x, int channels);
    float micro() const { return microAmount * warm; }
    float macro() const { return macroAmount * warm; }
    /** What the song measures as (0..1), without the fade-in at its start: for the screen. */
    float measured() const { return std::min(microAmount, macroAmount); }
    /** What the meter has learned about a song (song analysis: after its opening). */
    struct Start { float psrDb, meanDb, varDb, micro, macro; };
    Start learned() const { return {psrDb, meanDb, varDb, microAmount, macroAmount}; }
    /** Loudness readings heard so far (one per 100 ms of music). */
    long readings() const { return heard; }
    /**
     * Starts a song knowing [s] (what the meter learned from the song's opening, measured ahead):
     * the amount is right from its first sample (still faded in over 8 s), and the meter keeps
     * following the song from there.
     */
    void start(const Start& s);
    /** The Gentle rating (Params::gentleRating): restores less for every song. */
    void setGentle(bool gentle);
private:
    double sr = 48000;
    float peak = 0, peakDecay = 1, rmsMs = 0, rmsC = 0, psrDb = 14, psrC = 0;
    float shortMs = 0, shortC = 0, meanDb = 0, varDb = 0, spreadC = 0;
    long tick = 0, tickEvery = 1, heard = 0;
    float microAmount = 1, macroAmount = 1, amountC = 0, warm = 0, warmStep = 1;
    float microFullDb = 10, microNoneDb = 18;
    float microFor(float psr) const;
};

/**
 * Deep Bass: the octave below the upper bass (46-104 Hz -> 23-52 Hz), for music whose lowest octave
 * was never recorded or was rolled off. The upper bass is taken as one rotating vector (amplitude and
 * phase); half its phase at the same amplitude is a clean tone an octave down that follows each
 * note and its decay (no square wave to filter, as a flip-flop divider makes). Only what's missing
 * is added: the song's own deep bass is measured against the upper bass (over seconds) and a song that has
 * enough gets nothing. The result is mono, high-passed at 24 Hz (24 dB/octave), and only ever added:
 * the music itself passes untouched, without delay or phase shift.
 */
class DeepBass {
public:
    void setup(double sampleRate);
    void reset();
    /** Judges the next song's own deep bass afresh; what's sounding carries on (gapless joins). */
    void newSong() { heard_ = 0; }
    /** What to add to each channel for this [mid] sample; [amount]: 0..1 (the level aimed for). */
    float process(float mid, float amount);
    /** The added level against the upper bass (linear, 0 = nothing). */
    float fill() const { return fill_; }

private:
    struct Biquad {
        double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
        void setup(bool high, double hz, double sr, double q);
        double run(double x) {
            const double y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    };
    /** A band as a slowly moving vector: shifted down to 0 Hz and low-passed (4th order). */
    struct Vector {
        double cosW = 1, sinW = 0, c = 1, s = 0;  // the oscillator at the band's centre
        Biquad re[2], im[2];
        double x = 0, y = 0;
        void setup(double centreHz, double halfWidthHz, double sr);
        void reset();
        void run(double v);
    };
    Vector upper_, lower_;
    double halfC_ = 1, halfS_ = 0;   // the oscillator at half the upper band's centre
    double halfCosW_ = 1, halfSinW_ = 0;
    double hx_ = 1, hy_ = 0;         // direction of the halved vector (kept continuous)
    double upperPower_ = 0, lowerPower_ = 0, averageC_ = 0, fillC_ = 0, warmFrames_ = 1;
    long heard_ = 0;
    long quiet_ = 0, armFrames_ = 1;
    float fill_ = 0;
    Biquad high_[2];
};

/**
 * Harshness Control. The music passes untouched except for two parts that are turned down for a moment:
 * the treble above ~3.3 kHz (sharp "s" sounds) and a bell at 3.2 kHz (piercing upper mids). Each is
 * compared with the voice range (150-2500 Hz) just heard, so an "s" can't hide itself by being loud (and
 * with that range right now, so the attack of a drum or a chord after a pause isn't taken for one). The
 * treble's trigger follows how bright the song usually is: the same "s" stands out more in a dark
 * recording. Tuned by the user's ear on a live vocal recording (50 % = their choice), and checked not
 * to dull cymbals on seven other songs. No delay; linked channels.
 */
class HarshnessControl {
public:
    void setup(double sampleRate);
    void reset();
    /** Learns the next song's usual brightness; what's sounding carries on. */
    void newSong() { heard_ = 0; }
    void process(float x[kMaxChannels], int n, float mix, float amount);
    float shownDb() const { return shown_; }

private:
    /** A state-variable filter: low, band and high parts that add up to the input. */
    struct Split {
        double k = 1, a1 = 0, a2 = 0, a3 = 0;
        double s1[kMaxChannels] = {}, s2[kMaxChannels] = {};
        double low = 0, band = 0, high = 0;
        void setup(double hz, double q, double sr);
        void reset();
        void run(int c, double x) {
            const double v3 = x - s2[c], v1 = a1 * s1[c] + a2 * v3, v2 = s2[c] + a2 * s1[c] + a3 * v3;
            s1[c] = 2 * v1 - s1[c];
            s2[c] = 2 * v2 - s2[c];
            low = v2;
            band = k * v1;
            high = x - band - low;
        }
    };
    void control(float amount);
    Split bell_, treble_, voiceHigh_, voiceLow_;
    double fastC_ = 0, upC_ = 0, downC_ = 0, usualC_ = 0, attackC_ = 0, releaseC_[2] = {}, shownDrop_ = 0;
    double level_[2] = {}, voice_ = 0, voiceNow_ = 0, usual_ = 0, cut_[2] = {};
    double gain_[3] = {}, step_[3] = {};  // bell, treble's high and band parts: what's added of each (<= 0)
    int every_ = 1, left_ = 0;
    long heard_ = 0;
    double warm_ = 1;
    float shown_ = 0;
};

class Chain {
public:
    Chain(double sampleRate, int channels);
    ~Chain();
    Chain(const Chain&) = delete;
    Chain& operator=(const Chain&) = delete;
    void setParams(const Params& p);
    /**
     * Convolution EQ: hands the chain a kernel built for its sample rate (buildConvKernel, off the
     * audio thread), or null to remove it. Takes ownership; the audio thread swaps it in at the next
     * block without allocating or freeing. Frees what the chain gave back since the last call.
     * Call from one thread at a time. A kernel for another rate is refused (freed later).
     */
    void offerConvolution(ConvKernel* kernel);
    /** Frees a kernel the audio thread has finished with (also done by offerConvolution). */
    void collectConvolution();
    /** Samples of latency the convolution adds right now (0 without one). */
    int convolutionLatency() const { return convLatency.load(std::memory_order_relaxed); }
    /** Interleaved float frames, in place. */
    void process(float* data, int frames);
    /**
     * Band coupling (Stereo Tool's idea): a band's gain may stray at most [spreadDb] from its
     * neighbours' average (the outer bands 1.5x), so the processors change dynamics, not the tone.
     */
    static void coupleBands(float db[kBands], float spreadDb);
    /** Clears all filter/envelope state (a seek); the limiter keeps the level it holds. */
    void reset();
    /**
     * A new song begins (gapless join or the next song): the limiter's held level is let go and
     * the dynamics meter starts learning the new song (restoring fades in again).
     */
    void newSong() { limiter.newSong(); dynMeter.reset(); deepBass.newSong(); harsh.newSong(); limiterSeedPending = false; }
    /**
     * The song that just started was analysed: the dynamics meter starts from [opening] (null =
     * unknown), and the limiter holds [limiterDb] (dB, <= 0; > 0 = unknown) from its start.
     * Call right after newSong() (or on a fresh chain), before its audio.
     */
    void seedSong(const DynamicsMeter::Start* opening, float limiterDb);
    const Meters& meters() const { return m; }
    double sampleRate() const { return sr; }
    int channels() const { return chans; }

private:
    struct Detector {  // two-stage level detector: true RMS, then dB ballistics
        float meanSquare, levelDb;
        float rmsC, attC, relC;
        // The band's average level in the song (the pivot follows it), and how much music it has
        // heard since it started (a running mean at first, then a ~5 s average).
        float avgDb;
        long heard;
    };
    struct Transient {  // impact: fast peak follower vs its slow dB average
        float fastEnv, slowEnvDb, gainDb;
        float fastAttC, fastRelC, slowC, releaseC, releaseScale;
        float gainAttC;  // the boost ramps in (slower in the low bands: no waveform distortion)
    };

    static float levelOf(Detector& d, float meanSquareIn);
    /** Updates and returns the band's average level; [warm] = 0..1 while it's still learning it. */
    float averageOf(Detector& d, float levelDb, float& warm) const;
    static void startDetector(Detector& d);
    static float impactOf(Transient& t, float absIn, float amount);

    void runCompander(float x[kMaxChannels], int n);
    DynamicsMeter dynMeter;
    void runBass(float x[kMaxChannels], int n);
    void runImpact(float x[kMaxChannels], int n);
    void runVocal(float x[kMaxChannels], int n);
    void runEq(float x[kMaxChannels], int n);
    void runConv(float x[kMaxChannels], int n);
    void runCrossfeed(float x[kMaxChannels], int n);
    void setupDeemphasis();
    void runDeepBass(float x[kMaxChannels], int n);
    void runHarshness(float x[kMaxChannels], int n);
    void setCrossfeedLevel(int level);
    void matchPhase(float dry[kMaxChannels]);
    void takeOfferedConvolution();
public:
    /** The song's source, from the file: see CutoffDetector::setSource. */
    void setSource(bool lossy, float priorCutoffHz) { cutoffDet.setSource(lossy, priorCutoffHz); }
private:
    float airSubSample(float x, float amount);

    double sr;
    int chans;
    bool first = true;

    BandSplitter compSplit, impSplit;
    LR4 bassSplit;
    Detector compDet[kBands];
    Detector bassDet;
    Transient trans[kBands];

    Smoothed compMix, bassMix, impMix;  // processor on/off crossfades
    Smoothed ratioMinusOne, transition, hfTransition;
    Smoothed bassRatio, bassPivot;
    Smoothed impactAmount, volumeDb, preGainDb;
    Smoothed vocalMix, presence, detail, air;
    float lastReleaseMs = -1;

    // De-clipper and true-peak limiter: crossfaded between the delayed (processed) and the
    // undelayed audio, and skipped entirely while off.
    Declipper declip;
    TruePeakLimiter limiter;
    Smoothed declipMix, limiterMix;
    // Loudness boost: its gain, and the limiter that lets go (runs in place of the one above).
    TruePeakLimiter boostLimiter;
    Smoothed boostMix, boostDb;
    bool boostFresh = true;

    // Hold-to-compare: the input, delayed like the De-clipper delays the engine, crossfaded in before
    // the EQs at the engine's loudness (both measured over ~3 s, before the EQs).
    std::vector<float> cmpRing;
    int cmpLen = 1, cmpPos = 0;
    Smoothed compareMix;
    double engPower = 0, origPower = 0, loudC = 0;
    // Loudness as ITU BS.1770 hears it (K-weighting: the head's treble lift and a 38 Hz highpass),
    // so the match is short-term LUFS (3 s), not plain RMS: lifted treble counts for more, sub-bass
    // for less. One pair of filters per path (the engine's output, the input before Pre-gain).
    struct KWeight {
        float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
        float z1[kMaxChannels] {}, z2[kMaxChannels] {};
        float process(int ch, float x) {
            const float y = b0 * x + z1[ch];
            z1[ch] = b1 * x - a1 * y + z2[ch];
            z2[ch] = b2 * x - a2 * y;
            return y;
        }
        void reset() { for (int c = 0; c < kMaxChannels; c++) z1[c] = z2[c] = 0; }
    };
    KWeight kwEngShelf, kwEngHp, kwOrigShelf, kwOrigHp;
    void setupKWeighting();

    // Hold to hear the changes: the input through the same phase shifts as the engine's band splits
    // (allpasses at the crossovers of each band-splitting processor that runs), so an engine that
    // changes nothing nulls to silence.
    LR4 dryComp[kBands - 1], dryImp[kBands - 1], dryBass;
    bool dryCompOn = false, dryImpOn = false, dryBassOn = false;
    Smoothed deltaMix;

    // Crossfeed (Bauer stereophonic-to-binaural, as bs2b): each channel's lows, lowpassed, into the
    // other; the direct path's highs shelved up to keep the overall response flat.
    // De-emphasis (50/15 us: the CD standard's treble boost undone), before anything else.
    bool deemphasisOn = false;
    float deA0 = 1, deA1 = 0, deB1 = 0;
    float deX[kMaxChannels] {}, deY[kMaxChannels] {};
    DeepBass deepBass;
    Smoothed deepBassMix, deepBassAmount;
    bool deepBassFresh = true;
    HarshnessControl harsh;
    Smoothed harshMix, harshAmount;
    bool harshFresh = true;
    // Low-volume listening: a low shelf (trapezoidal state-variable filter: smooth while its gain
    // moves), scaled so the bass keeps its level.
    Smoothed lowVolume;
    bool lowVolumeOn = false;
    float lvA1 = 0, lvA2 = 0, lvA3 = 0, lvM1 = 0, lvM2 = 0, lvGain = 1;
    float lvZ1[kMaxChannels] {}, lvZ2[kMaxChannels] {};
    int lvCount = 0;
    void designLowVolume(float db);
    void runLowVolume(float x[kMaxChannels], int n);
    Smoothed crossfeedMix;
    int crossfeedLevel = 0;
    float xfA0Lo = 0, xfB1Lo = 0, xfA0Hi = 1, xfA1Hi = 0, xfB1Hi = 0, xfGain = 1;
    float xfLo[kMaxChannels] {}, xfHi[kMaxChannels] {}, xfPrev[kMaxChannels] {};
    bool crossfeedFresh = true;
    float compareDb = 0;
    float declipRate = 0;
    bool declipFresh = true, limiterFresh = true;
    float limiterSeed = 1;  // the analysed song's limiter level (linear), handed over when it runs
    bool limiterSeedPending = false;

    VocalState voc;
    float vocLowC, vocHighC, airC, airC2;          // one-pole coefficients (airC2 at 2x rate)
    float airC2Target = 0, airSlewC = 0, lastCutoff = -1;
    float airEnvAttC = 0, airEnvRelC = 0;          // harmonic source envelope (2x rate)
    CutoffDetector cutoffDet;
    float attFast, relFast, attSlow, relSlow;      // envelope poles

    // Set when a processor was skipped (off) or the chain was reset: on its next run it starts from
    // fresh filters and neutral detectors (unity gain, no false impact), not from stale or silent state.
    bool compFresh = true, bassFresh = true, impFresh = true, vocFresh = true;

    // Headphone EQ
    EqFilter eqFilters[kMaxEqBands];
    EqBand eqDesigned[kMaxEqBands];
    int eqCount = 0;
    Smoothed eqMix, eqPreamp;
    bool eqFresh = true;

    // Convolution EQ: the running kernel (audio thread only), the one offered, the one given back.
    ConvKernel* conv = nullptr;
    std::atomic<ConvKernel*> convOffered;
    std::atomic<ConvKernel*> convRetired{nullptr};
    std::atomic<int> convLatency{0};
    Smoothed convMix;
    bool convFresh = true;

    int order[kNumProcessors] = {kVocal, kCompander, kBass, kImpact};
    Meters m {};
};

}  // namespace allmeyn::dsp
