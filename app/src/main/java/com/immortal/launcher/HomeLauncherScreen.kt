/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import android.app.Activity
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.CollectionInfo
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.ui.input.key.key
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResumeAfterFirstComposition
import com.immortal.launcher.ui.components.launchSafely
import com.immortal.launcher.ui.theme.LocalAdvancedSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import org.json.JSONObject

private const val HOME_APP_WIDGET_HOST_ID = 0x4611
@Composable
internal fun LauncherScreen(
    widgetLibraryRequest: Int,
    appsSearchOpenRequest: Int,
    musicOpenRequest: Int,
    controlCenterOpenRequest: Int,
    onOpenMusic: () -> Unit,
    /** Read only where needed (header, tab host, dock), so a switch does not recompose this whole screen. */
    selectedTab: () -> ApprovedLauncherTab,
    onSelectTab: (ApprovedLauncherTab) -> Unit,
    onLaunch: (ComponentName) -> Unit,
    onOpenStore: () -> Unit,
    onOpenHelp: () -> Unit,
    onStartScreensaver: () -> Unit,
    onExitHome: () -> Unit,
    onUninstall: (String) -> Unit,
) {
  val context = androidx.compose.ui.platform.LocalContext.current

  // The app/provider inventory refreshes from a REAL change signal, never a blanket resume bump:
  // ApprovedHomeInventory.register installs a package-change receiver (ADDED/REMOVED/CHANGED/REPLACED,
  // covering install/uninstall/enable/disable) that bumps `revision`, which re-runs the producer
  // below. That is all the apps grid needs. (A previous unconditional `appsRefreshKey++` on every
  // ON_RESUME was read as a key at the TOP of this composable, so it re-executed the ENTIRE screen —
  // header/greeting/dock relayout — on every resume even when nothing changed. Removed.)
  val inventoryRevision by ApprovedHomeInventory.revision.collectAsState()
  DisposableEffect(context) {
    ApprovedHomeInventory.register(context)
    onDispose {}
  }
  val installedApps by produceState(initialValue = ApprovedHomeInventory.apps.peek().orEmpty(), inventoryRevision) {
    value = withContext(Dispatchers.IO) {
      ApprovedHomeInventory.apps.load { loadApps(context.applicationContext) }
    }
  }

  var editMode by remember { mutableStateOf(false) }
  // Customize ends when the screen goes off or the screensaver starts: it used to survive the night, so the
  // morning Home opened in edit mode (found 2026-12-04). Not on every stop — adding an app widget visits the
  // system's bind/configure screens mid-placement.
  val editContext = LocalContext.current
  DisposableEffect(editContext) {
    val receiver = object : android.content.BroadcastReceiver() {
      override fun onReceive(context: android.content.Context, intent: android.content.Intent) { editMode = false }
    }
    val filter = android.content.IntentFilter().apply {
      addAction(android.content.Intent.ACTION_SCREEN_OFF)
      addAction(android.content.Intent.ACTION_DREAMING_STARTED)
    }
    runCatching { editContext.registerReceiver(receiver, filter) }
        .onFailure { android.util.Log.w("ImmortalHome", "Customize screen-off receiver not registered", it) }
    onDispose { runCatching { editContext.unregisterReceiver(receiver) } }
  }
  var showLibrary by rememberSaveable { mutableStateOf(false) }
  val addFlow = remember { HomeAddFlowState() }
  LaunchedEffect(editMode) { if (!editMode) addFlow.reset() }
  LaunchedEffect(addFlow.ring) { if (addFlow.ring != null) { delay(ADD_RING_MS); addFlow.ring = null } }
  val musicLayoutState = rememberSaveable { mutableStateOf<MusicPlayerLayout?>(null) }
  // Written here; composition reads go through homeMusicLayout and MusicFullScreenSlot only, so opening
  // full-screen Music recomposes nothing of Home (see HomeMusicCover).
  var musicLayout by musicLayoutState
  var musicCovered by remember { mutableStateOf(false) }
  // Home's tab pages come back a frame before its chrome when Music closes (HomeMusicCover.closePlan).
  var musicTabsCovered by remember { mutableStateOf(false) }
  LaunchedEffect(musicLayoutState) {
    snapshotFlow { musicLayoutState.value == MusicPlayerLayout.FULL }.collectLatest { full ->
      if (full) { delay(HomeMusicCover.SETTLE_MS); musicCovered = true; musicTabsCovered = true }
      else { musicCovered = false; musicTabsCovered = false }
    }
  }
  val homeMusicLayout by remember { derivedStateOf { HomeMusicCover.homeLayout(musicLayoutState.value, musicCovered) } }
  val homeTabsMusicLayout by remember { derivedStateOf { HomeMusicCover.homeLayout(musicLayoutState.value, musicTabsCovered) } }
  // Leaving full-screen Music runs over three frames (HomeMusicCover.closePlan). Read in layer blocks only.
  val homeShownOverMusic = remember { mutableStateOf(false) }
  var musicClosing by remember { mutableStateOf(false) }
  val musicCloseScope = rememberCoroutineScope()
  val closeMusic: (onRemoved: () -> Unit) -> Unit = { onRemoved ->
    if (!musicClosing) {
      val plan = HomeMusicCover.closePlan(musicLayoutState.value, musicCovered)
      if (plan.size == 1) { musicLayout = null; onRemoved() } else {
        musicClosing = true
        musicCloseScope.launch {
          try {
            for (step in plan) withFrameNanos {
              when (step) {
                MusicCloseStep.UNCOVER_TABS -> musicTabsCovered = false
                MusicCloseStep.UNCOVER_HOME -> musicCovered = false
                MusicCloseStep.SETTLE -> Unit
                MusicCloseStep.SHOW_HOME -> homeShownOverMusic.value = true
                MusicCloseStep.REMOVE_MUSIC -> { musicLayout = null; onRemoved() }
              }
            }
          } finally {
            musicClosing = false
            homeShownOverMusic.value = false
          }
        }
      }
    }
  }
  // Set by Home's Now playing chip: the player resumes the paused song once it is on screen.
  var musicResume by remember { mutableStateOf(false) }
  // Control Center in-window layer state (read in layer blocks only, like the Music cover). `ccShown` is the
  // layer being composed; `ccHomeRevealed` is the closing alpha-flip frame (Home back to 1 while CC still
  // composed, then CC removed next frame). `ccClosing` guards against re-entrant closes.
  val ccShown = remember { mutableStateOf(false) }
  val ccHomeRevealed = remember { mutableStateOf(false) }
  var ccClosing by remember { mutableStateOf(false) }
  // Shows Control Center as the in-window layer. The single open path for every in-Home CC entry point
  // (Home-tab tile via controlCenterOpenRequest, header button, HA widget, Apps-tab tile) when the flag is on.
  val openControlCenterLayer: () -> Unit = {
    ccHomeRevealed.value = false
    ccClosing = false
    ccShown.value = true
    musicLayout = null
    editMode = false
    showLibrary = false
  }
  val ccCloseScope = rememberCoroutineScope()
  val closeControlCenter: () -> Unit = {
    if (ccShown.value && !ccClosing) {
      ccClosing = true
      ccCloseScope.launch {
        try {
          for (step in HomeOverlayCover.closePlan()) withFrameNanos {
            when (step) {
              OverlayCloseStep.SHOW_HOME -> ccHomeRevealed.value = true
              OverlayCloseStep.REMOVE_OVERLAY -> { ccShown.value = false; ccHomeRevealed.value = false }
              OverlayCloseStep.UNCOVER_HOME, OverlayCloseStep.SETTLE -> Unit
            }
          }
        } finally {
          ccClosing = false
        }
      }
    }
  }
  // Screensaver on-demand preview as an in-window layer (flag on; daytime path only — overnight sleep and the
  // night clock stay on the Activity, see startScreensaver below). Same alpha-flip return as CC; the host work
  // (keep-screen-on, brightness, screen/power, sleep session, tap-to-exit) lives in ScreensaverOverlay.
  val ssShown = remember { mutableStateOf(false) }
  val ssHomeRevealed = remember { mutableStateOf(false) }
  var ssClosing by remember { mutableStateOf(false) }
  val openScreensaverLayer: () -> Unit = {
    ssHomeRevealed.value = false
    ssClosing = false
    ssShown.value = true
    musicLayout = null
    editMode = false
    showLibrary = false
    // One full cover at a time: showing the screensaver removes any CC layer.
    ccShown.value = false
    ccHomeRevealed.value = false
  }
  val ssCloseScope = rememberCoroutineScope()
  val closeScreensaver: () -> Unit = {
    if (ssShown.value && !ssClosing) {
      ssClosing = true
      ssCloseScope.launch {
        try {
          for (step in HomeOverlayCover.closePlan()) withFrameNanos {
            when (step) {
              OverlayCloseStep.SHOW_HOME -> ssHomeRevealed.value = true
              OverlayCloseStep.REMOVE_OVERLAY -> { ssShown.value = false; ssHomeRevealed.value = false }
              OverlayCloseStep.UNCOVER_HOME, OverlayCloseStep.SETTLE -> Unit
            }
          }
        } finally {
          ssClosing = false
        }
      }
    }
  }
  // The Screensaver tile/header button: in-window overlay when the flag is on AND the frame would be the plain
  // daytime photo preview; overnight sleep and the night clock keep the Activity (its window-sleep / dimming).
  val startScreensaver: () -> Unit = {
    val cfg = ScreensaverConfig.load(context)
    val daytime = OvernightFrame.of(SleepScheduler.isOvernightNow(context),
        cfg.overnightNightClock, cfg.nightClockTone) == OvernightFrame.DAY
    if (BuildConfig.PORTAL_INWINDOW_SURFACES && daytime) openScreensaverLayer() else onStartScreensaver()
  }
  LaunchedEffect(musicOpenRequest) {
    if (musicOpenRequest > 0) {
      musicLayout = MusicPlayerLayout.FULL
      editMode = false
      showLibrary = false
      // Opening Music replaces any Control Center / screensaver layer (newest full-cover wins).
      ccShown.value = false
      ccHomeRevealed.value = false
      ssShown.value = false
      ssHomeRevealed.value = false
    }
  }
  // Control Center as an in-window layer (flag PORTAL_INWINDOW_SURFACES; see ControlCenterOverlay). Mirrors
  // the Music cover: CC composes over a zero-alpha, hidden-but-alive Home, so Back returns to Home as an
  // alpha flip, not a surface teardown + re-render. Read in layer blocks only.
  LaunchedEffect(controlCenterOpenRequest) {
    if (controlCenterOpenRequest > 0) openControlCenterLayer()
  }
  LaunchedEffect(widgetLibraryRequest) {
    if (widgetLibraryRequest > 0) showLibrary = true
  }
  var showSearch by remember { mutableStateOf(false) }
  var appsSearchRequest by remember { mutableStateOf(0) }
  val appsSearchHandoff = remember { AppsSearchHandoff() }
  var toolsLibraryRequest by rememberSaveable { mutableStateOf(0) }
  var pendingSetting by remember { mutableStateOf<ApprovedSettingsSearchResult?>(null) }
  var searchApplyError by remember { mutableStateOf<String?>(null) }
  var showPair by remember { mutableStateOf(false) }
  var showSleep by remember { mutableStateOf(false) }
  var appMenu by remember { mutableStateOf<AppEntry?>(null) }
  var search by remember { mutableStateOf("") }
  val editLifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(editMode) {
    if (!editMode) return@LaunchedEffect
    HomeEditSession.touched(android.os.SystemClock.uptimeMillis())
    val frames = HomeEditSession.framesShown.value
    launch { HomeEditSession.framesShown.first { it != frames }; editMode = false }
    while (true) {
      val inFront = editLifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
      delay(HomeEditSession.nextCheckMs(android.os.SystemClock.uptimeMillis(), inFront) ?: break)
    }
    // A dialog left open goes too: over Home it would keep the photo frame from opening. The picker, Move and Remove
    // close with Customize itself.
    showLibrary = false; showSearch = false; showPair = false; showSleep = false
    appMenu = null; pendingSetting = null; searchApplyError = null
    editMode = false
  }
  // The dialog flags are read only in effects, taps and the two scopes below: read at the top of this screen, each
  // opening recomposed all of Home behind the dialog (found 2026-12-05).
  // A closed search starts empty next time; it reopened showing the last query's filtered results (2026-12-05).
  LaunchedEffect(Unit) { snapshotFlow { showSearch }.collect { open -> if (!open) search = "" } }
  // Prefs-backed chrome values. Each is held as scoped state (read only by the header/greeting/music
  // chrome, not at the top of this composable), and re-read on resume below. mutableStateOf's default
  // structural-equality policy makes an unchanged re-read a no-op write, so a resume where nothing
  // changed recomposes nothing; a real edit (made in the Settings Activity / remotely) recomposes
  // only its scoped readers. `use24` lives here too so one resume block refreshes all of them.
  var settings by remember { mutableStateOf(ImmortalSettings.load(context)) }
  var welcome by remember { mutableStateOf(WelcomeConfig.load(context)) }
  var room by remember { mutableStateOf(FleetConfig.name(context)) }
  // A wall Portal sits on Home for days: a rename from the phone or fleet shows now, not on the next resume.
  DisposableEffect(Unit) {
    val stop = FleetConfig.observeName(context) { room = FleetConfig.name(context) }
    onDispose { stop() }
  }
  var use24 by remember { mutableStateOf(ImmortalSettings.use24HourClock(context)) }
  var assignments by remember { mutableStateOf(UserLayout.load(context)) }
  var order by remember { mutableStateOf(UserLayout.loadOrder(context)) }
  fun saveAssignments(updated: Map<String, String>): Boolean {
    val saved = UserLayout.saveAssignmentsFromSnapshot(context, assignments, updated)
    assignments = UserLayout.load(context)
    if (!saved) Toast.makeText(context,
        "Folders changed on another screen. Review the layout and try again.", Toast.LENGTH_LONG).show()
    return saved
  }
  fun saveAppOrder(updated: List<String>): Boolean {
    val saved = UserLayout.saveOrderFromSnapshot(context, order, updated)
    order = UserLayout.loadOrder(context)
    if (!saved) Toast.makeText(context,
        "Favorites changed on another screen. Review the layout and try again.", Toast.LENGTH_LONG).show()
    return saved
  }
  // A switch's accessibility changes (dock "selected", the page in the tree) land on one later frame.
  val spokenTab = rememberHomeSpokenTab(selectedTab)
  // Per switch (and once at first composition, as a keyed LaunchedEffect), without reading the tab here.
  LaunchedEffect(Unit) { snapshotFlow { selectedTab() }.collect { tab ->
    showSearch = false
    showSleep = false
    showPair = false
    appMenu = null
    if (tab != ApprovedLauncherTab.HOME) {
      editMode = false
      showLibrary = false
    }
    assignments = UserLayout.load(context)
    order = UserLayout.loadOrder(context)
  } }
  // First composition already read these in the `remember` inits above (and the tab snapshotFlow
  // seeds assignments/order on its first emission); only later resumes need the catch-up re-read for
  // edits made in the Settings Activity / another process while we were stopped. Every write here is
  // a structural-equality no-op when the value is unchanged, so a resume with no edits recomposes
  // nothing of the heavy tree.
  OnResumeAfterFirstComposition {
    assignments = UserLayout.load(context)
    order = UserLayout.loadOrder(context)
    settings = ImmortalSettings.load(context)
    welcome = WelcomeConfig.load(context)
    room = FleetConfig.name(context)
    use24 = ImmortalSettings.use24HourClock(context)
  }
  val orderedApps = remember(installedApps, order) {
    UserLayout.applyOrder(installedApps, order) { it.component.flattenToString() }
  }
  val favorites = remember(orderedApps, order) {
    if (order.isNotEmpty()) orderedApps.take(6) else {
      val curated = HomePresentation.defaultFavoritePackages
          .mapNotNull { choices -> orderedApps.firstOrNull { it.component.packageName in choices } }
      (curated + orderedApps).distinctBy { it.component }.take(6)
    }
  }
  var homeWidgets by remember {
    HomeWidgetStore.migrateDashboardCards(context)
    HomeWidgetStore.dropHomeAssistantWidgetOnce(context)
    mutableStateOf(HomeWidgetStore.load(context))
  }
  // The remember init and the DisposableEffect below both read widgets at first composition; the
  // in-process observe() can't see another process's edits, so later resumes still re-read.
  OnResumeAfterFirstComposition { homeWidgets = HomeWidgetStore.load(context) }
  DisposableEffect(context) {
    val stop = HomeWidgetStore.observe(context) { homeWidgets = HomeWidgetStore.load(context) }
    // Read after subscribing so a restore between composition and this effect is visible.
    homeWidgets = HomeWidgetStore.load(context)
    onDispose { stop() }
  }
  val saveWidgets: HomeWidgetChange = { expected, updated ->
    val saved = HomeWidgetStore.replaceIfUnchanged(context, expected, updated)
    homeWidgets = HomeWidgetStore.load(context)
    if (!saved) Toast.makeText(context,
        "Widgets changed on another screen. Review the layout and try again.", Toast.LENGTH_LONG).show()
    saved
  }
  val host = remember { AppWidgetHost(context, HOME_APP_WIDGET_HOST_ID) }
  val manager = remember { AppWidgetManager.getInstance(context) }
  var pending by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = PendingWidgetAdd.Saver) {
    mutableStateOf<PendingWidgetAdd?>(null)
  }
  val completeAdd: () -> Unit = {
    pending?.let { addition ->
      (manager.getAppWidgetInfo(addition.appWidgetId)?.provider
          ?: android.content.ComponentName.unflattenFromString(addition.provider))?.let { component ->
        val widget = HomeWidgetStore.HomeWidget(
            appWidgetId = addition.appWidgetId,
            providerPackage = component.packageName, providerClass = component.className,
            spanX = addition.spanX, spanY = addition.spanY)
        val slot = addition.slot
        val span = addition.span
        if (slot != null && span != null && addIntoSlot(context, widget, slot, span)) addFlow.added(widget.key)
        else {
          // The slot was taken meanwhile: keep the bound widget, auto-placed.
          homeWidgets = HomeWidgetStore.add(context, widget)
          addFlow.added(widget.key)
        }
        homeWidgets = HomeWidgetStore.load(context)
      }
    }
    pending = null
    showLibrary = false
  }
  val cancelAdd: () -> Unit = {
    pending?.let { runCatching { host.deleteAppWidgetId(it.appWidgetId) } }
    pending = null
  }
  val configureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
    if (it.resultCode == Activity.RESULT_OK) completeAdd() else cancelAdd()
  }
  val configureOrAdd: () -> Unit = {
    val addition = pending
    val component = addition?.let { manager.getAppWidgetInfo(it.appWidgetId)?.configure }
    if (addition != null && component != null) {
      runCatching { configureLauncher.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
          .setComponent(component).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, addition.appWidgetId)) }
          .onFailure { cancelAdd() }
    } else completeAdd()
  }
  val bindLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
    if (it.resultCode == Activity.RESULT_OK) configureOrAdd() else cancelAdd()
  }
  val providers by produceState<List<WidgetProviderEntry>?>(
      initialValue = ApprovedHomeInventory.providers.peek(), inventoryRevision, showLibrary,
      addFlow.pickerSlot != null) {
    if (showLibrary || addFlow.pickerSlot != null) {
      value = ApprovedHomeInventory.providers.peek()
      value = withContext(Dispatchers.IO) {
        ApprovedHomeInventory.providers.load {
          loadWidgetProviders(context.applicationContext, 128.dp).filter { it.info != null }
        }
      }
    }
  }
  // Home Assistant may ask for a room picture only over a Home nobody is using. Anything new that opens here belongs in
  // this list (RoomLookStoreTest). The photo preview drawn on Home (ssShown, not the system screensaver) counts as free, whichever tab lies under it.
  RoomLookHomeReport {
    (ssShown.value || selectedTab() == ApprovedLauncherTab.HOME) && !editMode && !showLibrary && !ccShown.value &&
        musicLayoutState.value == null && addFlow.pickerSlot == null && addFlow.draft == null && pending == null &&
        !showSearch && pendingSetting == null && !showPair && !showSleep && appMenu == null
  }
  val connected by rememberHomeConnected()
  // Always enabled: the launcher root consumes Back (Android 10 would finish it and show Meta's home).
  // Overlays composed below (widget picker, dialogs) register later and still close first.
  BackHandler(enabled = true) {
    when (HomeBackPolicy.resolve(
        musicOpen = musicLayout != null,
        onHomeTab = selectedTab() == ApprovedLauncherTab.HOME,
        hasDraft = addFlow.draft != null,
        editMode = editMode,
    )) {
      HomeBackAction.CLOSE_MUSIC -> closeMusic {}
      HomeBackAction.GO_HOME_TAB -> onSelectTab(ApprovedLauncherTab.HOME)
      HomeBackAction.CLEAR_DRAFT -> addFlow.draft = null
      HomeBackAction.EXIT_EDIT -> editMode = false
      HomeBackAction.CONSUME -> Unit
    }
  }
  // Home's Now Playing card hosts the YouTube player once the Music screen closes (no pause).
  val musicCard = rememberMusicHomeCardShown(
      musicOpen = HomeMusicCover.cardSeesMusicOpen(homeMusicLayout, musicClosing), customizing = editMode)
  val toastInsets = rememberMusicToastInsets(musicCard)
  HomeRecomposeScope {
    MusicHomeDialogCover(showLibrary || addFlow.pickerSlot != null || addFlow.draft != null || showPair || showSleep ||
        showSearch || pendingSetting != null || appMenu != null)
  }
  MusicVideoScreenHold()
  CompositionLocalProvider(
      com.immortal.launcher.ui.theme.LocalApprovedPalette provides
          if (com.immortal.launcher.ui.theme.LocalApprovedPalette.current.dark) ApprovedHomeTabPalette
          else com.immortal.launcher.ui.theme.ApprovedLightPalette,
      // In-Home CC entry points (header button, HA widget) read this to open the in-window layer; null
      // (flag off, or composed outside Home) makes them fall back to startActivity(ControlCenterActivity).
      LocalOpenControlCenter provides (if (BuildConfig.PORTAL_INWINDOW_SURFACES) openControlCenterLayer else null),
      LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily.Default)) {
    // Full-screen Music is opaque: Home stays composed beneath it but isn't drawn, so every Music
    // frame (open, countdown, spinner) composites one layer instead of three (Portal Mini GPU).
    // A zero-alpha layer is skipped by the renderer yet keeps its recorded display list, so hiding and
    // showing Home is a layer property: it recomposes nothing and re-records nothing.
    // One alpha for all of Home's layers, driven by whether ANY full-cover overlay is on top: Music (its
    // own choreography is unchanged — the hidden/shown decision still comes from HomeMusicCover) or the
    // Control Center in-window layer. Hiding/showing Home is a layer property: it recomposes and re-records
    // nothing (HomeOverlayCover).
    val homeHidden = remember {
      Modifier.graphicsLayer {
        val musicHidesHome = HomeMusicCover.homeAlpha(musicLayoutState.value, homeShownOverMusic.value) == 0f
        val covered = HomeOverlayCover.covers(ccShown.value, ccHomeRevealed.value) ||
            HomeOverlayCover.covers(ssShown.value, ssHomeRevealed.value)
        alpha = if (musicHidesHome || covered) 0f else 1f
      }
    }
    Box(Modifier.fillMaxSize()) {
      // A single cached display list for the static/minute-updated wallpaper.
      Box(Modifier.matchParentSize().then(homeHidden)) { ApprovedHomeBackground() }
      // Who's there?: the recognised person's warm tint, over the wallpaper and under the chrome.
      // Only the coarse "whose Home" snapshot is read here, so indicator/camera states never recompose Home.
      val whosThereHome by WhosThere.homeView.collectAsState()
      if (whosThereHome.personal) WhosThereTint(Modifier.matchParentSize().then(homeHidden))
      Column(Modifier.fillMaxSize().then(homeHidden)) {
        // Launcher chrome trimmed 108 → 92dp; the 68dp header buttons keep a 12dp margin (Home v2 space).
        val hey by produceState<String?>(null, installedApps) { value = withContext(Dispatchers.IO) { heyPackage(context) } }
        // Without Millennium the header mic opens Jarvis's floating card (through JarvisHandoff), when installed.
        val jarvisMic by produceState(false, installedApps, hey) {
          value = hey == null && withContext(Dispatchers.IO) { jarvisInstalled(context) }
        }
        // Its own recompose scope: Customize comes and goes with the Home tab, which re-runs the header only.
        HomeRecomposeScope {
        val showCustomize = selectedTab() == ApprovedLauncherTab.HOME && homeMusicLayout == null
        val homeControl = rememberHomeControlShown()
        // Optional header pieces drop at narrow widths so the round buttons never squish.
        val header = HomeHeaderBudget.plan(LocalConfiguration.current.screenWidthDp, HomeHeaderItems(
            musicChip = homeMusicLayout == null, miniPlayer = settings.showMiniPlayer, mic = hey != null || jarvisMic,
            customize = showCustomize, homeControl = homeControl))
        val openSettings: () -> Unit = {
          runCatching {
            FramePerformanceCapture.launchSettings(context,
                Intent(context, ImmortalSettingsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
          }
        }
        if (header.compact) {
          // Compact tier (the Mini upright): 56 dp buttons; phone, sleep and theme live in "⋯".
          val b = HomeHeaderBudget.COMPACT_BUTTON.dp
          Row(Modifier.fillMaxWidth().height(HomeHeaderBudget.COMPACT_HEIGHT.dp).padding(horizontal = HomeHeaderBudget.EDGE.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(HomeHeaderBudget.COMPACT_GAP.dp)) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HomeHeaderBudget.COMPACT_GAP.dp)) {
              ApprovedHeaderButton("screensaver", "Start screensaver", size = b, onClick = startScreensaver)
              if (header.musicChip) MusicV3HomeChip { musicResume = true; onOpenMusic() }
            }
            if (header.wifi) HomeNetworkGlyph(connected)
            if (showCustomize)
              ApprovedHeaderButton(if (editMode) "check" else "edit", if (editMode) "Done" else "Customize",
                  lit = editMode, size = b) { editMode = !editMode }
            HomeHeaderOverflowButton(size = b,
                status = when (connected) { true -> "Connected"; false -> "Offline"; else -> "Connecting" },
                onRemote = { showPair = true },
                onSleep = { showSleep = true })
            hey?.let { pkg ->
              Box(Modifier.size(b).clip(CircleShape).background(ApprovedHomePalette.Chrome).approvedOutline(CircleShape)
                  .semantics { contentDescription = "Voice assistant" }
                  .tvFocusable(CircleShape, onLongClick = { openHeyPicker(context, pkg) }) { fireHey(context, pkg) },
                  contentAlignment = Alignment.Center) { MicGlyph(ApprovedHomePalette.Text) }
            }
            if (jarvisMic) JarvisHeaderButton(b) { triggerJarvis(context) }
            ApprovedHeaderButton("music", "Open music player", lit = rememberMusicV3Loaded(), size = b, onClick = onOpenMusic)
            if (homeControl) HomeControlHeaderButton(size = b)
            ApprovedHeaderButton("search", "Search apps and settings", size = b) {
              if (selectedTab() == ApprovedLauncherTab.APPS) appsSearchRequest++ else showSearch = true
            }
            ApprovedHeaderButton("settings", "Settings", size = b, onClick = openSettings)
          }
        } else {
          // The turned Mini (740 dp tall) gives the widgets 12 dp more; LARGE keeps 92 dp.
          Row(Modifier.fillMaxWidth().height(if (currentLayoutClass().compactLandscape) HomeHeaderBudget.COMPACT_HEIGHT.dp else 92.dp)
              .padding(horizontal = HomeHeaderBudget.EDGE.dp),
              verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(HomeHeaderBudget.GAP.dp)) {
            // The leading group owns all the free width, so the trailing buttons always end on the
            // 24 dp edge on every tab. (A fill=false weight beside a weighted Spacer split the free
            // width and left the unused half after Settings: 8 px short on Home, ~100–190 px on
            // Apps and Tools, where Customize is absent.)
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HomeHeaderBudget.GAP.dp)) {
              if (header.wordmark || header.room) {
                Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                  if (header.wordmark) HearthpaneWordmark(ApprovedHomePalette.Text)
                  if (header.wordmark && header.room)
                    Box(Modifier.padding(horizontal = 12.dp).width(1.dp).height(40.dp).background(ApprovedHomePalette.Border))
                  if (header.room) Text(room, color = ApprovedHomePalette.Secondary, fontSize = 22.sp, maxLines = 1,
                      overflow = TextOverflow.Ellipsis)
                }
              }
              ApprovedHeaderButton("screensaver", "Start screensaver", onClick = startScreensaver)
              if (header.musicChip) MusicV3HomeChip { musicResume = true; onOpenMusic() }
            }
            HomeNetworkGlyph(connected)
            if (header.connectedLabel)
              Text(when (connected) { true -> "Connected"; false -> "Offline"; else -> "Connecting" }, color = ApprovedHomePalette.Secondary, fontSize = 20.sp)
            if (showCustomize)
              ApprovedHomeTextButton(if (editMode) "Done" else "Customize") { editMode = !editMode }
            ApprovedHeaderButton("remote", "Connect your phone") { showPair = true }
            ApprovedHeaderButton("sleep", "Sleep screen") { showSleep = true }
            ApprovedThemeButton()
            hey?.let { pkg ->
              Box(Modifier.size(68.dp).clip(CircleShape).background(ApprovedHomePalette.Chrome).approvedOutline(CircleShape)
                  .semantics { contentDescription = "Voice assistant" }
                  .tvFocusable(CircleShape, onLongClick = { openHeyPicker(context, pkg) }) { fireHey(context, pkg) },
                  contentAlignment = Alignment.Center) { MicGlyph(ApprovedHomePalette.Text) }
            }
            if (jarvisMic) JarvisHeaderButton(68.dp) { triggerJarvis(context) }
            ApprovedHeaderButton("music", "Open music player", lit = rememberMusicV3Loaded(), onClick = onOpenMusic)
            if (header.miniPlayer) ApprovedHomeHeaderPlayer(Modifier.width(HomeHeaderBudget.MINI_PLAYER.dp), onOpenMusic)
            if (homeControl) HomeControlHeaderButton()
            ApprovedHeaderButton("search", "Search apps and settings") {
              if (selectedTab() == ApprovedLauncherTab.APPS) appsSearchRequest++ else showSearch = true
            }
            ApprovedHeaderButton("settings", "Settings") {
              runCatching {
                FramePerformanceCapture.launchSettings(context,
                    Intent(context, ImmortalSettingsActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
              }
            }
          }
        }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        ApprovedHomeTabs(selectedTab, Modifier.fillMaxSize().padding(
            bottom = if (homeTabsMusicLayout == MusicPlayerLayout.COMPACT) 210.dp else 0.dp),
            contentActive = homeTabsMusicLayout == null || homeTabsMusicLayout == MusicPlayerLayout.COMPACT,
            prefetch = LauncherTabPrefetch.HOME_TABS, spoken = spokenTab,
            wakeFrames = HOME_TAB_WAKE_FRAMES) { tab ->
          when (tab) {
          ApprovedLauncherTab.HOME -> {
          ApprovedHomeWidgetListening(host, enabled = homeWidgets.any { it.isAppWidget })
          // Who's there? may only open the camera while this Home page is really in front.
          WhosThereHomeVisibility(LocalApprovedLauncherPageActive.current && homeTabsMusicLayout != MusicPlayerLayout.FULL && !editMode)
          var whoSheet by remember { mutableStateOf(false) }
          val personal = whosThereHome.personal && !editMode
          val greetWelcome = remember(welcome, whosThereHome) {
            if (whosThereHome.names.isEmpty()) welcome else welcome.copy(userName = whosThereHome.names.joinToString(" & "))
          }
          // Shared notes (Share to Portal): first free page-1 slot, else the greeting-row strip.
          val shareHome = rememberShareHomeState()
          val notePlacement = homeNotePlacement(shareHome.note != null,
              freeSlotOnFirstPage = remember(homeWidgets) { HomeSlots.emptySlots(homeWidgets, 0).isNotEmpty() },
              customizing = editMode)
          Box(Modifier.fillMaxSize()) {
          androidx.compose.runtime.CompositionLocalProvider(
              LocalHomeNote provides (shareHome.takeIf { notePlacement == HomeNotePlacement.SLOT })) {
          Column(Modifier.fillMaxSize().padding(horizontal = LauncherEdge).padding(top = 6.dp)) {
            val homeLayout = currentLayoutClass()
            if (homeLayout.compactPortrait) {
              // Upright Mini: greeting above the clock, the briefing card on its own row.
              Box(Modifier.fillMaxWidth()) {
                ApprovedHomeGreeting(greetWelcome, use24, compact = connected == false, layout = homeLayout)
                WhosThereIndicatorChip(use24, { whoSheet = true }, Modifier.align(Alignment.TopEnd))
              }
              BriefingHomeCard(Modifier.padding(top = 10.dp))
              TomorrowHomeCard(Modifier.padding(top = 10.dp))
            } else {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                  ApprovedHomeGreeting(greetWelcome, use24, compact = connected == false, layout = homeLayout)
                }
                WhosThereIndicatorChip(use24, { whoSheet = true }, Modifier.padding(start = 24.dp), fixedSlot = true)
                BriefingHomeCard(Modifier.padding(start = 24.dp))
                TomorrowHomeCard(Modifier.padding(start = 24.dp))
              }
            }
            if (notePlacement == HomeNotePlacement.STRIP) HomeNoteStrip(shareHome, Modifier.fillMaxWidth().padding(top = 8.dp))
            SettingsSyncHomeCard(Modifier.padding(top = 8.dp))
            RoomLookHomeLine(Modifier.padding(top = 8.dp))
            // "For you right now" (Jarvis personalization slice 2): only once a habit has formed, never in Customize.
            if (!editMode) HomeForYouRow(orderedApps, onLaunch, onOpenMusic,
                Modifier.padding(top = if (homeLayout.compactLandscape) 8.dp else 16.dp))
            Spacer(Modifier.height(if (homeLayout.compactLandscape) 8.dp else 16.dp))
            if (connected == false) {
              val dark = com.immortal.launcher.ui.theme.LocalApprovedPalette.current.dark
              Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                  .background(if (dark) Color(0xFF463E2C) else Color(0xFFF6EACF))
                  .padding(horizontal = 23.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Offline. Saved photos remain available.",
                    color = if (dark) Color(0xFFF0D9AA) else Color(0xFF705215), fontSize = 22.sp,
                    modifier = Modifier.weight(1f))
                ApprovedHomeTextButton("Connection help") { context.openApprovedHomeSettings("system") }
              }
              Spacer(Modifier.height(24.dp))
            }
            // The shared widgets stay composed under a personal Home (just not drawn), so returning to
            // the shared Home is a redraw, not a rebuild of every widget.
            val personalNow = rememberUpdatedState(personal)
            Box(Modifier.weight(1f).fillMaxWidth()) {
              CompositionLocalProvider(LocalHomeAddFlow provides addFlow) {
                ApprovedHomePagedWidgets(homeWidgets, editMode, connected == false, host, manager, saveWidgets,
                    onEnterEdit = { editMode = true },
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (personalNow.value) 0f else 1f })
              }
              if (personal) WhosTherePersonalHome(use24, homeLayout.compactPortrait, { whoSheet = true }, Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(6.dp))
            // Slimmer favorites strip (approved Home v2, change 7): 88 → 72dp, icons 56 → 46dp.
            Row(Modifier.fillMaxWidth().height(favoriteTileHeight(homeLayout))
                .semantics { collectionInfo = CollectionInfo(1, favorites.size) },
                horizontalArrangement = Arrangement.spacedBy(if (homeLayout.compactPortrait) 10.dp else 16.dp)) {
              favorites.forEach { app ->
                ApprovedFavoriteTile(app, Modifier.weight(1f), { onLaunch(app.component) }, { appMenu = app },
                    layout = homeLayout)
              }
              repeat(6 - favorites.size) { Spacer(Modifier.weight(1f)) }
            }
          }
          }
          // Household overlays: share toasts / chime bubble and the routine "closed" toast.
          // Bottom toasts centre beside the (draggable) Now Playing card so they never overlap the player.
          val toastSides = Modifier.padding(start = toastInsets.start, end = toastInsets.end, bottom = toastInsets.bottom)
          ShareHomeToasts(shareHome, Modifier.align(Alignment.BottomCenter).then(toastSides).padding(bottom = 96.dp))
          HomeNoteSheet(shareHome, notePlacement, whosThereHome)
          HomeNoteChimeBubble(Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = LauncherEdge))
          RoutineHomeToast(Modifier.align(Alignment.BottomCenter).then(toastSides).padding(bottom = 24.dp))
          ChoresCelebrationBanner(Modifier.align(Alignment.BottomCenter).then(toastSides))
          EndedTimerBanner(Modifier.align(Alignment.BottomCenter).then(toastSides))
          ReminderAlertBanner(Modifier.align(Alignment.BottomCenter).then(toastSides))
          MissedAlarmBanner(Modifier.align(Alignment.BottomCenter).then(toastSides))
          MusicV3PausedNote(Modifier.align(Alignment.BottomCenter).then(toastSides).padding(bottom = 24.dp))
          WhosThereHiChip(Modifier.align(Alignment.TopCenter).padding(top = 4.dp))
          // The "Hey Jarvis" listening indicator now lives in the bottom-start tap-to-talk orb
          // ([JarvisOrbView]): still at rest, breathing a ring while the mic is listening. No separate top dot.
          if (whoSheet) WhosThereNotYouSheet(onSettings = { context.openApprovedHomeSettings(SettingsPageIds.PEOPLE) },
              onDismiss = { whoSheet = false })
          }
          }
          ApprovedLauncherTab.APPS -> ApprovedAppsScreen(
              onExit = { onSelectTab(ApprovedLauncherTab.HOME) }, embedded = true,
              searchRequest = appsSearchRequest,
              openSearchRequest = appsSearchOpenRequest,
              searchHandoff = appsSearchHandoff,
              onOpenMusic = onOpenMusic,
              // Flag on: the Apps-tab "Home Control" tile opens the in-window layer; null keeps startActivity.
              onOpenControlCenter = if (BuildConfig.PORTAL_INWINDOW_SURFACES) openControlCenterLayer else null,
              onSelectTab = { id -> ApprovedLauncherTab.fromId(id)?.let(onSelectTab) })
          ApprovedLauncherTab.TOOLS -> ApprovedToolsScreen(
              onExit = { onSelectTab(ApprovedLauncherTab.HOME) }, embedded = true,
              libraryRequest = toolsLibraryRequest)
          }
        }
        // FULL is music v3, drawn over the whole launcher (own header) after this column.
        if (homeMusicLayout != MusicPlayerLayout.FULL) homeMusicLayout?.let { layout ->
          MusicPlayerHost(layout,
              modifier = if (layout == MusicPlayerLayout.COMPACT)
                Modifier.align(Alignment.BottomCenter).widthIn(max = 720.dp).fillMaxWidth()
                    .padding(horizontal = 24.dp)
              else Modifier.fillMaxSize().padding(horizontal = 32.dp),
              onDismiss = { musicLayout = null }, onLayoutChange = { musicLayout = it })
        }
        // Draggable over the content area only: never onto the header, the favourites or the dock.
        if (musicCard) MusicHomeFloatingPlayer(room, onOpenMusic, sideInset = LauncherEdge,
            bottomInset = favoriteTileHeight(currentLayoutClass()) + 16.dp, modifier = Modifier.matchParentSize())
        // The tile's ✕ paused and closed it: "Paused · Undo" for 5 s, on whichever tab it was closed.
        MusicTileUndoToast(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
          ApprovedHomeDock({ selectedTab().id }, { spokenTab.value.id }) { destination ->
            musicLayout = null
            when (destination) {
              "apps" -> { editMode = false; onSelectTab(ApprovedLauncherTab.APPS) }
              "tools" -> {
                editMode = false
                if (selectedTab() == ApprovedLauncherTab.TOOLS) toolsLibraryRequest++
                else onSelectTab(ApprovedLauncherTab.TOOLS)
              }
              else -> { editMode = false; onSelectTab(ApprovedLauncherTab.HOME) }
            }
          }
        }
        Spacer(Modifier.height(12.dp))
      }
      MusicFullScreenSlot(musicLayoutState, hidden = homeShownOverMusic) {
        // Music v3 (official YouTube route): its own header; leaving it hands the player to Home's card.
        MusicV3Screen(roomName = room, resumeOnOpen = musicResume,
            onClose = { closeMusic { musicResume = false } }, modifier = Modifier.fillMaxSize())
      }
      // Control Center in-window layer: the same screen the Activity shows, composed over hidden Home. Its own
      // alpha drops for the single closing frame that reveals Home (HomeOverlayCover.closePlan). CcApp owns its
      // Back handling; root Back reaching it closes the layer, returning to Home with no teardown.
      if (ccShown.value) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = HomeOverlayCover.overlayAlpha(ccHomeRevealed.value) }) {
          ControlCenterOverlay(onClose = closeControlCenter)
        }
      }
      // Screensaver on-demand preview layer: the same PhotoFrameController the Activity hosts, over hidden Home.
      // Its own alpha drops for the closing reveal frame (HomeOverlayCover.closePlan). Tap / Back exits to Home.
      if (ssShown.value) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = HomeOverlayCover.overlayAlpha(ssHomeRevealed.value) }) {
          ScreensaverOverlay(onClose = closeScreensaver)
        }
      }
      addFlow.draft?.let { draft ->
        val fitting = remember(homeWidgets, draft.tapped) { HomeSlots.fittingShapes(homeWidgets, draft.tapped) }
        // Covers the favorites and dock while placing, as approved.
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(ADD_BAR_AREA)
            .background(ApprovedHomePalette.Background), contentAlignment = Alignment.Center) {
          HomeAddShapeBar(draft, fitting, onBack = addFlow::backToPicker,
              onShape = { addFlow.reshape(homeWidgets, it) },
              onAdd = {
                if (draft.providerKey == null) {
                  val widget = HomeWidgetStore.custom(draft.kind)
                  if (addIntoSlot(context, widget, draft.origin, draft.span)) addFlow.added(widget.key)
                  else Toast.makeText(context, "That spot is no longer free. Choose another.",
                      Toast.LENGTH_SHORT).show()
                  homeWidgets = HomeWidgetStore.load(context)
                } else {
                  val provider = providers?.firstOrNull { it.info?.provider?.flattenToString() == draft.providerKey }
                  val info = provider?.info
                  if (provider == null || info == null) {
                    Toast.makeText(context, "That app widget is no longer available.", Toast.LENGTH_SHORT).show()
                    addFlow.draft = null
                  } else {
                    val id = host.allocateAppWidgetId()
                    pending = PendingWidgetAdd.of(id, provider, info, draft.origin, draft.span)
                    if (manager.bindAppWidgetIdIfAllowed(id, info.provider)) configureOrAdd()
                    else runCatching { bindLauncher.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)) }.onFailure { cancelAdd() }
                  }
                }
              })
        }
      }
      addFlow.pickerSlot?.let { slot ->
        val advanced = LocalAdvancedSettings.current
        val occupied = remember(homeWidgets, slot.page) {
          val empty = HomeSlots.emptySlots(homeWidgets, slot.page).map { it.column to it.row }.toSet()
          (0..3).flatMap { c -> (0..1).map { r -> c to r } }.filterNot { it in empty }.toSet()
        }
        val more = remember(advanced, homeWidgets) {
          HomeWidgetPicker.more(advanced, HomeWidgetPicker.photoMemoryAllowed(homeWidgets),
              sports = com.immortal.launcher.memory.JarvisMemory.enabled(context))
        }
        val providerChoices = remember(providers) {
          providers?.mapNotNull { entry ->
            entry.info?.let { HomePickerChoice(it.provider.flattenToString(), entry.label, entry.icon, entry.packageLabel) }
          }
        }
        HomeWidgetPickerSheet(slot, occupied, addFlow.slotSize, HomeWidgetPicker.everyday, more, providerChoices,
            HomeWidgetPreviewRenderer,
            onKind = { kind -> addFlow.choose(homeWidgets, kind, null, HomeWidgetPicker.label(kind), null) },
            onProvider = { choice ->
              val entry = providers?.firstOrNull { it.info?.provider?.flattenToString() == choice.key }
              val natural = entry?.let { HomePresentation.slotSpan(it.spanX, it.spanY) }?.let { it.columns to it.rows }
              addFlow.choose(homeWidgets, HomeWidgetStore.KIND_APP_WIDGET, choice.key, choice.label, choice.image, natural)
            },
            onDismiss = { addFlow.pickerSlot = null })
      }
      if (showLibrary) ApprovedWidgetLibrary(LocalAdvancedSettings.current, homeWidgets, providers, room, connected,
          onAdd = { kind ->
            val spanY = if (kind in listOf(HomeWidgetStore.KIND_TODAY, HomeWidgetStore.KIND_QUICK_CONTROLS,
                HomeWidgetStore.KIND_PHOTO_MEMORY)) 1 else 2
            val widget = HomeWidgetStore.custom(kind, spanY = spanY)
            homeWidgets = HomeWidgetStore.add(context, widget)
            addFlow.added(widget.key)
            showLibrary = false
          }, onProvider = { provider ->
            val info = provider.info
            if (info != null) {
              val id = host.allocateAppWidgetId()
              pending = PendingWidgetAdd.of(id, provider, info)
              if (manager.bindAppWidgetIdIfAllowed(id, info.provider)) configureOrAdd()
              else runCatching { bindLauncher.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                  .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                  .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)) }.onFailure { cancelAdd() }
            }
          }, onDismiss = { showLibrary = false },
          onHome = { showLibrary = false; editMode = false },
          onCustomize = { showLibrary = false; editMode = true },
          onRefresh = { ApprovedHomeInventory.invalidate() },
          onPair = {
            showLibrary = false
            showPair = true
          },
          onSleep = { showLibrary = false; showSleep = true },
          onSearch = { showLibrary = false; showSearch = true },
          onSettings = { showLibrary = false; context.launchSafely(ImmortalSettingsActivity::class.java) })
      HomeRecomposeScope {
      if (showPair) ApprovedHomeDialog("Control from your phone", { showPair = false }) {
        Text("Scan with a phone on the same Wi-Fi, or open the address and enter the code.",
            color = ApprovedHomePalette.Secondary, fontSize = 23.sp, lineHeight = 32.sp)
        RemotePairIssuedCard(showHeader = false)
        PairDoneButton { showPair = false }
      }
      if (showSleep) ApprovedHomeDialog("Sleep screen", { showSleep = false }) {
        // One DevicePolicyManager binder read per opening (it was four: two in composition, two on the tap).
        val admin = remember { ScreenControl.isAdminActive(context) }
        Text(if (admin) "Turn off the display. Tap the screen to wake it."
            else "Screen-off permission needs setup. Open device settings for help.",
            color = ApprovedHomePalette.Secondary, fontSize = 23.sp)
        ApprovedHomeTextButton(if (admin) "Sleep now" else "Device settings") {
          showSleep = false
          if (admin) ScreenControl.sleepFromTap(context)
          else context.launchSafely(DeviceHealthActivity::class.java)
        }
      }
      if (showSearch) ApprovedHomeDialog("Search apps and settings", { showSearch = false }) {
        androidx.compose.material3.OutlinedTextField(value = search, onValueChange = { search = it },
            singleLine = true, placeholder = { Text("Search apps") }, modifier = Modifier.fillMaxWidth())
        val results = remember(orderedApps, search) { orderedApps.filter { it.label.contains(search.trim(), true) } }
        Text("Apps", color = ApprovedHomePalette.Secondary, fontSize = 22.sp)
        results.take(6).forEach { app ->
          ApprovedHomeTextButton(app.label, Modifier.fillMaxWidth()) { showSearch = false; onLaunch(app.component) }
        }
        // The typed word goes along; with nothing typed the Apps tab opens unfiltered.
        if (results.size > 6) ApprovedHomeTextButton("Browse all apps") {
          showSearch = false
          appsSearchHandoff.offer(search)
          onSelectTab(ApprovedLauncherTab.APPS)
        }
        val index by rememberHomeSettingsIndex()
        val settingsResults = remember(index, search) { homeSettingsResults(index, search) }
        val advanced = LocalAdvancedSettings.current
        Text("Settings", color = ApprovedHomePalette.Secondary, fontSize = 22.sp)
        settingsResults.orEmpty().forEach { result ->
          ApprovedHomeTextButton(if (result.advanced) "Advanced · ${result.title}" else result.title,
              Modifier.fillMaxWidth()) {
            showSearch = false
            if (result.advanced && !advanced) pendingSetting = result
            else openSettingResult(context, result.page, result.id)
          }
        }
        // Until the index is ready "All settings" stays, then the results take its place: never an empty list.
        if (settingsResults == null || search.isBlank()) ApprovedHomeTextButton("All settings") {
          showSearch = false
          context.launchSafely(ImmortalSettingsActivity::class.java)
        }
      }
      pendingSetting?.let { result ->
        ApprovedHomeDialog("Advanced settings", { pendingSetting = null; searchApplyError = null }) {
          Text("Turn on Advanced settings to open ${result.title}. Your existing configuration stays in place.",
              color = ApprovedHomePalette.Secondary, fontSize = 23.sp, lineHeight = 32.sp)
          searchApplyError?.let {
            Text(it, color = com.immortal.launcher.ui.theme.LocalApprovedPalette.current.error, fontSize = 22.sp)
          }
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            ApprovedHomeTextButton("Cancel") { pendingSetting = null; searchApplyError = null }
            ApprovedHomePrimaryButton("Turn on Advanced settings") {
              val applied = com.immortal.launcher.settings.SettingsDomains.immortal.apply(context,
                  JSONObject().put("advancedSettings", true))
              if ("advancedSettings" in applied) {
                pendingSetting = null; searchApplyError = null
                openSettingResult(context, result.page, result.id)
              } else searchApplyError = "Advanced settings could not be changed. Try again."
            }
          }
        }
      }
      appMenu?.let { app ->
        ApprovedAppActions(app, assignments, favorites.any { it.component == app.component },
            onLaunch = { appMenu = null; onLaunch(app.component) },
            onFavorite = {
              val id = app.component.flattenToString()
              val all = orderedApps.map { it.component.flattenToString() }.filterNot { it == id }
              saveAppOrder(if (favorites.any { it.component == app.component }) all + id else listOf(id) + all)
              appMenu = null
            }, onFolder = { target ->
              saveAssignments(assignments + (app.component.packageName to target))
              appMenu = null
            }, onUninstall = { appMenu = null; onUninstall(app.component.packageName) },
            onDismiss = { appMenu = null })
      }
      }
    }
  }

}

