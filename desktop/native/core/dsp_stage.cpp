#include "dsp_stage.h"

namespace allmeyn {

AirHint airHintFor(const SourceInfo& info) {
    if (!info.lossy) return {false, 0};
    if (info.codec == "Opus") return {true, 0};
    if (info.bitrate <= 0) return {true, 16000};
    const int kbps = info.bitrate / 1000 * (info.channels == 1 ? 2 : 1);
    if (kbps <= 64) return {true, 11000};
    if (kbps <= 96) return {true, 14000};
    if (kbps <= 128) return {true, 16000};
    if (kbps <= 192) return {true, 18000};
    return {true, 0};
}

void DspStage::setSettings(const DspSettings& s) {
    std::lock_guard<std::mutex> g(pendingLock_);
    pending_ = s;
    version_++;
    processes_ = s.processes();
}

void DspStage::configure(int sampleRate, int channels, bool pcm, AirHint first, const SongSeed& seed) {
    // Lock order everywhere: convLock_, then chainLock_.
    std::lock_guard<std::mutex> cv(convLock_);
    std::lock_guard<std::mutex> c(chainLock_);
    chain_.reset();
    if (pcm && sampleRate > 0 && channels >= 1 && channels <= dsp::kMaxChannels) {
        chain_ = std::make_unique<dsp::Chain>(sampleRate, channels);
    }
    hasChain_ = chain_ != nullptr;
    applied_ = ~0ull;  // the new chain gets the current settings on its first buffer
    if (chain_) {
        // The convolution filter, built for this stream's rate (the output isn't pulling yet).
        if (conv_) chain_->offerConvolution(dsp::buildConvKernel(*conv_, sampleRate));
    }
    {
        std::lock_guard<std::mutex> g(pendingLock_);
        sources_[0] = {0, first, false, true, seed};
        sourceCount_ = 1;
        resetPending_ = false;
    }
    std::lock_guard<std::mutex> m(metersLock_);
    metersValid_ = false;
}

void DspStage::setConvolution(std::shared_ptr<const dsp::ConvSource> source) {
    std::lock_guard<std::mutex> cv(convLock_);
    conv_ = std::move(source);
    double rate = 0;
    {
        std::lock_guard<std::mutex> c(chainLock_);
        if (chain_) rate = chain_->sampleRate();
    }
    if (rate <= 0) return;  // no stream: configure() builds it
    dsp::ConvKernel* k = conv_ ? dsp::buildConvKernel(*conv_, rate) : nullptr;  // outside the chain lock
    std::lock_guard<std::mutex> c(chainLock_);
    if (chain_ && chain_->sampleRate() == rate) chain_->offerConvolution(k);
    else dsp::freeConvKernel(k);  // the stream changed meanwhile: configure() built its own
}

void DspStage::release() {
    std::lock_guard<std::mutex> c(chainLock_);
    chain_.reset();
    hasChain_ = false;
    std::lock_guard<std::mutex> m(metersLock_);
    metersValid_ = false;
}

void DspStage::sourceAt(int64_t at, AirHint hint, const SongSeed& seed) {
    std::lock_guard<std::mutex> g(pendingLock_);
    if (sourceCount_ == kMaxPendingSources) {  // (never in practice) keep the newest
        for (int i = 1; i < sourceCount_; i++) sources_[(size_t) i - 1] = sources_[(size_t) i];
        sourceCount_--;
    }
    sources_[(size_t) sourceCount_++] = {at, hint, true, true, seed};
}

namespace {
void copyProfile(SongSeed& to, const SongSeed& from) {
    to.hasOwn = from.hasOwn;
    to.own = from.own;
    to.hasProfile = from.hasProfile;
    to.expansionPercent = from.expansionPercent;
    to.impactPercent = from.impactPercent;
    to.presencePercent = from.presencePercent;
    to.airPercent = from.airPercent;
    to.bassOn = from.bassOn;
    to.bassPercent = from.bassPercent;
    to.transitionDb = from.transitionDb;
    to.bassTransitionDb = from.bassTransitionDb;
    to.impactReleaseMs = from.impactReleaseMs;
}

/** The Restoration Engine's stages (not Volume, the limiter, crossfeed, the EQs or the held buttons). */
void copyEngine(dsp::Params& to, const dsp::Params& from) {
    to.preGainDb = from.preGainDb;
    to.declipOn = from.declipOn;
    to.declipRepair = from.declipRepair;
    to.gentleRating = from.gentleRating;
    to.companderOn = from.companderOn;
    to.expansionPercent = from.expansionPercent;
    to.transitionDb = from.transitionDb;
    to.hfTransitionDb = from.hfTransitionDb;
    to.bassOn = from.bassOn;
    to.bassPercent = from.bassPercent;
    to.bassTransitionDb = from.bassTransitionDb;
    to.impactOn = from.impactOn;
    to.impactPercent = from.impactPercent;
    to.impactReleaseMs = from.impactReleaseMs;
    to.vocalOn = from.vocalOn;
    to.presencePercent = from.presencePercent;
    to.detailPercent = from.detailPercent;
    to.airPercent = from.airPercent;
    to.deepBassOn = from.deepBassOn;
    to.deepBassPercent = from.deepBassPercent;
    to.harshOn = from.harshOn;
    to.harshPercent = from.harshPercent;
}
}  // namespace

void DspStage::updateProfile(const SongSeed& seed) {
    std::lock_guard<std::mutex> g(pendingLock_);
    for (int i = 0; i < sourceCount_; i++) {
        SongSeed& s = sources_[(size_t) i].seed;
        if (sources_[(size_t) i].song && s.songKey == seed.songKey) copyProfile(s, seed);
    }
    if (playingKey_ == seed.songKey) {  // (a song can be playing and queued: repeat one)
        profile_ = seed;
        profilePending_ = true;
    }
}

void DspStage::restart(AirHint hint) {
    std::lock_guard<std::mutex> g(pendingLock_);
    sources_[0] = {0, hint};
    sourceCount_ = 1;
    resetPending_ = true;
}

void DspStage::process(float* data, int frames, int64_t firstFrame) {
    std::lock_guard<std::mutex> c(chainLock_);
    if (!chain_) return;
    if (pendingLock_.try_lock()) {
        bool apply = applied_ != version_;
        if (apply) {
            settings_ = pending_;
            applied_ = version_;
        }
        if (resetPending_) {
            chain_->reset();
            resetPending_ = false;
        }
        // Songs starting in or before this buffer (the detector averages over seconds, so a few
        // milliseconds early doesn't matter).
        int used = 0;
        while (used < sourceCount_ && sources_[(size_t) used].at < firstFrame + frames) {
            chain_->setSource(sources_[(size_t) used].hint.lossy, sources_[(size_t) used].hint.priorCutoffHz);
            // The limiter holds its level for a whole song; a new one starts fresh. (A new stream
            // gets a new chain; a seek keeps the level: restart() isn't a new song.)
            if (sources_[(size_t) used].newSong) chain_->newSong();
            // The song's analysis, if the app made one.
            const PendingSource& src = sources_[(size_t) used];
            if (src.song) {
                chain_->seedSong(src.seed.hasOpening ? &src.seed.opening : nullptr, src.seed.holdDb);
                songClipped_ = src.seed.clipped;
                song_ = src.seed;
                playingKey_ = song_.songKey;
                profilePending_ = false;
                apply = true;  // this song's De-clipper Auto and auto settings
            }
            used++;
        }
        if (profilePending_) {
            copyProfile(song_, profile_);
            profilePending_ = false;
            apply = true;
        }
        if (apply) {
            dsp::Params p = settings_.params;
            if (song_.hasOwn) copyEngine(p, song_.own);  // settings saved for this song or album
            p.declipRepair = p.declipRepair || songClipped_;  // De-clipper Auto: rebuild this song or not
            p.deemphasis = song_.deemphasis;
            if (!song_.hasOwn && settings_.autoProfile && song_.hasProfile) {  // auto settings per song
                p.expansionPercent = song_.expansionPercent;
                p.impactPercent = song_.impactPercent;
                p.presencePercent = song_.presencePercent;
                p.airPercent = song_.airPercent;
                p.bassOn = song_.bassOn;
                p.bassPercent = song_.bassPercent;
                p.transitionDb = song_.transitionDb;
                p.bassTransitionDb = song_.bassTransitionDb;
                p.impactReleaseMs = song_.impactReleaseMs;
            }
            chain_->setParams(p);
        }
        if (used > 0) {
            for (int i = used; i < sourceCount_; i++) sources_[(size_t) (i - used)] = sources_[(size_t) i];
            sourceCount_ -= used;
        }
        pendingLock_.unlock();
    }
    if (!settings_.processes() && !song_.deemphasis) {
        if (metersLock_.try_lock()) { metersValid_ = false; metersLock_.unlock(); }
        return;  // untouched
    }
    chain_->process(data, frames);
    if (metersLock_.try_lock()) {
        meters_ = chain_->meters();
        metersValid_ = true;
        metersLock_.unlock();
    }
}

bool DspStage::meters(dsp::Meters& out) const {
    std::lock_guard<std::mutex> m(metersLock_);
    if (!metersValid_ || !running()) return false;
    out = meters_;
    return true;
}

}  // namespace allmeyn
