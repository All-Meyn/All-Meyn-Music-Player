package com.allmeyn.player.library

/**
 * The library's pre-emphasised CDs (CUE FLAGS PRE or a PRE_EMPHASIS tag), by the file they play
 * from: the playback sink de-emphasises them, with the Restoration Engine on or off. Set on each
 * library update; read from the playback thread.
 */
object PreEmphasis {
    @Volatile private var files: Set<String> = emptySet()

    fun set(tracks: List<Track>) {
        files = tracks.filter { it.preEmphasis }.mapTo(HashSet()) { it.fileUri }
    }

    fun has(fileUri: String): Boolean = fileUri in files
}