/** A restart scope of its own: state read inside [content] recomposes [content] only, not its caller. */
@Composable
internal fun HomeRecomposeScope(content: @Composable () -> Unit) = content()

/**
 * The header's network glyph, which is often the only status left when the header is short of room (the
 * "Connected" text goes first): it used to look connected while offline (found 2026-12-05). Offline dims it and
 * strikes it through, and it says its state to TalkBack.
 */
@Composable
private fun HomeNetworkGlyph(connected: Boolean?) {
  val offline = connected == false
  val slash = ApprovedHomePalette.Secondary
  ApprovedHomeIcon("wifi", Modifier.size(22.dp)
      .semantics { contentDescription = when (connected) { true -> "Connected"; false -> "Offline"; else -> "Connecting" } }
      .then(if (!offline) Modifier else Modifier.graphicsLayer { alpha = OFFLINE_GLYPH_ALPHA }.drawWithContent {
        drawContent()
        drawLine(slash, Offset(size.width * .1f, size.height * .9f), Offset(size.width * .9f, size.height * .1f),
            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
      }))
}

private const val OFFLINE_GLYPH_ALPHA = 0.55f

/** A Settings search result; a launch that fails says so instead of closing the sheet on nothing (2026-12-05). */
private fun openSettingResult(context: android.content.Context, page: String, id: String) {
  runCatching { context.startActivity(approvedSettingsIntent(context, page, id.ifBlank { null })) }.onFailure {
    android.util.Log.w("HearthpaneHome", "settings result failed to open: ${it.javaClass.simpleName}")
    android.widget.Toast.makeText(context, "That setting couldn’t be opened", android.widget.Toast.LENGTH_SHORT).show()
  }
}

