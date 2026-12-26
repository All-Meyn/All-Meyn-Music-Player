package com.allmeyn.player.ui

import com.allmeyn.player.library.M3u
import com.allmeyn.player.library.PlaylistTransfer
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.allmeyn.player.playback.LibraryAnalysis
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.common.MediaItem
import android.provider.MediaStore
import android.app.SearchManager
import androidx.media3.session.SessionToken
import com.allmeyn.player.AllMeynApp
import com.allmeyn.player.R
import com.allmeyn.player.decode.DecodeRegistry
import com.allmeyn.player.playback.PlaybackService
import com.allmeyn.player.playback.ReplayGain
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.usb.UsbAudioDriver
import com.google.common.util.concurrent.ListenableFuture
import com.wexpa.liquidglass.LiquidGlassTheme
import com.styropyr0.prismal.sources.prismalGlassLayer
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import com.wexpa.liquidglass.material3.NavigationBar
import com.wexpa.liquidglass.material3.NavigationBarItem
import com.wexpa.liquidglass.material3.Surface as GlassSurface
import kotlinx.coroutines.delay
import androidx.compose.runtime.collectAsState
import com.allmeyn.player.dsp.SongSettings
import com.allmeyn.player.library.CueRef
import com.allmeyn.player.library.SmartList
import com.allmeyn.player.library.LibrarySort
import com.allmeyn.player.library.LibraryIndex
import com.allmeyn.player.playback.SongAnalyses
import com.allmeyn.player.dsp.resolutionLabel

