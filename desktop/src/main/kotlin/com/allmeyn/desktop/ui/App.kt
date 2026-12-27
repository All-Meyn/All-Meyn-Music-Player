package com.allmeyn.desktop.ui

import com.allmeyn.desktop.library.DesktopEqProfiles
import com.allmeyn.player.library.SettingsBackup
import com.allmeyn.desktop.engine.DsdPcmSetting
import com.allmeyn.player.ui.GlassFrost
import com.allmeyn.player.ui.RestorationEngineButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import com.allmeyn.player.ui.glass.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import com.allmeyn.player.ui.glass.Slider
import com.allmeyn.player.ui.glass.LocalPanelTint
import com.allmeyn.player.ui.glass.tintAlpha
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.allmeyn.desktop.engine.NativeEngine
import com.allmeyn.desktop.engine.DacVolume
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.allmeyn.desktop.engine.DspStore
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.OutputEq
import com.allmeyn.player.dsp.OutputEqStore
import com.allmeyn.player.dsp.OutputEngineStore
import com.allmeyn.player.ui.OutputEngineUi
import com.allmeyn.player.dsp.OutputId
import java.io.File
import com.allmeyn.desktop.engine.OutputSettings
import com.allmeyn.desktop.engine.ReplayGainMode
import com.allmeyn.desktop.engine.PlayState
import com.allmeyn.desktop.engine.SongScan
import com.allmeyn.desktop.engine.TrackInfo
import com.allmeyn.desktop.library.DesktopLibrary
import com.allmeyn.player.ui.glass.LocalPrismalLayers
import com.allmeyn.player.ui.glass.prismalPanel
import com.allmeyn.player.ui.glass.rememberPrismalLayers
import com.styropyr0.prismal.sources.prismalGlassLayer
import com.allmeyn.desktop.library.QueueStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.allmeyn.player.library.Track
import com.allmeyn.player.library.Album
import com.allmeyn.player.library.Artist
import com.allmeyn.player.library.LibraryIndex
import com.allmeyn.player.library.LibrarySort
import com.allmeyn.player.library.SongRecord
import com.allmeyn.player.playback.SleepTimer
import com.allmeyn.player.ui.LocalSongHistory
import com.allmeyn.player.ui.SongSettingsUi
import com.allmeyn.player.dsp.SongSettings
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val SECTIONS = listOf(
    "Albums" to Route.Albums, "Artists" to Route.Artists, "Composers" to Route.Composers, "Genres" to Route.Genres, "Songs" to Route.Songs,
    "Folders" to Route.Folders(), "Playlists" to Route.Playlists, "Queue" to Route.Queue,
    "Restoration Engine" to Route.Dsp, "Headphone EQ" to Route.Eq, "DAC" to Route.Dac, "Settings" to Route.Settings,
)

