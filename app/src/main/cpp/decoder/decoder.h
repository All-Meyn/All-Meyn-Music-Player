// All-Meyn file decoders: formats Media3 can't read itself (DSF, DFF, APE, WavPack).
// Each decoder turns a file (read with pread on a file descriptor, so seeking is free) into
// interleaved little-endian PCM frames. The Kotlin side wraps that in an RF64 WAV stream that
// Media3's WavExtractor plays and seeks.

#ifndef ALLMEYN_DECODER_H
#define ALLMEYN_DECODER_H

#include <stdint.h>

// Output sample formats.
enum {
    DEC_S16 = 1,
    DEC_S24 = 2,  // packed 3 bytes
    DEC_S32 = 3,
    DEC_F32 = 4,
};

typedef struct {
    int sample_rate;
    int channels;
    int format;
    int64_t total_frames;
    int is_dsd;  // source is DSD (DSF/DFF)
    int is_dop;  // output is DoP: DSD packed in 24-bit PCM, only for a DoP-capable DAC
    int is_native;  // output is raw DSD for the DAC's native DSD mode (see dsd.c)
    char desc[96];
} DecInfo;

typedef struct Decoder Decoder;
struct Decoder {
    DecInfo info;
    /** Writes up to max_frames interleaved frames to out. Returns frames written, 0 at end, <0 on error. */
    int (*read)(Decoder *d, uint8_t *out, int max_frames);
    /** Positions so the next read starts at output frame [frame]. Returns 0 or <0 on error. */
    int (*seek)(Decoder *d, int64_t frame);
    void (*close)(Decoder *d);
};

int dec_sample_bytes(int format);

/**
 * DSF/DFF. Output, first that applies: raw DSD for the DAC's native mode when the DSD rate is at
 * most [native_max_rate] (0 = never) and the file is stereo; DoP when [dop] and the rate allows;
 * otherwise PCM. NULL if not DSD.
 */
Decoder *dsd_open(int fd, int dop, uint32_t native_max_rate, char *err, int err_len);

/** As dsd_open, with the PCM low-pass's -6 dB point: 24000, 30000 (both at 88.2 / 96 kHz) or 40000 (0 = 40000). */
Decoder *dsd_open_pcm(int fd, int dop, uint32_t native_max_rate, int pcm_cutoff_hz, char *err, int err_len);

/** APE/WavPack through FFmpeg. NULL if not supported or FFmpeg isn't built in. */
Decoder *ff_open(int fd, char *err, int err_len);

/**
 * Any container and codec this FFmpeg build reads (FLAC, ALAC/AAC in M4A, MP3, WAV, AIFF, APE,
 * WavPack): for song analysis, which reads the next song ahead of playback. The length may be
 * unknown (total_frames 0). NULL if unreadable or FFmpeg isn't built in.
 */
Decoder *ff_open_any(int fd, char *err, int err_len);

/** A tag of a decoder from ff_open / ff_open_any (key any case), e.g. "REPLAYGAIN_TRACK_GAIN"; NULL if missing. */
const char *ff_tag(Decoder *d, const char *key);

#endif
