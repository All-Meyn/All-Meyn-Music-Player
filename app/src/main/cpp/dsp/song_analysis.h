// Song analysis: measures a whole song before it plays, so the Restoration Engine can start it with
// what it would otherwise learn while playing (shared by Android and Windows; runs on a background
// thread, never the audio thread).
//
// Pass 1 (measureSong):
//   - The song's opening: what the live dynamics meter knows after the first 15 s of music. The
//     chain starts the song from it, so restoring heads for the right amount from the first second
//     (still faded in over 8 s) and then follows the song as before. (Not one value for the whole song: a quiet, sparse intro
//     must stay lightly restored even when the rest of the song is squashed.)
//   - Clips: the De-clipper's own detection over the whole song (counted, not rebuilt), per second per channel.
// Pass 2 (playThrough): plays the whole song through a chain with the given settings, started from
//   the opening, and returns the level the true-peak limiter ends up holding and what the chain did
//   to the song (cymbal emphasis, tone change, loudness range change): the app's per-song auto
//   settings correct for those (AutoProfile), and the limiter level is then measured with them.

#pragma once

#include "dsp_chain.h"

#include <vector>

namespace allmeyn::dsp {

/** Decoded audio of one song: interleaved float frames, from the start. */
class SongReader {
public:
    virtual ~SongReader() = default;
    /** Up to [maxFrames] frames into [out]; 0 at the end, < 0 on an error. */
    virtual int read(float* out, int maxFrames) = 0;
    /** Back to the first frame; false if it can't. */
    virtual bool rewind() = 0;
};

struct SongMeasure {
    bool ok = false;
    double seconds = 0;
    bool hasOpening = false;          // false: too little music to learn from
    DynamicsMeter::Start opening {};  // the meter after the first 15 s of music
    float clipsPerSecond = 0;         // clips the De-clipper would rebuild, per second per channel
    // True resolution (the Now playing "Quality" line):
    int bitsUsed = 0;                 // 16 / 24 (from the samples: 16 = the low 8 of 24 bits never used), 32 = finer
    float cliffHz = 0;                // where the treble stops dead (brickwall: upsampled or lossy source), 0 = none
    float peakDb = -200;              // the song's highest sample (dBFS, before [gainDb]; DSD as PCM can go over 0)
    // Integrated loudness (ITU BS.1770-4, gated; before [gainDb]), for ReplayGain when a file has no tags.
    float loudnessLufs = -200;        // -200 = silent / too short (under 0.4 s)
};

/**
 * Integrated loudness, BS.1770-4: K-weighted mean square in 400 ms blocks every 100 ms (channels
 * summed with weight 1), the -70 LUFS absolute gate, then the relative gate 10 LU below the
 * gated mean. Feed frames with [frame]; [lufs] at the end.
 */
class IntegratedLoudness {
public:
    void setup(double sampleRate, int channels);
    void frame(const float* x);
    float lufs() const;  // -200 if nothing passed the gates

private:
    struct Stage { double b0, b1, b2, a1, a2, z1[kMaxChannels], z2[kMaxChannels]; };
    Stage shelf_ {}, hp_ {};
    int channels_ = 0;
    long hop_ = 1, inHop_ = 0;
    double hopSum_ = 0;
    std::vector<double> hops_;  // mean square of each 100 ms (summed over channels)
};

/**
 * Where a song's long-term spectrum (Hann-windowed 4096-point FFTs, power-averaged) stops dead: the
 * highest point between 11 and 24.5 kHz where it falls 30 dB within ~1 kHz and stays down (a
 * filter's brickwall: an upsampled 44.1 / 48 kHz master, a lossy encoder's low-pass, or a CD's own
 * anti-alias filter near 21-22 kHz). 0 = none (content above it, or a gradual roll-off).
 */
float spectralCliffHz(const std::vector<double>& power, double sampleRate);

/** Music heard before the opening is taken: 15 s (the meter's loudness-range window). */
constexpr long kOpeningReadings = 150;

/**
 * Pass 1. [gainDb]: the gain the audio gets before the chain's meter sees it (ReplayGain plus
 * Pre-gain): the meter's gates and levels are absolute. [stop] is checked now and then: set it to give up (ok = false).
 */
SongMeasure measureSong(SongReader& reader, double sampleRate, int channels, float gainDb,
                        const volatile bool* stop = nullptr);

/** The Bass Restoration amount its cost to a song is measured at (auto settings per song). */
constexpr float kBassProbePercent = 50.0f;

/** What a chain did to a whole song (output vs input; the first 3 s left out, as the tuning did). */
struct SongEffects {
    bool ok = false;
    float holdDb = 1;      // the limiter's held level (dB, <= 0; > 0 = not measured)
    float hiDb = 0;        // cymbal emphasis: change of the 97th minus 50th percentile of 10 ms levels above 2 kHz
    float subDb = 0;       // tone change at 20-60 Hz, relative to the overall level change
    float presenceDb = 0;  // ... at 2.5-6 kHz
    float topDb = 0;       // ... at 12-20 kHz
    float lraDb = 0;       // loudness range change (400 ms levels, gated, 95th minus 10th percentile)
    float restore = 1;     // the chain's average restore amount over the song
    float bassBodyDb = 0;  // tone change at 60-150 Hz from Bass Restoration alone, at kBassProbePercent (withBass)
    float levelDb = 0;     // the whole song's level change, Pre-gain aside
    float hitGapMs = 0;    // the usual time between the song's hits (its beat or faster); 0 = hardly any
};

/**
 * Pass 2: plays the song through a chain with [p] (the limiter on), [inputGain] (linear; ReplayGain,
 * applied before the chain as the players do), started from [opening] (may be null). Only the
 * section from [fromSeconds] lasting [seconds] (<= 0: to the end) if given: the effects of a 40 s
 * section are what the auto settings were tuned on; the limiter level needs the whole song.
 * [withBass]: also measures what Bass Restoration costs the song (bassBodyDb), in a second chain
 * running only that.
 */
SongEffects playThrough(SongReader& reader, double sampleRate, int channels, const Params& p,
                        float inputGain, const DynamicsMeter::Start* opening,
                        const volatile bool* stop = nullptr, double fromSeconds = 0, double seconds = 0,
                        bool withBass = false);

/** The limiter's held level (dB, <= 0) from playThrough; > 0 when it couldn't be measured. */
float limiterHoldFor(SongReader& reader, double sampleRate, int channels, const Params& p,
                     float inputGain, const DynamicsMeter::Start* opening,
                     const volatile bool* stop = nullptr);

/** Songs whose clips the De-clipper's Auto setting rebuilds: at least this many per second. */
constexpr float kAutoDeclipPerSecond = 1.0f;

}  // namespace allmeyn::dsp
