// Song analysis: measures a whole song before it plays, so the Restoration Engine can start it with
// what it would otherwise learn while playing (shared by Android and Windows; runs on a background
// thread, never the audio thread).
//
// Pass 1 (measureSong):
//   - The song's opening: what the live dynamics meter knows after the first 15 s of music. The
//     chain starts the song from it, so restoring heads for the right amount from the first second
//     (still faded in over 8 s) and then follows the song as before. (Not one value for the whole song: a quiet, sparse intro
//     must stay lightly restored even when the rest of the song is squashed.)
//   - Clips: the De-clipper's own detection over the whole song, rebuilt clips per second per channel.
// Pass 2 (limiterHoldFor): plays the whole song through a chain with the given settings, started
//   from the opening, and returns the level the true-peak limiter ends up holding.

#pragma once

#include "dsp_chain.h"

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
};

/** Music heard before the opening is taken: 15 s (the meter's loudness-range window). */
constexpr long kOpeningReadings = 150;

/**
 * Pass 1. [gainDb]: the gain the audio gets before the chain's meter sees it (ReplayGain plus
 * Pre-gain): the meter's gates and levels are absolute. [stop] is checked now and then: set it to give up (ok = false).
 */
SongMeasure measureSong(SongReader& reader, double sampleRate, int channels, float gainDb,
                        const volatile bool* stop = nullptr);

/**
 * Pass 2: the true-peak limiter's held level (dB, <= 0) for [p] (the limiter on), with [inputGain]
 * (linear; ReplayGain, applied before the chain as the players do) and the chain started from
 * [opening] (may be null). > 0 when it couldn't be measured.
 */
float limiterHoldFor(SongReader& reader, double sampleRate, int channels, const Params& p,
                     float inputGain, const DynamicsMeter::Start* opening,
                     const volatile bool* stop = nullptr);

/** Songs whose clips the De-clipper's Auto setting rebuilds: at least this many per second. */
constexpr float kAutoDeclipPerSecond = 1.0f;

}  // namespace allmeyn::dsp