@UnstableApi
class MainActivity : ComponentActivity() {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)

    /** "Play <query>" from the Assistant (MEDIA_PLAY_FROM_SEARCH), played once the player is connected. */
    private var pendingSearch: String? = null

    /** Bumped by each tap on the media notification (ACTION_OPEN_NOW_PLAYING): opens Now playing. */
    private var openNowPlaying by mutableIntStateOf(0)

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        GlassFrost.level = BackdropSettings.frost(this)
        GlassTrial.load(this)
        FrameStats.watch(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Opened from the media notification (not a recreation, nor from Recents, which replays the intent).
        if (savedInstanceState == null && intent.opensNowPlaying()) openNowPlaying++
        if (savedInstanceState == null) takeSearch(intent)
        val app = application as AllMeynApp
        // Launched by plugging in the DAC ("Always open All-Meyn"): permission is granted now.
        app.usbDriver.maybeAutoEnable(UsbAudioDriver.ATTACH_SETTLE_MS)
        setContent {
            // The animated intro (once per launch) sits above the glass layer: glass elements are
            // drawn over everything else inside LiquidGlassTheme, so inside it the glass buttons
            // and bars showed through the intro.
            AllMeynTheme(overlay = { StartupOverlay() }) {
                // Compose 1.13 plays Android's tap sound on every button by default: not over the music.
                SoundEffectOnInteraction(enabled = false) {
                    ProvideWindowSize { AppRoot(controller, app, openNowPlaying) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.opensNowPlaying()) openNowPlaying++
        takeSearch(intent)
        (application as AllMeynApp).usbDriver.maybeAutoEnable(UsbAudioDriver.ATTACH_SETTLE_MS)
    }

    override fun onStart() {
        super.onStart()
        LibraryAnalysis.check(application as AllMeynApp)  // (on screen: its service may be started)
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            // Ignore a connection that onStop() already released.
            if (controllerFuture === future) {
                controller = future.get()
                playPendingSearch()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** The Assistant's "play <query>" (blank: "play music"): the library session finds what to play. */
    private fun takeSearch(intent: Intent?) {
        if (intent?.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        pendingSearch = intent.getStringExtra(SearchManager.QUERY).orEmpty()
        playPendingSearch()
    }

    private fun playPendingSearch() {
        val query = pendingSearch ?: return
        val c = controller ?: return
        pendingSearch = null
        c.setMediaItem(MediaItem.Builder().setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).build()).build())
        c.prepare()
        c.play()
        openNowPlaying++
    }

    override fun onStop() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
        super.onStop()
    }
}

@Composable
private fun AllMeynTheme(overlay: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    // The brand's copper on cool, near-neutral greys (the logo's tile), in place of wallpaper colours.
    val scheme = if (dark) AllMeynDarkColors else AllMeynLightColors
    // Liquid Glass: records the screen once per frame; every glass element below refracts it. The
    // dialogs and menus draw in this window too, so it wraps everything, the playlist dialog included.
    MaterialTheme(colorScheme = scheme) {
        Box(Modifier.fillMaxSize()) {
            // renderScale 0.7: the glass records and refracts at 70 % resolution. The library measured
            // this halving janky frames when scrolling (docs/performance.md); edges stay sharp.
            LiquidGlassTheme(dark = dark, background = scheme.surface, renderScale = 0.7f) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
            overlay() // drawn after (above) the glass layer
        }
    }
}

/** The media notification's tap (PlaybackService's session activity). */
const val ACTION_OPEN_NOW_PLAYING = "com.allmeyn.player.OPEN_NOW_PLAYING"

private fun Intent?.opensNowPlaying() =
    this?.action == ACTION_OPEN_NOW_PLAYING && flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

private enum class Tab(val label: String) { Albums("Albums"), Artists("Artists"), Songs("Songs"), Playlists("Playlists"), Folders("Folders") }

@Composable
private fun Tab.icon(): ImageVector = when (this) {
    Tab.Albums -> PlayerIcons.Album
    Tab.Artists -> Icons.Filled.Person
    Tab.Songs -> Icons.AutoMirrored.Filled.List
    Tab.Playlists -> PlayerIcons.Playlist
    Tab.Folders -> PlayerIcons.Folder
}

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(controller: MediaController?, app: AllMeynApp, openNowPlaying: Int) {
    val player = rememberPlayerUi(controller)
    val library by app.library.state.collectAsStateWithLifecycle()
    val driver by app.usbDriver.state.collectAsStateWithLifecycle()
    val androidDac by app.usbDac.status.collectAsStateWithLifecycle()
    val playlists by app.playlists.state.collectAsStateWithLifecycle()
    val byUri = remember(library.tracks) { library.tracks.associateBy { it.uri } }
    val history by app.history.state.collectAsState()
    val context = LocalContext.current
    // Songs waiting for the "Add to playlist" dialog, as URIs (one per line) so it survives folding.
    var pendingAddUris by rememberSaveable { mutableStateOf("") }
    val pendingAdd = remember(pendingAddUris, byUri) {
        pendingAddUris.takeIf { it.isNotEmpty() }?.split('\n')?.mapNotNull { byUri[it] }?.takeIf { it.isNotEmpty() }
    }
    fun added(name: String, n: Int) = Toast.makeText(context, "Added ${countOf(n, "song")} to $name", Toast.LENGTH_SHORT).show()

    var tab by rememberSaveable { mutableStateOf(Tab.Albums) }
    var people by rememberSaveable { mutableStateOf(PeopleView.ARTISTS) }
    // The order of the Albums and Songs tabs, remembered.
    val libraryPrefs = remember { app.getSharedPreferences("library", android.content.Context.MODE_PRIVATE) }
    var albumSort by remember { mutableStateOf(LibrarySort.of(libraryPrefs.getString("albumSort", null), LibrarySort.ARTIST)) }
    var songSort by remember { mutableStateOf(LibrarySort.of(libraryPrefs.getString("songSort", null), LibrarySort.TITLE)) }
    // (when songs were added only matters to that order: plays and favorites don't sort again)
    val addedFor = history.takeIf { albumSort == LibrarySort.ADDED || songSort == LibrarySort.ADDED }
    val albums = remember(library.albums, albumSort, addedFor?.size) { LibraryIndex.sortAlbums(library.albums, albumSort) { history[it]?.added ?: 0 } }
    val songs = remember(library.tracks, songSort, addedFor?.size) { LibraryIndex.sortTracks(library.tracks, songSort) { history[it]?.added ?: 0 } }
    // Saved, so folding, unfolding or rotating keeps the open screen; each screen (and each tab)
    // keeps its own scroll position and dialogs in the state holder while it is on the stack.
    val stack = rememberSaveable(saver = RouteStackSaver) { mutableStateListOf<Route>() }
    val top = stack.lastOrNull()
    // The mini player's Restoration Engine mark: tap = on/off, hold = its settings.
    val toggleRestoration: () -> Unit = { DspSettings.update(app) { it.copy(enabled = !it.enabled) } }
    val openRestoration: () -> Unit = { if (stack.lastOrNull() != Route.DspRoute) stack.add(Route.DspRoute) }
    // A tap on the media notification: Now playing, once the player is connected and has a song.
    var handledNowPlaying by remember { mutableIntStateOf(0) }  // lives as long as the activity's counter
    LaunchedEffect(openNowPlaying, player.hasMedia) {
        if (openNowPlaying > handledNowPlaying && player.hasMedia) {
            handledNowPlaying = openNowPlaying
            if (stack.lastOrNull() != Route.NowPlayingRoute) stack.add(Route.NowPlayingRoute)
        }
    }
    // Glass that appears in a page draws over the bars (GlassStacking): the bars enter composition
    // again after it. Right after a tab or screen change that waits for the tab bar's lens to finish
    // sliding (rebuilding the bar would cut it short); while scrolling it's at once.
    var barsKey by remember { mutableIntStateOf(0) }
    val navChangedAt = remember(tab, stack.size) { System.currentTimeMillis() }
    val glassEpoch = GlassStacking.epoch
    LaunchedEffect(glassEpoch) {
        if (glassEpoch == 0) return@LaunchedEffect
        val sinceNav = System.currentTimeMillis() - navChangedAt
        if (sinceNav < 450) delay(450 - sinceNav)
        barsKey++
    }
    val screenStates = rememberSaveableStateHolder()
    fun screenKey(depth: Int, r: Route?) = if (r == null) "tab:${tab.name}" else "$depth:${r.encode()}"
    fun pop() {
        if (stack.isEmpty()) return
        screenStates.removeState(screenKey(stack.size, stack.last()))
        stack.removeAt(stack.lastIndex)
    }
    BackHandler(enabled = stack.isNotEmpty()) { pop() }
    val window = LocalWindowSize.current
    // Open Fold / tablet with something playing: Now playing 60 %, the library 40 % (SplitLayout).
    val split = window.splits && player.hasMedia
    // Now playing then has its own side, so it leaves the library's screen stack (scroll positions
    // of screens opened above it start fresh).
    LaunchedEffect(split, stack.size) {
        if (!split) return@LaunchedEffect
        for (i in stack.indices.reversed()) {
            if (stack[i] == Route.NowPlayingRoute) {
                screenStates.removeState(screenKey(i + 1, stack[i]))
                stack.removeAt(i)
            }
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) app.library.addFolder(uri)
    }
    // Playlists from and to .m3u files. (Their types vary by device: any file can be picked.)
    val transfers = rememberCoroutineScope()
    fun transfer(work: () -> String) {
        transfers.launch { Toast.makeText(context, withContext(Dispatchers.IO) { work() }, Toast.LENGTH_LONG).show() }
    }
    val importM3u = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) transfer { PlaylistTransfer.import(app, uri) }
    }
    var exporting by rememberSaveable { mutableStateOf("") }  // the playlist's id, while its file is picked
    val exportM3u = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val list = app.playlists.state.value.firstOrNull { it.id == exporting }
        if (uri != null && list != null) transfer { PlaylistTransfer.export(app, list, uri) }
    }
    // "Add folder" first explains, in our style, the system picker that comes next.
    var choosingFolder by rememberSaveable { mutableStateOf(false) }
    val addFolder = { choosingFolder = true }

    // Live readouts: plugin meter, decoder, driver status.
    var peak by remember { mutableFloatStateOf(0f) }
    var pluginFormat by remember { mutableStateOf("—") }
    var decoderLabel by remember { mutableStateOf<String?>(null) }
    var decoderError by remember { mutableStateOf<String?>(null) }
    var driverStatus by remember { mutableStateOf("") }
    var gainLabel by remember { mutableStateOf<String?>(null) }
    var replayGainMode by remember { mutableStateOf(ReplayGain.mode(app)) }
    var backdropStrength by remember { mutableStateOf(BackdropSettings.strength(app)) }
    var libraryLeft by remember { mutableStateOf(BackdropSettings.libraryLeft(app)) }
    var dspParams by remember { mutableStateOf(DspSettings.live) }
    var enginesPerOutput by remember { mutableStateOf(app.outputs.engines.enabled) }
    LaunchedEffect(stack.size) { enginesPerOutput = app.outputs.engines.enabled }  // (a settings import can change it)
    // The EQ can also change without the DSP screen (it follows the output): keep the screen current.
    DisposableEffect(Unit) {
        val l: (DspParams, DspParams) -> Unit = { _, new -> dspParams = new }
        DspSettings.addListener(l)
        dspParams = DspSettings.live
        onDispose { DspSettings.removeListener(l) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            peak = app.levelMeter.peak
            pluginFormat = app.levelMeter.formatLabel
            decoderLabel = DecodeRegistry.lastDescription
            decoderError = DecodeRegistry.lastError
            gainLabel = ReplayGain.applied
            delay(100)
        }
    }
    LaunchedEffect(driver.active) {
        if (!driver.active) driverStatus = ""
        while (driver.active) {
            app.usbDriver.status { driverStatus = it }
            delay(500)
        }
    }
    fun setDriver(on: Boolean) {
        val wasPlaying = player.controllerIsPlaying
        player.pause() // PlaybackService rebuilds the audio output once the route has changed
        val done: (String) -> Unit = { player.resumeIf(wasPlaying) }
        if (on) app.usbDriver.enable(done) else app.usbDriver.disable(done)
    }
    val sourceLabel = decoderLabel ?: pluginFormat.takeIf { it != "—" }.orEmpty()
    // Bluetooth: the headset and the codec Android uses (needs "Nearby devices" from Android 12,
    // asked for once per launch, the first time music plays over Bluetooth).
    val output by app.outputs.current.collectAsStateWithLifecycle()
    val btCodec by app.bluetoothCodec.codec.collectAsStateWithLifecycle()
    var btPermitted by remember { mutableStateOf(app.bluetoothCodec.permitted()) }
    var btAsked by rememberSaveable { mutableStateOf(false) }
    val askBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        btPermitted = granted
        if (granted) app.bluetoothCodec.readNow()
    }
    val onBluetooth = output?.key?.startsWith("bt:") == true
    LaunchedEffect(onBluetooth, player.isPlaying) {
        if (onBluetooth && player.isPlaying && !btPermitted && !btAsked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            btAsked = true
            askBluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }
    val bluetoothLabel = output?.takeIf { onBluetooth }?.let { o ->
        o.label + " · " + when {
            btCodec != null -> btCodec!!.label
            !btPermitted -> "allow Nearby devices to see the codec"
            else -> "codec shows after the headset reconnects"
        }
    }
    // What the file really holds (song analysis; known a moment after the song is first analysed).
    var qualityLabel by remember(player.currentUri) { mutableStateOf<String?>(null) }
    LaunchedEffect(player.currentUri) {
        while (true) {
            qualityLabel = resolutionLabel(SongAnalyses.get(CueRef.parse(player.currentUri)?.fileUri ?: player.currentUri))
            delay(2000)
        }
    }
    val route = driverStatus.lineSequence().firstOrNull { it.startsWith("Player output:") }?.substringAfter(": ").orEmpty()

    // Haze's glass samples the background and the page (Liquid Glass records the screen itself).
    val haze = rememberHazeState()
    val prismal = rememberPrismalLayers()
    if (GlassTrial.prismal) Box(Modifier.fillMaxSize().prismalGlassLayer(prismal.background)) { ArtBackdrop(player.artPath, backdropStrength, playing = player.isPlaying) }
    else ArtBackdrop(player.artPath, backdropStrength, playing = player.isPlaying, modifier = if (GlassTrial.haze) Modifier.hazeSource(haze, zIndex = 0f) else Modifier)

    if (choosingFolder) {
        ChooseFolderSheet(
            onContinue = { choosingFolder = false; pickFolder.launch(MusicFolderUri) },
            onDismiss = { choosingFolder = false },
        )
    }

    pendingAdd?.let { songs ->
        AddToPlaylistDialog(
            tracks = songs,
            playlists = playlists,
            onAdd = { p -> app.playlists.add(p.id, songs.map { it.uri }); pendingAddUris = ""; added(p.name, songs.size) },
            onCreate = { name -> app.playlists.create(name, songs.map { it.uri }); pendingAddUris = ""; added(name, songs.size) },
            onDismiss = { pendingAddUris = "" },
        )
    }

    // Now playing, full screen or (open Fold) on its own side of the split.
    val nowPlaying: @Composable () -> Unit = {
        NowPlaying(player, sourceLabel, peak, driver, route, gainLabel, dspParams.processes, bluetoothLabel, qualityLabel, app.usbDriver::setVolumeStep) {
            // Beside shuffle, as on the mini player: tap = on/off, hold 1 s = its settings.
            RestorationEngineButton(
                ImageVector.vectorResource(R.drawable.ic_restoration_engine), dspParams.enabled,
                onToggle = toggleRestoration, onOpen = openRestoration,
            )
        }
    }

    CompositionLocalProvider(LocalPrismalLayers provides prismal, LocalSongHistory provides app.history, LocalAddToPlaylist provides { songs -> pendingAddUris = songs.joinToString("\n") { it.uri } }) {
    SplitLayout(split, libraryLeft, nowPlaying) {
    Scaffold(
        containerColor = Color.Transparent, // the blurred cover (or the plain surface) shows through
        topBar = {
            TrialTopBar(
                haze,
                title = {
                    Text(
                        when (top) {
                            is Route.AlbumRoute -> library.albums.firstOrNull { it.key == top.key }?.title.orEmpty()
                            is Route.ArtistRoute -> top.name
                            is Route.GenreRoute -> top.name
                            is Route.ComposerRoute -> top.name
                            is Route.FolderRoute -> top.path.substringAfterLast('/')
                            is Route.PlaylistRoute -> playlists.firstOrNull { it.id == top.id }?.name.orEmpty()
                            is Route.SmartRoute -> SmartList.entries.firstOrNull { it.id == top.id }?.title.orEmpty()
                            Route.NowPlayingRoute -> "Now playing"
                            Route.QueueRoute -> "Queue"
                            Route.SearchRoute -> "Search"
                            Route.DspRoute -> "Restoration Engine"
                            Route.EqRoute -> "Headphone EQ"
                            Route.DacRoute -> "DAC"
                            Route.SettingsRoute -> "Settings"
                            null -> "All-Meyn"
                        },
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                },
                // Null, not empty: the glass bar draws a round button / capsule around whatever it is given.
                navigationIcon = if (top == null) null else {
                    {
                        IconButton(onClick = { pop() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                        }
                    }
                },
                // Settings only on the library's main screen: every other screen goes back there.
                actions = if (top != null && top != Route.NowPlayingRoute && !split) null else {
                    {
                        // The split: swap the library and Now playing sides (same as Settings → Appearance).
                        if (split) {
                            IconButton(onClick = { libraryLeft = !libraryLeft; BackdropSettings.setLibraryLeft(app, libraryLeft) }) {
                                Icon(PlayerIcons.SwapSides, if (libraryLeft) "Move the library to the right" else "Move the library to the left")
                            }
                        }
                        if (top == null) {
                            IconButton(onClick = { stack.add(Route.SearchRoute) }) { Icon(Icons.Filled.Search, "Search") }
                        }
                        // In the split Now playing has no top bar: the queue button sits here instead.
                        if (top == Route.NowPlayingRoute || (split && top != Route.QueueRoute)) {
                            IconButton(onClick = { stack.add(Route.QueueRoute) }) { Icon(PlayerIcons.Queue, "Queue") }
                        }
                        if (top == null) {
                            IconButton(onClick = { stack.add(Route.SettingsRoute) }) { Icon(Icons.Filled.Settings, "Settings") }
                        }
                    }
                },
                // Sideways phones are short on height: a slimmer bar.
                expandedHeight = if (window.short) 56.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
            )
        },
        bottomBar = {
            val bars: @Composable () -> Unit = {
            val showMini = player.hasMedia && top != Route.NowPlayingRoute && !split
            val showTabs = top == null
            val tabList = Tab.entries.map { it.label to it.icon() }
            val tabItems: @Composable RowScope.() -> Unit = {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = {
                            Icon(t.icon(), t.label)
                        },
                        label = { Text(t.label) },
                    )
                }
            }
            if (showMini && showTabs && window.short && window.wide) {
                // Phone turned sideways: mini player and tabs share one row, saving ~76 dp of height.
                Row(Modifier.navigationBarsPadding().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    MiniPlayer(haze, player, Modifier.weight(1f), dspParams.enabled, toggleRestoration, openRestoration) { stack.add(Route.NowPlayingRoute) }
                    if (GlassTrial.prismal) PrismalTabBar(tab.ordinal, tabList, { tab = Tab.entries[it] }, Modifier.weight(1f), WindowInsets(0))
                    else if (GlassTrial.haze) HazeTabBar(haze, tab.ordinal, tabList, { tab = Tab.entries[it] }, Modifier.weight(1f), WindowInsets(0))
                    else NavigationBar(Modifier.weight(1f), windowInsets = WindowInsets(0), content = tabItems)
                }
            } else {
                // The glass tab bar keeps clear of the system navigation bar itself; alone, the mini player must.
                // On wide screens both stay a comfortable width, centred.
                Column(
                    if (showTabs) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().navigationBarsPadding(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (showMini) MiniPlayer(haze, player, Modifier.widthIn(max = MaxContentWidth), dspParams.enabled, toggleRestoration, openRestoration) { stack.add(Route.NowPlayingRoute) }
                    if (showTabs && GlassTrial.prismal) PrismalTabBar(tab.ordinal, tabList, { tab = Tab.entries[it] }, Modifier.widthIn(max = 560.dp))
                    else if (showTabs && GlassTrial.haze) HazeTabBar(haze, tab.ordinal, tabList, { tab = Tab.entries[it] }, Modifier.widthIn(max = 560.dp))
                    else if (showTabs) NavigationBar(Modifier.widthIn(max = 560.dp), content = tabItems)
                }
            }
            }
            if (GlassTrial.look == GlassLook.CURRENT) key(barsKey) { bars() } else BarsAbovePage(glassEpoch, bars)  // (at once: they keep their state)
        },
    ) { padding ->
        // The content runs under the bottom bars (the glass refracts it); lists pad their end instead.
        val dir = LocalLayoutDirection.current
        val above = PaddingValues(start = padding.calculateStartPadding(dir), top = padding.calculateTopPadding(), end = padding.calculateEndPadding(dir))
        CompositionLocalProvider(LocalBottomBarPadding provides padding.calculateBottomPadding()) {
        Column(Modifier.padding(above).fillMaxSize().nestedScroll(FrameStats.scrolling).then(if (GlassTrial.haze) Modifier.hazeSource(haze, zIndex = 1f) else if (GlassTrial.prismal) Modifier.prismalGlassLayer(prismal.page) else Modifier)) {
            val problem = listOfNotNull(player.error, decoderError?.let { "Decoder: $it" }).joinToString("\n")
            if (problem.isNotEmpty()) ErrorBanner(problem) {
                player.error = null
                DecodeRegistry.lastError = null
            }
            Box(Modifier.weight(1f)) {
                val playing = player.currentUri
                // A restored screen can come back before the library has loaded, or point at
                // something a rescan removed.
                val missing: @Composable (String) -> Unit = { what ->
                    if (!library.loaded) Loading() else EmptyState(PlayerIcons.Note, "This $what isn't in your library any more")
                }
                screenStates.SaveableStateProvider(screenKey(stack.size, top)) {
                    when (top) {
                        is Route.AlbumRoute -> library.albums.firstOrNull { it.key == top.key }
                            ?.let { AlbumDetail(it, playing, player) } ?: missing("album")
                        is Route.ArtistRoute -> library.artists.firstOrNull { it.name == top.name }
                            ?.let { a -> ArtistDetail(a, { stack.add(Route.AlbumRoute(it.key)) }, player) } ?: missing("artist")
                        is Route.GenreRoute -> library.genres.firstOrNull { it.name == top.name }
                            ?.let { a -> ArtistDetail(a, { stack.add(Route.AlbumRoute(it.key)) }, player) } ?: missing("genre")
                        is Route.ComposerRoute -> library.composers.firstOrNull { it.name == top.name }
                            ?.let { a -> ArtistDetail(a, { stack.add(Route.AlbumRoute(it.key)) }, player) } ?: missing("composer")
                        is Route.FolderRoute -> FolderBrowser(library.folderTree, top.path, { stack.add(Route.FolderRoute(it)) }, playing, player)
                        Route.QueueRoute -> QueueScreen(player) { name, uris ->
                            app.playlists.create(name, uris)
                            added(name, uris.size)
                        }
                        is Route.PlaylistRoute -> playlists.firstOrNull { it.id == top.id }?.let { p ->
                            PlaylistDetail(
                                playlist = p, byUri = byUri, playingUri = playing, player = player,
                                onRemove = { app.playlists.removeAt(p.id, it) },
                                onMove = { from, to -> app.playlists.move(p.id, from, to) },
                                onRename = { app.playlists.rename(p.id, it) },
                                onExport = { exporting = p.id; exportM3u.launch(M3u.fileName(p.name)) },
                                onDelete = { app.playlists.delete(p.id); pop() },
                            )
                        } ?: missing("playlist")
                        is Route.SmartRoute -> SmartList.entries.firstOrNull { it.id == top.id }
                            ?.let { SmartListDetail(it, history, byUri, playing, player) } ?: missing("list")
                        Route.SearchRoute -> SearchScreen(
                            library = library,
                            playingUri = playing,
                            player = player,
                            onOpenAlbum = { stack.add(Route.AlbumRoute(it.key)) },
                            onOpenArtist = { stack.add(Route.ArtistRoute(it.name)) },
                        )
                        Route.NowPlayingRoute -> nowPlaying()
                        Route.DspRoute -> {
                            // The song playing may have its own saved settings: shown and changed instead.
                            val songKey = CueRef.parse(playing)?.fileUri ?: playing
                            val saved by SongSettings.state.collectAsState()
                            val shown = remember(dspParams, saved, songKey, library.tracks) { SongSettings.resolve(dspParams, songKey) }
                            DspScreen(
                                shown,
                                songSettings = if (songKey.isEmpty()) null else {{ asHeard ->
                                    SongSettingsUi(
                                        remember(saved, songKey, library.tracks) { SongSettings.scopeOf(songKey) },
                                        onSave = { SongSettings.save(songKey, it, asHeard) }, onRemove = { SongSettings.remove(songKey) },
                                    )
                                }},
                                perOutput = OutputEngineUi(enginesPerOutput, output?.label) { app.outputs.setEnginesPerOutput(it); enginesPerOutput = it },
                            ) { change ->
                                DspSettings.update(app) { g -> SongSettings.edit(g, change(SongSettings.resolve(g, songKey)), songKey) }
                                dspParams = DspSettings.live
                            }
                        }
                        Route.EqRoute -> HeadphoneEqScreen(dspParams, app.outputs) { change ->
                            DspSettings.update(app, change)
                            dspParams = DspSettings.live
                        }
                        Route.DacRoute -> DacScreen(
                            driver = driver,
                            driverStatus = driverStatus,
                            androidDac = androidDac,
                            onDriver = ::setDriver,
                            onDacVolume = app.usbDriver::setVolumeStep,
                            onNativeDsd = { app.usbDriver.nativeDsdEnabled = it },
                            onAutoForDsd = { app.usbDriver.autoEnableForDsd = it },
                            onProbe = { cb -> app.usbDriver.probe(cb) },
                            onTone = { rate, bits -> player.pause(); app.usbDriver.startTone(rate, bits) {} },
                        )
                        Route.SettingsRoute -> SettingsScreen(
                            library = library,
                            folderLabel = app.library::folderLabel,
                            onAddFolder = addFolder,
                            onRemoveFolder = app.library::removeFolder,
                            onRescan = app.library::rescan,
                            replayGain = replayGainMode,
                            onReplayGain = { replayGainMode = it; ReplayGain.setMode(app, it) },
                            backdropStrength = backdropStrength,
                            onBackdropStrength = { backdropStrength = it; BackdropSettings.setStrength(app, it) },
                            glassFrost = GlassFrost.level,
                            onGlassFrost = { GlassFrost.level = it; BackdropSettings.setFrost(app, it) },
                            libraryLeft = libraryLeft,
                            onLibraryLeft = { libraryLeft = it; BackdropSettings.setLibraryLeft(app, it) },
                            restorationDetail = when {
                                !dspParams.enabled -> "Off"
                                dspParams.stagesOn.isEmpty() -> "On, but no processor is switched on"
                                else -> "On: " + dspParams.stagesOn.joinToString(", ")
                            },
                            eqOn = dspParams.eqActive || dspParams.convActive,
                            dacLabel = if (driver.active) "${driver.deviceName ?: "USB DAC"} · All-Meyn USB driver" else (androidDac.deviceName ?: "Phone output"),
                            onOpenDsp = { stack.add(Route.DspRoute) },
                            onOpenEq = { stack.add(Route.EqRoute) },
                            onOpenDac = { stack.add(Route.DacRoute) },
                            pluginName = app.levelMeter.name,
                            pluginFormat = pluginFormat,
                            decoderLabel = decoderLabel,
                            peak = peak,
                        )
                        null -> if (library.tracks.isEmpty()) {
                            EmptyLibrary(library.scanning || !library.loaded, library.progress, addFolder)
                        } else {
                            Column {
                                if (library.scanning) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                }
                                when (tab) {
                                    Tab.Albums -> AlbumsGrid(
                                        albums,
                                        header = { SortButton(albumSort, { albumSort = it; libraryPrefs.edit().putString("albumSort", it.id).apply() }) },
                                    ) { stack.add(Route.AlbumRoute(it.key)) }
                                    Tab.Artists -> PeopleList(
                                        people, { people = it },
                                        when (people) {
                                            PeopleView.ARTISTS -> library.artists
                                            PeopleView.COMPOSERS -> library.composers
                                            PeopleView.GENRES -> library.genres
                                        },
                                    ) {
                                        stack.add(
                                            when (people) {
                                                PeopleView.ARTISTS -> Route.ArtistRoute(it.name)
                                                PeopleView.COMPOSERS -> Route.ComposerRoute(it.name)
                                                PeopleView.GENRES -> Route.GenreRoute(it.name)
                                            },
                                        )
                                    }
                                    Tab.Songs -> TracksList(songs, playing, player, songSort) { songSort = it; libraryPrefs.edit().putString("songSort", it.id).apply() }
                                    Tab.Playlists -> PlaylistsList(playlists, byUri, history, { stack.add(Route.SmartRoute(it.id)) }, { stack.add(Route.PlaylistRoute(it.id)) }, onImport = { importM3u.launch(arrayOf("*/*")) }) { name ->
                                        stack.add(Route.PlaylistRoute(app.playlists.create(name)))
                                    }
                                    Tab.Folders -> FolderBrowser(library.folderTree, null, { stack.add(Route.FolderRoute(it)) }, playing, player)
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
    }
    }
}

@Composable
private fun MiniPlayer(
    haze: HazeState,
    player: PlayerUi,
    modifier: Modifier = Modifier,
    restorationOn: Boolean,
    onToggleRestoration: () -> Unit,
    onOpenRestoration: () -> Unit,
    onOpen: () -> Unit,
) {
    // A floating glass panel; tapping it opens Now playing.
    val panel = modifier.padding(horizontal = 12.dp, vertical = 4.dp)
    val content: @Composable () -> Unit = {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(player.artPath, Modifier.size(44.dp), corner = 6.dp, size = 44.dp)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(player.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(player.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
                // Tap: Restoration Engine on/off; hold 1 s: its settings.
                RestorationEngineButton(
                    ImageVector.vectorResource(R.drawable.ic_restoration_engine), restorationOn,
                    onToggle = onToggleRestoration, onOpen = onOpenRestoration,
                )
                IconButton(onClick = { player.togglePlay() }) {
                    Icon(if (player.isPlaying) PlayerIcons.Pause else PlayerIcons.Play, "Play/pause")
                }
                IconButton(onClick = { player.next() }) { Icon(PlayerIcons.Next, "Next") }
            }
            val d = player.durationMs.coerceAtLeast(1)
            LinearProgressIndicator(
                progress = { (player.positionMs.toFloat() / d).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 6.dp).height(2.dp),
            )
        }
    }
    if (GlassTrial.prismal) PrismalPanel(onOpen, panel, content)
    else if (GlassTrial.haze) HazePanel(haze, onOpen, panel, content)
    else GlassSurface(onClick = onOpen, modifier = panel, shape = RoundedCornerShape(22.dp), glass = AppGlass.panel, content = content)
}

@Composable
private fun ErrorBanner(text: String, onDismiss: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
            SelectionContainer(Modifier.weight(1f)) {
                Text(
                    "Playback error\n$text", color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Dismiss") }
        }
    }
}
