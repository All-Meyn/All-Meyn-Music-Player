// JNI for the DSP chain: com.allmeyn.player.dsp.NativeDsp.
// Handles are pointers (may be negative on arm64 with tagged pointers): only 0 means "none".
#include <jni.h>

#include <new>

#include "dsp_chain.h"
#include "song_analysis.h"

extern "C" {
#include "../decoder/decoder.h"
}

#include <algorithm>
#include <cmath>
#include <cstring>
#include <vector>

using allmeyn::dsp::Chain;
using allmeyn::dsp::kMeterCount;
using allmeyn::dsp::kNumProcessors;
using allmeyn::dsp::EqBand;
using allmeyn::dsp::kMaxEqBands;
using allmeyn::dsp::Params;

namespace {
Chain* chainOf(jlong h) { return reinterpret_cast<Chain*>(h); }

/**
 * values: [companderOn, expansion%, transitionDb, hfTransitionDb, bassOn, bass%, bassTransitionDb,
 *          impactOn, impact%, impactReleaseMs, volumeDb, limiterOn, vocalOn, presence%, detail%,
 *          air%, eqOn, eqPreampDb, eqBandCount, (eqType, Hz, dB, Q) x eqBandCount, convOn, declipOn,
 *          preGainDb, compare, declipRepair, gentleRating, crossfeed, delta, deemphasis];
 * order: kNumProcessors processor ids. False if too short.
 */
bool paramsFrom(JNIEnv* env, jfloatArray values, jintArray order, Params& p) {
    constexpr int kValues = 16, kEqHead = 3, kMaxValues = kValues + kEqHead + 4 * kMaxEqBands + 15;
    const jsize length = env->GetArrayLength(values);
    if (length < kValues || env->GetArrayLength(order) < kNumProcessors) return false;
    jfloat v[kMaxValues] = {};
    jint o[kNumProcessors];
    env->GetFloatArrayRegion(values, 0, std::min<jsize>(length, kMaxValues), v);
    env->GetIntArrayRegion(order, 0, kNumProcessors, o);
    p.companderOn = v[0] != 0;
    p.expansionPercent = v[1];
    p.transitionDb = v[2];
    p.hfTransitionDb = v[3];
    p.bassOn = v[4] != 0;
    p.bassPercent = v[5];
    p.bassTransitionDb = v[6];
    p.impactOn = v[7] != 0;
    p.impactPercent = v[8];
    p.impactReleaseMs = v[9];
    p.volumeDb = v[10];
    p.limiterOn = v[11] != 0;
    p.vocalOn = v[12] != 0;
    p.presencePercent = v[13];
    p.detailPercent = v[14];
    p.airPercent = v[15];
    // Headphone EQ: [on, preampDb, bandCount, (type, Hz, dB, Q) x bandCount]
    if (length >= kValues + kEqHead) {
        const jsize have = std::min<jsize>(length, kMaxValues);
        p.eqOn = v[16] != 0;
        p.eqPreampDb = v[17];
        const int n = std::clamp((int) v[18], 0, std::min(kMaxEqBands, (int) (have - kValues - kEqHead) / 4));
        p.eqBandCount = n;
        for (int i = 0; i < n; i++) {
            const jfloat* b = v + kValues + kEqHead + 4 * i;
            p.eqBands[i] = EqBand{(int) b[0], b[1], b[2], b[3]};
        }
        // Then the convolution EQ's on/off.
        const int convAt = kValues + kEqHead + 4 * n;
        p.convOn = have > convAt && v[convAt] != 0;
        p.declipOn = have > convAt + 1 && v[convAt + 1] != 0;  // then the De-clipper
        if (have > convAt + 2) p.preGainDb = v[convAt + 2];    // then Pre-gain
        p.compare = have > convAt + 3 && v[convAt + 3] != 0;   // then hold-to-compare
        p.declipRepair = have <= convAt + 4 || v[convAt + 4] != 0;  // then De-clipper Auto's repair
        p.gentleRating = have > convAt + 5 && v[convAt + 5] != 0;  // then the Gentle dynamics rating
        if (have > convAt + 6) p.crossfeed = std::clamp((int) v[convAt + 6], 0, 3);  // then crossfeed (0 off .. 3 High)
        p.delta = have > convAt + 7 && v[convAt + 7] != 0;  // then hold to hear the changes
        p.deemphasis = have > convAt + 8 && v[convAt + 8] != 0;  // then this song's de-emphasis
        p.deepBassOn = have > convAt + 9 && v[convAt + 9] != 0;  // then Deep Bass: on, amount
        if (have > convAt + 10) p.deepBassPercent = v[convAt + 10];
        p.harshOn = have > convAt + 11 && v[convAt + 11] != 0;  // then Harshness Control: on, amount
        if (have > convAt + 12) p.harshPercent = v[convAt + 12];
        if (have > convAt + 13) p.lowVolumeDb = v[convAt + 13];  // then low-volume listening
        p.boostOn = have > convAt + 14;  // then, only while it's on, the loudness boost
        if (p.boostOn) p.boostDb = v[convAt + 14];
    }
    for (int i = 0; i < kNumProcessors; i++) p.order[i] = o[i];
    return true;
}
}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_allmeyn_player_dsp_NativeDsp_create(JNIEnv*, jclass, jint sampleRate, jint channels) {
    if (sampleRate <= 0 || channels < 1 || channels > 2) return 0;
    return reinterpret_cast<jlong>(new (std::nothrow) Chain(sampleRate, channels));
}