/** The whole window: sidebar (search, sections), the current screen, and the player bar. */
@Composable
fun App(library: DesktopLibrary, player: PlayerController, pickFolder: () -> String?, shortcuts: ShortcutTarget, onMiniPlayer: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var output by remember { mutableStateOf(OutputSettings.load().also { it.apply() }) }
    var replayGain by remember { mutableStateOf(ReplayGainMode.load().also { it.apply(output) }) }
    remember { DsdPcmSetting.apply() }  // DSD as PCM: the chosen low-pass
    // Pre-emphasised CDs in the library: the engine de-emphasises them (with the DSP on or off).
    LaunchedEffect(library.view) {
        if (NativeEngine.isReady) NativeEngine.playerSetPreEmphasis(library.view.tracks.filter { it.preEmphasis }.map { it.uri }.toTypedArray())
    }
    var backdrop by remember { mutableStateOf(BackdropSettings.strength()) }
    remember { SongSettings.init(File(DesktopLibrary.defaultDataDir(), "song_settings.tsv")) }
    var dsp by remember { mutableStateOf(DspStore.load().also(DspStore::apply)) }
    // Settings saved for a song or album: the engine hears of a change at once.
    val savedSettings by SongSettings.state.collectAsState()
    LaunchedEffect(savedSettings) { SongScan.settingsChanged() }
    // The headphone EQ follows the output (each output keeps its own; output_eqs.txt).
    val outputEqs = remember { OutputEqStore(File(DesktopLibrary.defaultDataDir(), "output_eqs.txt")) }
    // The Restoration Engine's settings per output (if switched on), and each output's usual volume.
    val outputEngines = remember { OutputEngineStore(File(DesktopLibrary.defaultDataDir(), "output_engines.txt")) }
    var enginesPerOutput by remember { mutableStateOf(outputEngines.enabled) }
    var volumeDb by remember { mutableStateOf<Float?>(null) }  // the output's, while low-volume listening follows it
    var currentOutput by remember { mutableStateOf<OutputId?>(null) }
    fun setDsp(change: DspParams) {
        val old = dsp
        val new = change.sanitized()
        if (new == old) return
        dsp = new
        if (new.unheld != old.unheld) DspStore.save(new)
        DspStore.apply(new)
        // Processing on/off changes how the song reaches the DAC (DSD as PCM, no bit-perfect
        // claim): reopen it, from the same spot.
        if (new.processes != old.processes) player.reopen()
        if (OutputEq.of(old) != OutputEq.of(new)) currentOutput?.let { outputEqs.remember(it, new) }
        if (new.unheld != old.unheld) currentOutput?.let { outputEngines.remember(it, new) }
        if (new.boost != old.boost) currentOutput?.let { outputEngines.setBoost(it, new.boost) }
    }
    // Settings import (SettingsBackup, shared with Android): sound settings, saved EQs (same names
    // replaced), what each output remembers, playlists (same names replaced), favorites, history and
    // settings saved for songs (songs matched by tags).
    fun importSettings(text: String): String {
        val c = SettingsBackup.decode(text) ?: return "That isn't an All-Meyn settings file."
        c.outputEngines?.let { outputEngines.importText(it); enginesPerOutput = outputEngines.enabled }  // (first: the settings below are then the output in use's)
        setDsp((c.dsp ?: dsp).copy(boost = currentOutput?.let { outputEngines.boost(it.key) } ?: 0))  // (the boost is the output's own, not in c.dsp)
        val eqs = DesktopEqProfiles()
        c.eqProfiles.forEach { eqs.save(it) }
        c.outputEqs?.let { outputEqs.importText(it) }
        val tracks = library.view.tracks
        var found = 0
        var missing = 0
        for ((name, refs) in c.playlists) {
            val songs = SettingsBackup.match(refs, tracks)
            found += songs.size
            missing += refs.size - songs.size
            library.playlists.all.filter { it.name == name }.forEach { library.playlists.delete(it.id) }
            library.playlists.create(name, songs.map { it.uri })
        }
        val more = SettingsBackup.importLibrary(c, tracks, library.history)
        return "Imported the sound settings, ${c.eqProfiles.size} saved EQs and ${c.playlists.size} playlists" +
            (if (c.playlists.isNotEmpty()) " ($found songs found" + (if (missing > 0) ", $missing not in this library" else "") + ")" else "") + "." +
            (if (more.isNotEmpty()) " Also $more." else "")
    }
    LaunchedEffect(output) {
        while (true) {
            val id = withContext(Dispatchers.IO) { outputIdOf(output) }
            if (id != null && id != currentOutput) {
                currentOutput = id
                setDsp(outputEngines.switchTo(id, outputEqs.switchTo(id, dsp)))
            }
            // A chosen device stays the same; "Windows' default" can change outside the app.
            if (output.deviceId.isNotEmpty()) break
            delay(5000)
        }
    }
    // Low-volume listening: how far the volume is below the usual one (the first time: this one).
    fun followVolume() {
        val id = currentOutput ?: return
        val db = volumeDb.takeIf { dsp.lowVolumeOn }
        val drop = if (db == null) 0f else ((outputEngines.usualDb(id.key) ?: db.also { outputEngines.setUsualDb(id, it) }) - db).coerceIn(0f, 40f)
        if (kotlin.math.abs(drop - dsp.lowVolumeDropDb) > 0.05f) setDsp(dsp.copy(lowVolumeDropDb = drop))
    }
    LaunchedEffect(output, currentOutput, dsp.lowVolumeOn) {
        if (!dsp.lowVolumeOn) { followVolume(); return@LaunchedEffect }
        while (true) {
            val v = withContext(Dispatchers.IO) { DacVolume.read(output) }
            if (v == null || !v.muted) { volumeDb = v?.db; followVolume() }
            delay(300)
        }
    }
    val stack = remember { mutableStateListOf<Route>(Route.Albums) }
    var query by remember { mutableStateOf("") }
    val history by library.history.state.collectAsState()
    LaunchedEffect(player) { player.onPlayed = library.history::played }  // Recently / Most played
    LaunchedEffect(Unit) { library.start() }
    // The queue comes back as it was (paused), once the library is there; then it's saved as it
    // changes (the position at most every 10 s while playing) and when the app closes.
    LaunchedEffect(library.loaded) {
        if (!library.loaded) return@LaunchedEffect
        withContext(Dispatchers.IO) { QueueStore.read(library.queueFile) }?.let { player.restore(it, library.view.byUri) }
        var saved = player.snapshot()
        while (true) {
            delay(2000)
            val now = player.snapshot()
            val changed = now?.copy(positionMs = 0) != saved?.copy(positionMs = 0) ||
                kotlin.math.abs((now?.positionMs ?: 0) - (saved?.positionMs ?: 0)) >= 10_000
            if (changed) {
                saved = now
                withContext(Dispatchers.IO) { if (now == null) library.queueFile.delete() else QueueStore.write(library.queueFile, now) }
            }
        }
    }
    // Media keys (system hotkeys, also in the background), when on in Settings.
    var mediaKeys by remember { mutableStateOf(MediaKeysSetting.enabled()) }
    var mediaKeysTaken by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(mediaKeys) {
        if (!NativeEngine.isReady) return@LaunchedEffect
        mediaKeysTaken = withContext(Dispatchers.IO) {
            if (mediaKeys) NativeEngine.startMediaKeys() else { NativeEngine.stopMediaKeys(); null }
        }
    }
    LaunchedEffect(player) { SleepTimer.state.map { it != null && it.endAt == null }.distinctUntilChanged().drop(1).collect { player.sleepChanged() } }
    LaunchedEffect(player) {
        while (true) {
            player.refresh()
            if (NativeEngine.isReady) {
                while (true) {
                    when (NativeEngine.pollMediaKey()) {
                        0 -> break
                        1 -> player.togglePlay()
                        2 -> player.next()
                        3 -> player.previous()
                        4 -> if (player.state == PlayState.PLAYING) player.togglePlay()  // Stop = pause (the queue stays)
                    }
                }
            }
            delay(100)
        }
    }
    val searchFocus = remember { FocusRequester() }
    // Each screen in the stack keeps its scroll position etc. while covered (as on Android), so
    // Back returns to exactly where you were; popped / left screens forget theirs.
    val screenStates = rememberSaveableStateHolder()
    fun screenKey(depth: Int, r: Route) = "$depth:$r"
    fun forget(from: Int) { for (d in from until stack.size) screenStates.removeState(screenKey(d + 1, stack[d])) }
    fun go(root: Route) { query = ""; forget(0); stack.clear(); stack.add(root) }
    fun push(r: Route) { query = ""; stack.add(r) }
    fun back() { if (stack.size > 1) { forget(stack.lastIndex); stack.removeAt(stack.lastIndex) } }
    // Keyboard shortcuts (the window passes them in; see Shortcuts.kt).
    SideEffect {
        shortcuts.handler = { action ->
            when (action) {
                ShortcutAction.PLAY_PAUSE -> player.togglePlay()
                ShortcutAction.NEXT -> player.next()
                ShortcutAction.PREVIOUS -> player.previous()
                ShortcutAction.SEEK_FORWARD -> player.seekTo(player.positionMs + 10_000)
                ShortcutAction.SEEK_BACK -> player.seekTo((player.positionMs - 10_000).coerceAtLeast(0))
                ShortcutAction.VOLUME_UP, ShortcutAction.VOLUME_DOWN, ShortcutAction.MUTE -> {
                    val out = output
                    scope.launch(Dispatchers.IO) {
                        val v = DacVolume.read(out) ?: return@launch
                        when (action) {
                            ShortcutAction.MUTE -> DacVolume.setMuted(out, !v.muted)
                            ShortcutAction.VOLUME_UP -> DacVolume.set(out, v.level + 0.02f)
                            else -> DacVolume.set(out, v.level - 0.02f)
                        }
                    }
                }
                ShortcutAction.SHUFFLE -> player.toggleShuffle()
                ShortcutAction.REPEAT -> player.cycleRepeat()
                ShortcutAction.SEARCH -> runCatching { searchFocus.requestFocus() }
                ShortcutAction.BACK -> if (query.isNotEmpty()) query = "" else back()
            }
            true
        }
    }
    val chooseFolder: () -> Unit = { pickFolder()?.let { scope.launch { library.addFolder(it) } } }
    var addingToPlaylist by remember { mutableStateOf<List<Track>?>(null) }

    val glass = rememberPrismalLayers()
    CompositionLocalProvider(LocalPrismalLayers provides glass, LocalSongHistory provides library.history, LocalAddToPlaylist provides { tracks -> if (tracks.isNotEmpty()) addingToPlaylist = tracks }) {
    // The playing song's cover, blurred and slowly turning, behind everything (the glass refracts it).
    Box(Modifier.fillMaxSize().prismalGlassLayer(glass.background)) { ArtBackdrop(player.current?.art.orEmpty(), backdrop, playing = player.state == PlayState.PLAYING) }
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            // ---- sidebar: a floating glass panel above the player bar ----
            Column(
                Modifier.padding(start = 12.dp, top = 12.dp, bottom = PLAYER_BAR_SPACE + 12.dp).width(224.dp).fillMaxHeight().prismalPanel(26.dp).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                    androidx.compose.material3.Icon(BrandMark.vector, null, tint = BrandCopper, modifier = Modifier.size(width = 46.dp, height = 24.dp))
                    Text("All-Meyn", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Search") }, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).focusRequester(searchFocus),
                )
                val root = stack.first()
                // (a low window scrolls the list)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) { SECTIONS.forEach { (label, route) ->
                    val selected = query.isBlank() && root::class == route::class
                    Text(
                        label,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f) else Color.Transparent)
                            .clickable { go(route) }.padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                } }
                library.scanProgress?.let { (done, total) ->
                    Text("Reading library… $done / $total", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // ---- screen (runs under the player bar, whose glass bends it) ----
            Box(Modifier.weight(1f).fillMaxHeight().prismalGlassLayer(glass.page)) {
                val view = library.view
                val route = stack.last()
                val needsMusic = route !is Route.Settings && route !is Route.Queue && route !is Route.Dsp && route !is Route.Eq && route !is Route.Dac && route !is Route.NowPlaying &&
                    route !is Route.Playlists && route !is Route.PlaylistPage && route !is Route.SmartPage
                when {
                    query.isNotBlank() -> SearchResults(
                        view.search.find(query), player,
                        onAlbum = { push(Route.AlbumPage(it.key)) }, onArtist = { push(Route.ArtistPage(it.name)) },
                    )
                    needsMusic && view.isEmpty -> if (library.loaded) EmptyLibrary(library, chooseFolder) else Box(Modifier.fillMaxSize())
                    else -> screenStates.SaveableStateProvider(screenKey(stack.size, route)) { when (route) {
                        Route.Albums -> {
                            val sort = library.albumSort
                            val albums = remember(view, sort, addedFor(sort, history)) { LibraryIndex.sortAlbums(view.albums, sort) { history[it]?.added ?: 0 } }
                            AlbumGrid(albums, "Albums", onOpen = { push(Route.AlbumPage(it.key)) }) { SortButton(sort, library::sortAlbumsBy) }
                        }
                        is Route.AlbumPage -> view.albums.firstOrNull { it.key == route.key }
                            ?.let { AlbumPage(it, player, onBack = ::back) } ?: Missing(::back)
                        Route.Artists -> ArtistList(view.artists, onOpen = { push(Route.ArtistPage(it.name)) })
                        is Route.ArtistPage -> view.artists.firstOrNull { it.name == route.name }
                            ?.let { a -> AlbumGrid(a.albums, a.name, onOpen = { push(Route.AlbumPage(it.key)) }, onBack = ::back) } ?: Missing(::back)
                        Route.Genres -> ArtistList(view.genres, onOpen = { push(Route.GenrePage(it.name)) }, "Genres", "No song in your library has a genre tag.")
                        is Route.GenrePage -> view.genres.firstOrNull { it.name == route.name }?.let { GroupPage(it, player, ::back) { a -> push(Route.AlbumPage(a.key)) } } ?: Missing(::back)
                        Route.Composers -> ArtistList(view.composers, onOpen = { push(Route.ComposerPage(it.name)) }, "Composers", "No song in your library has a composer tag.")
                        is Route.ComposerPage -> view.composers.firstOrNull { it.name == route.name }?.let { GroupPage(it, player, ::back) { a -> push(Route.AlbumPage(a.key)) } } ?: Missing(::back)
                        Route.Songs -> {
                            val sort = library.songSort
                            val songs = remember(view, sort, addedFor(sort, history)) { LibraryIndex.sortTracks(view.tracks, sort) { history[it]?.added ?: 0 } }
                            SongList(songs, player, sort, library::sortSongsBy)
                        }
                        is Route.Folders -> FolderBrowser(view.folders, route.path, player, onOpen = { push(Route.Folders(it)) }, onBack = if (stack.size > 1) ::back else null)
                        Route.Queue -> QueueScreen(player)
                        Route.Playlists -> PlaylistsScreen(library.playlists, view, history, onOpenSmart = { push(Route.SmartPage(it)) }, onOpen = { push(Route.PlaylistPage(it.id)) })
                        is Route.SmartPage -> SmartListPage(route.list, history, view, player, onBack = ::back)
                        is Route.PlaylistPage -> library.playlists.all.firstOrNull { it.id == route.id }
                            ?.let { PlaylistPage(it, library.playlists, view, player, onBack = ::back) } ?: Missing(::back)
                        Route.NowPlaying -> NowPlayingScreen(player, replayGain, output, onBack = { if (stack.size > 1) back() else go(Route.Albums) })
                        Route.Dsp -> {
                            // The song playing may have its own saved settings: shown and changed instead.
                            val song = player.current?.uri.orEmpty()
                            val shown = remember(dsp, savedSettings, song, view) { SongSettings.resolve(dsp, song) }
                            DspScreen(
                                shown,
                                songSettings = if (song.isEmpty()) null else {{ asHeard ->
                                    SongSettingsUi(
                                        remember(savedSettings, song, view) { SongSettings.scopeOf(song) },
                                        onSave = { SongSettings.save(song, it, asHeard) }, onRemove = { SongSettings.remove(song) },
                                    )
                                }},
                                perOutput = OutputEngineUi(enginesPerOutput, currentOutput?.label) { outputEngines.setEnabled(it, currentOutput, dsp); enginesPerOutput = it },
                            ) { change -> setDsp(SongSettings.edit(dsp, change(SongSettings.resolve(dsp, song)), song)) }
                        }
                        Route.Eq -> HeadphoneEqScreen(
                            dsp, outputEqs, currentOutput, volumeKnown = volumeDb != null,
                            onUsualVolume = { currentOutput?.let { id -> volumeDb?.let { outputEngines.setUsualDb(id, it) } }; followVolume() },
                        ) { change -> setDsp(change(dsp)) }
                        Route.Dac -> DacScreen(output) { new ->
                            output = new
                            new.save()
                            new.apply()
                            replayGain.apply(new)  // on for shared, off for bit-perfect outputs
                            player.reopen()  // hear the change now, from the same spot
                        }
                        Route.Settings -> SettingsScreen(
                            library, output,
                            replayGain = replayGain,
                            onDsdPcmChange = { player.reopen() },  // a DSD song plays with the new filter / gain now
                            onExportSettings = {
                                val tracks = library.view.tracks
                                SettingsBackup.encode(
                                    dsp.unheld, DesktopEqProfiles().load(), outputEqs.exportText(),
                                    library.playlists.all.map { it.name to SettingsBackup.refs(it.uris, tracks) },
                                    outputEngines.exportText(),
                                    SettingsBackup.history(library.history.state.value, tracks),
                                    SettingsBackup.songSettings(SongSettings.songs(), tracks), SongSettings.albumsSaved().toList(),
                                )
                            },
                            onImportSettings = { text -> importSettings(text) },
                            backdrop = backdrop,
                            glassFrost = GlassFrost.level,
                            onGlassFrostChange = { GlassFrost.level = it; BackdropSettings.setFrost(it) },
                            mediaKeys = mediaKeys,
                            mediaKeysTaken = mediaKeysTaken,
                            onMediaKeysChange = { mediaKeys = it; MediaKeysSetting.setEnabled(it) },
                            onBackdropChange = { backdrop = it; BackdropSettings.setStrength(it) },
                            onReplayGainChange = { mode ->
                                replayGain = mode
                                mode.save()
                                mode.apply(output)
                                player.reopen()
                            },
                            onAddFolder = chooseFolder,
                            onRemoveFolder = { scope.launch { library.removeFolder(it) } },
                            onRescan = { scope.launch { library.rescan() } },
                        )
                    } }
                }
            }
        }
        PlayerBar(
            player, output, Modifier.align(Alignment.BottomCenter),
            restorationOn = dsp.enabled,
            onToggleRestoration = { setDsp(dsp.copy(enabled = !dsp.enabled)) },
            onOpenRestoration = { if (query.isNotBlank() || stack.last() != Route.Dsp) go(Route.Dsp) },
            onOpenQueue = { go(Route.Queue) },
            onMiniPlayer = onMiniPlayer,
            // The song in the bar opens it in full; again = back to where you were.
            onOpenNowPlaying = {
                if (query.isBlank() && stack.last() == Route.NowPlaying) back()
                else if (player.current != null) { query = ""; if (stack.last() != Route.NowPlaying) stack.add(Route.NowPlaying) }
            },
        )
    }
    addingToPlaylist?.let { tracks -> AddToPlaylistDialog(tracks, library.playlists) { addingToPlaylist = null } }
    }
}

