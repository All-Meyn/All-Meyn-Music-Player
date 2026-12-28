// The Android app's DSP chain (app/src/main/cpp/dsp, used unchanged) in the desktop player: runs
// on the output's thread, on the frames just pulled, so settings apply at once. Off (or nothing to
// do) = the frames aren't touched. Only PCM with 1-2 channels is processed, never DoP / native DSD
// (with the DSP on, the player opens DSD as PCM).
//
// Threads: settings from the control thread, song changes from the decoder, process() from the
// output. The output thread never waits on the others: it picks up changes with try_lock (a busy
// lock just means the change lands one buffer later).
#pragma once

#include <cmath>

#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>

#include "dsp_chain.h"
#include "source.h"

namespace allmeyn {

struct DspSettings {
    bool enabled = false;  // the master switch
    bool autoProfile = false;  // auto settings per song: each song's SongSeed profile replaces those sliders
    dsp::Params params;
    /** Whether the chain changes the audio at all (master on and something to do). */
    bool processes() const {
        // (the limiter alone doesn't count: it only guards audio that's processed anyway)
        return enabled && (params.declipOn || params.preGainDb != 0.0f || params.companderOn || params.bassOn || params.impactOn || params.vocalOn || params.deepBassOn || params.harshOn ||
                           params.volumeDb != 0.0f || params.crossfeed > 0 || params.lowVolumeDb > 0.0f ||
                           (params.boostOn && params.boostDb > 0.0f) ||  // (0: it only makes up for Pre-gain)
                           (params.eqOn && (params.eqBandCount > 0 || params.eqPreampDb != 0.0f)) ||
                           params.convOn);  // (the app sends convOn only with a filter set)
    }
};

/** What the file says for Air: lossy or not, and a first guess at a lossy encoder's treble cutoff. */
struct AirHint {
    bool lossy = false;
    float priorCutoffHz = 0;  // 0 = none / full range
};

/**
 * The Android AirSource table: typical encoder lowpass by bitrate (stereo; mono counts double).
 * Opus is full-band; unknown bitrate guesses 16 kHz; 256 kbps and up count as full range.
 */
AirHint airHintFor(const SourceInfo& info);

/**
 * A song's analysis (song_analysis.h), made ahead of playback by the app and handed over with the
 * song: the dynamics meter starts from its opening, the limiter holds its level from the start,
 * and De-clipper Auto rebuilds it if it's clipped.
 */
struct SongSeed {
    bool hasOpening = false;
    dsp::DynamicsMeter::Start opening {};
    float holdDb = 1;      // > 0 = not measured for these settings / this ReplayGain
    bool clipped = false;
    // Auto settings per song: the song's own Dynamics, Impact, Bass, Presence, Air, Transitions and Release (used while the
    // settings' autoProfile is on).
    size_t songKey = 0;    // which song (Player::songKey), so a changed profile finds it while it plays
    bool hasProfile = false;
    float expansionPercent = 0, impactPercent = 0, presencePercent = 0, airPercent = 0;
    bool bassOn = false;   // (off with the Restoration Engine off)
    float bassPercent = 0;
    float transitionDb = 0, bassTransitionDb = 0, impactReleaseMs = 200;
    // Settings saved for this song or its album: the engine's stages from here, whatever autoProfile says.
    bool hasOwn = false;
    dsp::Params own;
    // DSD as PCM: the gain to PCM's level, as far as the song's peaks allow (0 = none).
    float dsdGainDb = 0;
    // ReplayGain for a file without tags, from its measured loudness, in the current mode (NAN = none).
    float measuredGainDb = NAN;
    // A pre-emphasised CD (CUE FLAGS PRE / PRE_EMPHASIS tag): de-emphasised, whatever the settings.
    bool deemphasis = false;
};

class DspStage {
public:
    /** Any thread. */
    void setSettings(const DspSettings& s);
    /** The settings say the chain changes the audio (whether or not this stream can be processed). */
    bool wantsProcessing() const { return processes_.load(); }
    /** The current stream is being processed. */
    bool running() const { return processes_.load() && hasChain_.load(); }

    /** A new stream (the output isn't pulling yet): [pcm] false for DoP / native DSD. */
    void configure(int sampleRate, int channels, bool pcm, AirHint first, const SongSeed& seed = {});
    void release();
    /**
     * The convolution EQ's filter (null = none): kept for later streams, and built for the current
     * one right away (on the calling thread, a few ms; never on the output thread).
     */
    void setConvolution(std::shared_ptr<const dsp::ConvSource> source);

    /** Decoder thread: the song starting at stream frame [at] (gapless join). */
    void sourceAt(int64_t at, AirHint hint, const SongSeed& seed = {});
    /** The sliders moved: [seed]'s auto settings for its song, playing now or queued. Any thread. */
    void updateProfile(const SongSeed& seed);
    /** After a seek: fresh filters, and [hint] from the new position on. */
    void restart(AirHint hint);

    /** Output thread: [frames] interleaved frames in place; [firstFrame] = their stream frame. */
    void process(float* data, int frames, int64_t firstFrame);

    /** The latest meters; false when the chain isn't running. */
    bool meters(dsp::Meters& out) const;

private:
    // newSong: a gapless join (the limiter lets go); song: a song starts here (not a seek), with [seed].
    struct PendingSource { int64_t at; AirHint hint; bool newSong = false; bool song = false; SongSeed seed {}; };
    static constexpr int kMaxPendingSources = 8;

    std::mutex chainLock_;  // held by process(); configure/release only when the output isn't pulling (after convLock_)
    std::unique_ptr<dsp::Chain> chain_;
    std::atomic<bool> hasChain_{false};
    std::mutex convLock_;  // the filter, and building/handing over kernels (never the output thread)
    std::shared_ptr<const dsp::ConvSource> conv_;

    std::mutex pendingLock_;
    DspSettings pending_;
    uint64_t version_ = 0;
    std::array<PendingSource, kMaxPendingSources> sources_{};
    int sourceCount_ = 0;
    bool resetPending_ = false;
    std::atomic<bool> processes_{false};

    // Output thread only.
    DspSettings settings_;
    uint64_t applied_ = ~0ull;
    bool songClipped_ = false;  // De-clipper Auto: this song's clips are rebuilt
    SongSeed profile_ {};       // (pendingLock_) new auto settings for the playing song, if profilePending_
    bool profilePending_ = false;
    size_t playingKey_ = 0;     // (pendingLock_) song_'s songKey
    SongSeed song_ {};          // the current song's analysis (its profile)

    mutable std::mutex metersLock_;
    dsp::Meters meters_{};
    bool metersValid_ = false;
};

}  // namespace allmeyn