JNIEXPORT void JNICALL Java_com_allmeyn_player_dsp_NativeDsp_destroy(JNIEnv*, jclass, jlong h) {
    delete chainOf(h);
}

JNIEXPORT void JNICALL Java_com_allmeyn_player_dsp_NativeDsp_reset(JNIEnv*, jclass, jlong h) {
    if (h != 0) chainOf(h)->reset();
}

JNIEXPORT void JNICALL Java_com_allmeyn_player_dsp_NativeDsp_newSong(JNIEnv*, jclass, jlong h) {
    if (h != 0) chainOf(h)->newSong();
}

/** values / order: see paramsFrom. */
JNIEXPORT void JNICALL Java_com_allmeyn_player_dsp_NativeDsp_setParams(JNIEnv* env, jclass, jlong h, jfloatArray values, jintArray order) {
    Params p;
    if (h != 0 && paramsFrom(env, values, order, p)) chainOf(h)->setParams(p);
}

/** The current song's source: lossy (with a bitrate-based cutoff guess in Hz, 0 = none) or not. */
static std::vector<float> floats(JNIEnv* env, jfloatArray a) {
    std::vector<float> v;
    if (a) {
        v.resize((size_t) env->GetArrayLength(a));
        if (!v.empty()) env->GetFloatArrayRegion(a, 0, (jsize) v.size(), v.data());
    }
    return v;
}

/**
 * The convolution EQ's filter, built for this chain's sample rate and handed over (null arrays =
 * none): an impulse response ([irLeft], optional [irRight], at [irRate]) or GraphicEQ points
 * ([graphicHz], [graphicDb]), plus [gainDb]. Builds right here (a few ms): call outside the audio
 * callback; the swap itself happens in the next process().
 */
JNIEXPORT void JNICALL Java_com_allmeyn_player_dsp_NativeDsp_setConvolution(JNIEnv* env, jclass, jlong h, jfloatArray irLeft, jfloatArray irRight,
                                                                           jfloat irRate, jfloatArray graphicHz, jfloatArray graphicDb, jfloat gainDb) {
    if (h == 0) return;
    Chain* c = chainOf(h);
    allmeyn::dsp::ConvSource s;
    s.ir[0] = floats(env, irLeft);
    s.ir[1] = floats(env, irRight);
    s.irChannels = s.ir[0].empty() ? 0 : (s.ir[1].empty() ? 1 : 2);
    s.irRate = irRate;
    s.graphicHz = floats(env, graphicHz);
    s.graphicDb = floats(env, graphicDb);
    s.gainDb = gainDb;
    c->offerConvolution(allmeyn::dsp::buildConvKernel(s, c->sampleRate()));
}

JNIEXPORT void JNICALL Java_com_allmeyn_player_dsp_NativeDsp_setSource(JNIEnv*, jclass, jlong h, jboolean lossy, jfloat priorCutoffHz) {
    if (h != 0) chainOf(h)->setSource(lossy == JNI_TRUE, priorCutoffHz);
}

/**
 * Processes [frames] interleaved float frames at byte [offset] of the direct buffer, in place, and
 * copies the meters into [meters]. False if the buffer isn't direct (the caller copies instead).
 */
