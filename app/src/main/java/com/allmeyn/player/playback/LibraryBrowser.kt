package com.allmeyn.player.playback

import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.allmeyn.player.AllMeynApp
import com.allmeyn.player.library.ArtProvider
import com.allmeyn.player.library.BrowseTree
import com.allmeyn.player.library.MusicLibrary
import com.allmeyn.player.library.Playlist
import com.allmeyn.player.library.Track
import com.allmeyn.player.ui.toMediaItem
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The library for other apps (Android Auto, a car's screen, Wear, assistants): browsing, search,
 * and "play this" / "play <query>". The app's own screens set fully built MediaItems, which pass
 * through untouched; items from other apps carry only an id or a search query and are resolved here.
 */
@UnstableApi
class LibraryBrowser(private val app: AllMeynApp) : MediaLibrarySession.Callback {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var cached: Triple<MusicLibrary.State, List<Playlist>, BrowseTree.Library>? = null

    fun release() = scope.cancel()

    /** The library as it is now, once loaded from its cache (at most a few seconds after start). */
    private suspend fun library(): BrowseTree.Library {
        val state = withTimeoutOrNull(5_000) { app.library.state.first { it.loaded } } ?: app.library.state.value
        val playlists = app.playlists.state.value
        cached?.let { (s, p, lib) -> if (s === state && p === playlists) return lib }
        return BrowseTree.Library(state.tracks, state.albums, state.artists, playlists).also { cached = Triple(state, playlists, it) }
    }

    private fun <T> async(block: suspend () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        scope.launch {
            try { f.set(block()) } catch (e: Throwable) { f.setException(e) }
        }
        return f
    }

    override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
        async { LibraryResult.ofItem(browsable(BrowseTree.root()), params) }

    override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> = async {
        val item = BrowseTree.item(library(), mediaId)
        if (item == null) LibraryResult.ofError(SessionError.ERROR_BAD_VALUE) else LibraryResult.ofItem(browsable(item), null)
    }

    override fun onGetChildren(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = async {
        val children = BrowseTree.children(library(), parentId)
        if (children == null) LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        else LibraryResult.ofItemList(page(children, page, pageSize).map(::browsable), params)
    }

    override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> = async {
        val n = BrowseTree.search(library(), query).size
        session.notifySearchResultChanged(browser, query, n, params)
        LibraryResult.ofVoid()
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = async { LibraryResult.ofItemList(page(BrowseTree.search(library(), query), page, pageSize).map(::browsable), params) }

    /** "Add to queue" from another app: each id becomes its song (or an album's / playlist's songs). */
    override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> {
        if (mediaItems.all { it.localConfiguration != null }) return immediate(mediaItems)
        return async {
            val lib = library()
            mediaItems.flatMap { m ->
                when {
                    m.localConfiguration != null -> listOf(m)
                    m.mediaId.isNotEmpty() -> BrowseTree.queueFor(lib, m.mediaId)?.let { (tracks, at) -> if (BrowseTree.isSong(m.mediaId)) listOf(tracks[at]) else tracks }.orEmpty().map { it.toMediaItem() }
                    else -> BrowseTree.playFromSearch(lib, m.requestMetadata.searchQuery.orEmpty()).map { it.toMediaItem() }
                }
            }
        }
    }

    /** "Play this" from another app: a song plays its album / playlist / list from that song. */
    override fun onSetMediaItems(
        mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val one = mediaItems.singleOrNull()
        if (one == null || one.localConfiguration != null) return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        return async {
            val lib = library()
            val (tracks, at) = if (one.mediaId.isNotEmpty()) BrowseTree.queueFor(lib, one.mediaId) ?: (emptyList<Track>() to 0)
            else BrowseTree.playFromSearch(lib, one.requestMetadata.searchQuery.orEmpty()) to 0
            MediaSession.MediaItemsWithStartPosition(tracks.map { it.toMediaItem() }, at, C.TIME_UNSET)
        }
    }

    /** Play on a headset or Bluetooth device with nothing loaded: the saved queue goes on. */
    override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        async { QueueKeeper.resumption(app) ?: throw UnsupportedOperationException("no saved queue") }

    // ---- items -----------------------------------------------------------------------------------

    private fun browsable(i: BrowseTree.Item): MediaItem {
        val type = when {
            i.track != null -> MediaMetadata.MEDIA_TYPE_MUSIC
            i.id == BrowseTree.ALBUMS -> MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS
            i.id == BrowseTree.ARTISTS -> MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS
            i.id == BrowseTree.PLAYLISTS -> MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS
            i.id.startsWith("album:") -> MediaMetadata.MEDIA_TYPE_ALBUM
            i.id.startsWith("artist:") -> MediaMetadata.MEDIA_TYPE_ARTIST
            i.id.startsWith("playlist:") -> MediaMetadata.MEDIA_TYPE_PLAYLIST
            else -> MediaMetadata.MEDIA_TYPE_FOLDER_MIXED
        }
        val meta = MediaMetadata.Builder()
            .setTitle(i.title)
            .setSubtitle(i.subtitle.ifEmpty { null })
            .setArtist(i.track?.artist?.ifBlank { null })
            .setAlbumTitle(i.track?.album?.ifBlank { null })
            .setIsBrowsable(i.browsable)
            .setIsPlayable(i.playable)
            .setMediaType(type)
            .setArtworkUri(ArtProvider.uriFor(app.packageName, i.art))
            .apply {
                // Android Auto: albums as a grid of covers, songs as a list.
                if (i.browsable) setExtras(Bundle().apply {
                    putInt(CONTENT_STYLE_BROWSABLE, if (i.gridChildren) STYLE_GRID else STYLE_LIST)
                    putInt(CONTENT_STYLE_PLAYABLE, STYLE_LIST)
                })
            }
            .build()
        return MediaItem.Builder().setMediaId(i.id).setMediaMetadata(meta).build()
    }

    private fun <T> page(list: List<T>, page: Int, pageSize: Int): List<T> {
        if (pageSize <= 0 || pageSize == Int.MAX_VALUE) return list
        val from = page.toLong() * pageSize
        if (from >= list.size) return emptyList()
        return list.subList(from.toInt(), minOf(list.size, (from + pageSize).toInt()))
    }

    private fun <T> immediate(v: T): ListenableFuture<T> = SettableFuture.create<T>().apply { set(v) }

    private companion object {
        const val CONTENT_STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        const val CONTENT_STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        const val STYLE_LIST = 1
        const val STYLE_GRID = 2
    }
}