/** When songs were added only matters to that order (plays and favorites don't sort again). */
private fun addedFor(sort: LibrarySort, history: Map<String, SongRecord>): Int = if (sort == LibrarySort.ADDED) history.size else 0

/** A genre's or composer's albums, and its songs to play. */
@Composable
private fun GroupPage(group: Artist, player: PlayerController, onBack: () -> Unit, onOpen: (Album) -> Unit) {
    val songs = remember(group) { group.albums.flatMap { it.tracks } }
    AlbumGrid(group.albums, group.name, onOpen, onBack) { PlayShuffle(songs, player) }
}

@Composable
private fun Missing(onBack: () -> Unit) {
    Column(Modifier.padding(28.dp)) {
        ScreenTitle("Not in your library any more", onBack)
    }
}

/** Now playing, the transport controls and the seek bar. */
@Composable
fun PlayerBar(
    player: PlayerController,
    output: OutputSettings,
    modifier: Modifier = Modifier,
    restorationOn: Boolean,
    onToggleRestoration: () -> Unit,
    onOpenRestoration: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenNowPlaying: () -> Unit,
    onMiniPlayer: () -> Unit = {},
) {
    val track = player.current
    // A floating glass bar over the pages, as the Android mini player. (Taking the pointer keeps clicks
    // between its controls off the page under it.)
    Box(modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp).height(92.dp).prismalPanel(26.dp, overPage = true).pointerInput(Unit) {}) {
    CompositionLocalProvider(LocalPanelTint provides MaterialTheme.colorScheme.surface.copy(alpha = tintAlpha())) {
    Row(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.width(300.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = track != null, onClick = onOpenNowPlaying).padding(4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Cover(track?.art.orEmpty(), 60.dp)
            Column {
                Text(track?.title ?: "Nothing playing", fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (track != null) Text(track.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                player.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val color = MaterialTheme.colorScheme.onSurface
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val on = MaterialTheme.colorScheme.primary
                val off = MaterialTheme.colorScheme.onSurfaceVariant
                IconButton(onClick = player::toggleShuffle) { ControlGlyph(ControlIcon.SHUFFLE, if (player.shuffle) on else off, 16.dp) }
                IconButton(onClick = player::previous, enabled = track != null) { ControlGlyph(ControlIcon.PREVIOUS, color, 16.dp) }
                FilledIconButton(onClick = player::togglePlay, enabled = track != null, modifier = Modifier.size(44.dp)) {
                    ControlGlyph(if (player.state == PlayState.PLAYING) ControlIcon.PAUSE else ControlIcon.PLAY, MaterialTheme.colorScheme.onPrimary, 16.dp)
                }
                IconButton(
                    onClick = player::next,
                    enabled = track != null && QueueOrder.manualNext(player.index, player.queue.size, player.repeat) != null,
                ) { ControlGlyph(ControlIcon.NEXT, color, 16.dp) }
                IconButton(onClick = player::cycleRepeat) {
                    ControlGlyph(
                        if (player.repeat == RepeatMode.ONE) ControlIcon.REPEAT_ONE else ControlIcon.REPEAT,
                        if (player.repeat == RepeatMode.OFF) off else on, 16.dp,
                    )
                }
            }
            // While dragging, the bar follows the pointer; the seek happens on release.
            var dragMs by remember(track) { mutableStateOf<Float?>(null) }
            val duration = player.durationMs.coerceAtLeast(1)
            val shown = dragMs ?: player.positionMs.toFloat()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(TrackInfo.formatTime(shown.toLong()), style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(44.dp), textAlign = TextAlign.End)
                Slider(
                    value = shown.coerceIn(0f, duration.toFloat()),
                    onValueChange = { dragMs = it },
                    onValueChangeFinished = { dragMs?.let { player.seekTo(it.toLong()) }; dragMs = null },
                    valueRange = 0f..duration.toFloat(),
                    enabled = track != null,
                    modifier = Modifier.weight(1f).height(24.dp).padding(horizontal = 8.dp),
                )
                Text(TrackInfo.formatTime(player.durationMs), style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(44.dp))
            }
        }
        Row(Modifier.width(320.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                player.playing?.let { p ->
                    Text(p.formatLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                    Text(p.output, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
                }
                VolumeControl(output, sliderWidth = 130.dp)
            }
            // Click: Restoration Engine on/off; hold 1 s: its settings.
            RestorationEngineButton(RestorationMark.vector, restorationOn, onToggle = onToggleRestoration, onOpen = onOpenRestoration)
            IconButton(onClick = onOpenQueue) { ControlGlyph(ControlIcon.QUEUE, MaterialTheme.colorScheme.onSurfaceVariant, 18.dp) }
            // The mini player: a small window on top of the others instead of this one.
            IconButton(onClick = onMiniPlayer) { ControlGlyph(ControlIcon.MINI, MaterialTheme.colorScheme.onSurfaceVariant, 18.dp) }
        }
    }
    }
    }
}

/** The output songs go to, for the EQ that follows it; null if Windows has none. Off the UI thread. */
private fun outputIdOf(output: OutputSettings): OutputId? {
    if (output.isAsio) {
        val name = output.deviceId.removePrefix(OutputSettings.ASIO_PREFIX)
        return OutputId(output.deviceId, "ASIO: $name")
    }
    val devices = NativeEngine.devices()
    val d = if (output.deviceId.isEmpty()) devices.firstOrNull { it.isDefault } else devices.firstOrNull { it.id == output.deviceId }
    return when {
        d != null -> OutputId("wasapi:${d.id}", d.name)
        output.deviceId.isNotEmpty() -> OutputId("wasapi:${output.deviceId}", "Output (not connected)")
        else -> null
    }
}