JNIEXPORT jboolean JNICALL Java_com_allmeyn_player_dsp_NativeDsp_process(JNIEnv* env, jclass, jlong h, jobject buffer, jint offset, jint frames, jfloatArray meters) {
    if (h == 0) return JNI_FALSE;
    auto* base = static_cast<unsigned char*>(env->GetDirectBufferAddress(buffer));
    if (base == nullptr) return JNI_FALSE;
    Chain* c = chainOf(h);
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    const jlong bytes = (jlong) frames * c->channels() * (jlong) sizeof(float);
    if (offset < 0 || frames < 0 || offset + bytes > capacity || (offset % sizeof(float)) != 0) return JNI_FALSE;
    c->process(reinterpret_cast<float*>(base + offset), frames);
    if (meters != nullptr && env->GetArrayLength(meters) >= kMeterCount) {
        static_assert(sizeof(allmeyn::dsp::Meters) == kMeterCount * sizeof(float), "meters are plain floats");
        env->SetFloatArrayRegion(meters, 0, kMeterCount, reinterpret_cast<const jfloat*>(&c->meters()));
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_allmeyn_player_dsp_NativeDsp_seedSong(JNIEnv* env, jclass, jlong h, jfloatArray opening, jfloat limiterDb) {
    if (h == 0) return;
    allmeyn::dsp::DynamicsMeter::Start s {};
    const bool known = opening && env->GetArrayLength(opening) >= 5;
    if (known) {
        jfloat o[5];
        env->GetFloatArrayRegion(opening, 0, 5, o);
        s = {o[0], o[1], o[2], o[3], o[4]};
    }
    chainOf(h)->seedSong(known ? &s : nullptr, limiterDb);
}

// ---- Song analysis (background thread; see song_analysis.h) ----------------------------------

namespace {
struct Analysis : allmeyn::dsp::SongReader {
    Decoder* d = nullptr;
    bool ff = false;
    volatile bool stop = false;
    std::vector<uint8_t> raw;
    ~Analysis() override { if (d) d->close(d); }
    int read(float* out, int maxFrames) override {
        const int ch = d->info.channels, bytes = dec_sample_bytes(d->info.format);
        raw.resize((size_t) maxFrames * ch * bytes);
        const int n = d->read(d, raw.data(), maxFrames);
        if (n <= 0) return n;
        const uint8_t* b = raw.data();
        for (long i = 0; i < (long) n * ch; i++, b += bytes) {
            switch (d->info.format) {
                case DEC_S16: out[i] = (int16_t) (b[0] | (b[1] << 8)) / 32768.0f; break;
                case DEC_S24: out[i] = (int32_t) ((uint32_t) b[0] << 8 | (uint32_t) b[1] << 16 | (uint32_t) b[2] << 24) / 2147483648.0f; break;
                case DEC_S32: out[i] = (int32_t) ((uint32_t) b[0] | (uint32_t) b[1] << 8 | (uint32_t) b[2] << 16 | (uint32_t) b[3] << 24) / 2147483648.0f; break;
                default: { float f; std::memcpy(&f, b, 4); out[i] = f; }
            }
        }
        return n;
    }
    bool rewind() override { return d->seek(d, 0) == 0; }
};
Analysis* analysisOf(jlong h) { return reinterpret_cast<Analysis*>(h); }
}  // namespace

/** Opens a song for analysis: [dsd] DSF/DFF (as PCM), else through FFmpeg. 0 if unreadable or not 1-2 channels. */
JNIEXPORT jlong JNICALL Java_com_allmeyn_player_dsp_NativeDsp_analysisOpen(JNIEnv*, jclass, jint fd, jboolean dsd) {
    char err[160] = {0};
    Decoder* d = dsd ? dsd_open(fd, 0, 0, err, (int) sizeof err) : ff_open_any(fd, err, (int) sizeof err);
    if (!d) return 0;
    if (d->info.channels < 1 || d->info.channels > 2 || d->info.sample_rate <= 0 || d->info.is_dop || d->info.is_native) {
        d->close(d);
        return 0;
    }
    auto* a = new (std::nothrow) Analysis;
    if (!a) { d->close(d); return 0; }
    a->d = d;
    a->ff = !dsd;
    return reinterpret_cast<jlong>(a);
}

/** [sampleRate, channels]. */
JNIEXPORT jintArray JNICALL Java_com_allmeyn_player_dsp_NativeDsp_analysisInfo(JNIEnv* env, jclass, jlong h) {
    const jint v[2] = {analysisOf(h)->d->info.sample_rate, analysisOf(h)->d->info.channels};
    jintArray out = env->NewIntArray(2);
    if (out) env->SetIntArrayRegion(out, 0, 2, v);
    return out;
}

/** A tag (any case) read by FFmpeg; null for DSD (read in Kotlin) or when missing. */
JNIEXPORT jstring JNICALL Java_com_allmeyn_player_dsp_NativeDsp_analysisTag(JNIEnv* env, jclass, jlong h, jstring key) {
    Analysis* a = analysisOf(h);
    if (!a->ff || !key) return nullptr;
    const char* k = env->GetStringUTFChars(key, nullptr);
    if (!k) return nullptr;
    const char* v = ff_tag(a->d, k);
    env->ReleaseStringUTFChars(key, k);
    return v ? env->NewStringUTF(v) : nullptr;
}

/** Gives up a measure / hold running on another thread (it returns null / > 0). */
JNIEXPORT void JNICALL Java_com_allmeyn_player_dsp_NativeDsp_analysisCancel(JNIEnv*, jclass, jlong h) {
    if (h != 0) analysisOf(h)->stop = true;
}

/**
 * Pass 1 with [gainDb] (ReplayGain + Pre-gain): [seconds, clipsPerSecond, hasOpening, psrDb,
 * meanDb, varDb, micro, macro]; null if it failed or was cancelled.
 */
JNIEXPORT jfloatArray JNICALL Java_com_allmeyn_player_dsp_NativeDsp_analysisMeasure(JNIEnv* env, jclass, jlong h, jfloat gainDb) {
    Analysis* a = analysisOf(h);
    const auto m = allmeyn::dsp::measureSong(*a, a->d->info.sample_rate, a->d->info.channels, gainDb, &a->stop);
    if (!m.ok) return nullptr;
    // The file's own bits: 16 / 24 / 32, 0 for a lossy or float codec, -1 for DSD.
    int fileBits = -1;
    if (!a->d->info.is_dsd) {
        switch (a->d->info.format) {
            case DEC_S16: fileBits = 16; break;
            case DEC_S24: fileBits = 24; break;
            case DEC_S32: fileBits = 32; break;
            default: fileBits = 0; break;
        }
    }
    const jfloat v[14] = {(float) m.seconds, m.clipsPerSecond, m.hasOpening ? 1.0f : 0.0f, m.opening.psrDb,
                          m.opening.meanDb, m.opening.varDb, m.opening.micro, m.opening.macro,
                          (float) m.bitsUsed, m.cliffHz, (float) fileBits, (float) a->d->info.sample_rate, m.peakDb, m.loudnessLufs};
    jfloatArray out = env->NewFloatArray(14);
    if (out) env->SetFloatArrayRegion(out, 0, 14, v);
    return out;
}

/**
 * Pass 2: plays the song through the chain with these settings (values / order as setParams), the
 * linear [inputGain] the player applies before the chain (ReplayGain) and [opening] (null =
 * unknown), from [fromSeconds] for [seconds] (0: the whole song): [limiterDb, hiDb, subDb,
 * presenceDb, topDb, lraDb, restore] (see SongEffects), or null if it failed or was cancelled.
 */
JNIEXPORT jfloatArray JNICALL Java_com_allmeyn_player_dsp_NativeDsp_analysisPlay(JNIEnv* env, jclass, jlong h, jfloatArray values, jintArray order,
                                                                                jfloat inputGain, jfloatArray opening, jfloat fromSeconds, jfloat seconds, jboolean effects) {
    Analysis* a = analysisOf(h);
    Params p;
    if (!paramsFrom(env, values, order, p)) return nullptr;
    allmeyn::dsp::DynamicsMeter::Start s {};
    const bool known = opening && env->GetArrayLength(opening) >= 5;
    if (known) {
        jfloat o[5];
        env->GetFloatArrayRegion(opening, 0, 5, o);
        s = {o[0], o[1], o[2], o[3], o[4]};
    }
    const auto e = allmeyn::dsp::playThrough(*a, a->d->info.sample_rate, a->d->info.channels, p, inputGain, known ? &s : nullptr, &a->stop, fromSeconds, seconds, effects == JNI_TRUE);
    if (!e.ok) return nullptr;
    const jfloat v[10] = {e.holdDb, e.hiDb, e.subDb, e.presenceDb, e.topDb, e.lraDb, e.restore, e.bassBodyDb, e.levelDb, e.hitGapMs};
    jfloatArray out = env->NewFloatArray(10);
    if (out) env->SetFloatArrayRegion(out, 0, 10, v);
    return out;
}

JNIEXPORT void JNICALL Java_com_allmeyn_player_dsp_NativeDsp_analysisClose(JNIEnv*, jclass, jlong h) {
    delete analysisOf(h);
}

}  // extern "C"
