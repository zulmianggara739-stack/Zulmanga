package eu.kanade.tachiyomi.ui.reader

import android.app.assist.AssistContent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.zacsweers.metro.Inject
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.reader.DisplayRefreshHost
import eu.kanade.presentation.reader.OrientationSelectDialog
import eu.kanade.presentation.reader.ReaderContentOverlay
import eu.kanade.presentation.reader.ReaderNavigationOverlay
import eu.kanade.presentation.reader.ReaderNavigationOverlayState
import eu.kanade.presentation.reader.ReaderPageActionsDialog
import eu.kanade.presentation.reader.ReaderPageIndicator
import eu.kanade.presentation.reader.ReadingModeSelectDialog
import eu.kanade.presentation.reader.appbars.ReaderAppBars
import eu.kanade.presentation.reader.components.ChapterNavigatorType
import eu.kanade.presentation.reader.settings.ReaderSettingsDialog
import eu.kanade.presentation.util.LEGACY_STORAGE_PERMISSION
import eu.kanade.presentation.util.hasLegacyStoragePermission
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.AddToLibraryFirst
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Error
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Success
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsViewModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.translate.PageTranslator
import eu.kanade.tachiyomi.ui.reader.translate.TranslatedBubble
import eu.kanade.tachiyomi.ui.reader.translate.TranslationOverlay
import eu.kanade.tachiyomi.ui.reader.viewer.LocalPageColorFilter
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerEasing
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.Action
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.readerBackgroundColor
import eu.kanade.tachiyomi.util.system.startActivityOrToast
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

class ReaderActivity : BaseActivity() {

    private val graph: AppGraph by lazy { metroGraph() }

    companion object {
        fun newIntent(context: Context, mangaId: Long?, chapterId: Long?): Intent {
            return Intent(context, ReaderActivity::class.java).apply {
                putExtra("manga", mangaId)
                putExtra("chapter", chapterId)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }

    @Inject private lateinit var readerPreferences: ReaderPreferences

    @Inject private lateinit var preferences: BasePreferences

    val viewModel by viewModels<ReaderViewModel> { graph.viewModelFactory }
    val settingsViewModel by viewModels<ReaderSettingsViewModel> {
        viewModelFactory { initializer { ReaderSettingsViewModel(viewModel, readerPreferences, preferences) } }
    }
    private var assistUrl: String? = null

    private var menuToggleToast: Toast? = null
    private var readingModeToast: Toast? = null
    private val displayRefreshHost by lazy { DisplayRefreshHost(readerPreferences) }
    private val navigationOverlayState = ReaderNavigationOverlayState()

    private val windowInsetsController by lazy { WindowInsetsControllerCompat(window, window.decorView) }

    private var isLoadingViewer by mutableStateOf(false)

    // ZulManga page translation state.
    private var translatedBubbles by mutableStateOf<List<TranslatedBubble>>(emptyList())
    // Page index the on-screen overlay belongs to (-1 = none). Overlay is
    // cleared the moment the reader moves to another page.
    private var translatedBubblesPage = -1
    private var isTranslating by mutableStateOf(false)
    private var showTranslateConsent by mutableStateOf(false)
    // Chapter auto-translate: relative-coord bubbles per page index.
    private var chapterBubbles by mutableStateOf<Map<Int, List<TranslatedBubble>>>(emptyMap())
    private var chapterTranslateProgress by mutableStateOf<String?>(null)
    private var translateHidden by mutableStateOf(false)
    // v1.17: overlay hidden during screen capture so OCR does not read
    // our own translation back in (duplicate/garbage bubbles).
    private var hideOverlayForCapture by mutableStateOf(false)
    private var chapterTranslateJob: kotlinx.coroutines.Job? = null
    // v1.15 capture overlay anchor: screen-coord bubbles + page top at
    // capture time; remapped by scroll delta so they stay in the bubble.
    private var captureBubbles: List<TranslatedBubble> = emptyList()
    private var captureAnchorTop: Float? = null
    private var capturePageIndex = -1
    private var lastCaptureScrollTop: Float? = null
    private var lastCapturePageIndex = -1
    private var hideProgressChip by mutableStateOf(false)
    private var chapterTranslateChapterId: Long? = null

    /**
     * Viewer used to display the pages (pager, webtoon, ...).
     */
    private val viewerFlow = MutableStateFlow<Viewer?>(null)
    private val viewer: Viewer? inline get() = viewerFlow.value

    var isScrollingThroughPages = false
        private set

    /** Whether the reader is scrolling or turning pages on its own, until a touch, a key or the menu stops it. */
    private var isAutoScrolling by mutableStateOf(false)

    /** Whether the key being released was held, and so has scrolled already. */
    private var isKeyHeld = false

    /**
     * Called when the activity is created. Initializes the presenter and configuration.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        graph.inject(this)
        registerSecureActivity(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_OPEN,
                R.anim.shared_axis_x_push_enter,
                R.anim.shared_axis_x_push_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.shared_axis_x_push_enter, R.anim.shared_axis_x_push_exit)
        }

        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        super.onCreate(savedInstanceState)

        setComposeContent {
            val state by viewModel.state.collectAsState()
            val general by settingsViewModel.general.collectAsState()
            val showPageNumber by readerPreferences.showPageNumber.collectAsState()
            val flashOnPageChange by readerPreferences.flashOnPageChange.collectAsState()
            val colorOverlayEnabled by readerPreferences.colorFilter.collectAsState()
            val colorOverlay by readerPreferences.colorFilterValue.collectAsState()
            val colorOverlayMode by readerPreferences.colorFilterMode.collectAsState()
            val brightness by settingsViewModel.brightness.collectAsState()
            var pageToSave by remember { mutableStateOf<ReaderPage?>(null) }
            val requestStoragePermission =
                rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    val page = pageToSave ?: return@rememberLauncherForActivityResult
                    pageToSave = null
                    if (granted) {
                        viewModel.saveImage(page)
                    } else {
                        toast(MR.strings.missing_storage_permission)
                    }
                }
            val navigation = settingsViewModel.navigation.collectAsState().value

            val backgroundColor = remember(general.theme) { Color(baseContext.readerBackgroundColor(general.theme)) }
            val colorOverlayBlendMode = remember(colorOverlayMode) {
                ReaderPreferences.ColorFilterMode.getOrNull(colorOverlayMode)?.second
            }

            LaunchedEffect(brightness) { setWindowBrightness(brightness) }

            val forceNavigationOverlay = remember { settingsViewModel.takeNavigationOverlayForNewUser() }
            LaunchedEffect(navigation) {
                if (navigation == null) return@LaunchedEffect
                val showOnStart = forceNavigationOverlay || settingsViewModel.general.value.navigationOverlayOnStart
                navigationOverlayState.setNavigation(navigation, showOnStart)
            }

            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(Unit) { focusRequester.requestFocus() }

            val keyViewer by viewerFlow.collectAsState()
            // Ends an ease in progress with its viewer, which is gone once replaced
            val keyScope = key(keyViewer) { rememberCoroutineScope() }
            val keyEasing = remember(keyViewer) { keyViewer?.let(::ViewerEasing) }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(backgroundColor)
                    .onPreviewKeyEvent { onKeyEvent(it, keyEasing, keyScope) }
                    .focusRequester(focusRequester)
                    .focusable()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            navigationOverlayState.hide()
                            if (!isAutoScrolling) return@awaitEachGesture
                            isAutoScrolling = false
                            // A touch that stops auto scrolling does only that, not also turn a page or open the menu
                            down.consume()
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    .then(if (general.keepScreenOn || isAutoScrolling) Modifier.keepScreenOn() else Modifier),
            ) {
                ReaderViewer()

                if (isAutoScrolling) {
                    AutoScroll()
                }

                if (isLoadingViewer) {
                    LoadingScreen()
                    return@Box
                }

                ReaderContentOverlay(
                    brightness = brightness,
                    color = colorOverlay.takeIf { colorOverlayEnabled },
                    colorBlendMode = colorOverlayBlendMode,
                )

                if (!state.menuVisible && showPageNumber) {
                    ReaderPageIndicator(
                        currentPage = state.currentPage,
                        totalPages = state.totalPages,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding(),
                    )
                }

                if (flashOnPageChange) {
                    DisplayRefreshHost(hostState = displayRefreshHost)
                }

                ReaderNavigationOverlay(state = navigationOverlayState)

                // ZulManga: translated bubbles sit inside the original balloons.
                if (translatedBubbles.isNotEmpty() && !translateHidden && !hideOverlayForCapture) {
                    TranslationOverlay(bubbles = translatedBubbles)
                }
                chapterTranslateProgress?.takeIf { !hideProgressChip }?.let { progress ->
                    Text(
                        text = progress,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }

                val translateAuto by readerPreferences.translateAuto.collectAsState()
                // Default ON: opening a chapter auto-translates every page in
                // the background, no button press needed.
                LaunchedEffect(state.currentChapter?.chapter?.id, translateAuto) {
                    if (translateAuto && readerPreferences.translateConsented.get()) {
                        startChapterTranslate()
                    }
                }
                // Keep chapter bubbles glued to the page while scrolling.
                // state.currentPage is 1-based; chapterBubbles is keyed 0-based.
                val currentPageIndex = (state.currentPage - 1).coerceAtLeast(0)
                LaunchedEffect(currentPageIndex, chapterBubbles, translateHidden) {
                    while (true) {
                        // v1.17: merge capture bubbles (accurate on screen)
                        // with chapter bubbles (below the fold), deduped by
                        // bounds+text so the same balloon never shows twice.
                        val merged = mutableListOf<TranslatedBubble>()
                        if (capturePageIndex == currentPageIndex && captureBubbles.isNotEmpty()) {
                            val rect = findVisiblePageRect()
                            val anchor = captureAnchorTop
                            if (rect != null && anchor != null) {
                                val dy = rect.top - anchor
                                merged += captureBubbles.map { b ->
                                    b.copy(rect = android.graphics.RectF(b.rect.left, b.rect.top + dy, b.rect.right, b.rect.bottom + dy))
                                }
                            }
                        }
                        chapterBubbles[currentPageIndex]?.takeIf { it.isNotEmpty() }?.let { relative ->
                            mapChapterBubbles(relative)?.let { merged += it }
                        }
                        if (merged.isNotEmpty()) {
                            translatedBubbles = dedupeBubbles(merged)
                            translatedBubblesPage = currentPageIndex
                        } else if (translatedBubblesPage != currentPageIndex ||
                            chapterBubbles[currentPageIndex]?.isEmpty() == true
                        ) {
                            translatedBubbles = emptyList()
                            translatedBubblesPage = -1
                        }
                        // Remap every frame so the overlay stays anchored
                        // to its bubble on the page while scrolling, instead
                        // of lagging behind / staying fixed on screen.
                        androidx.compose.runtime.withFrameNanos { }
                    }
                }
                LaunchedEffect(currentPageIndex) {
                    if (!chapterBubbles.containsKey(currentPageIndex)) {
                        translatedBubbles = emptyList()
                    }
                    if (translateAuto && !translateHidden &&
                        readerPreferences.translateConsented.get() &&
                        !chapterBubbles.containsKey(currentPageIndex)
                    ) {
                        delay(200)
                        if (!chapterBubbles.containsKey(currentPageIndex)) {
                            translateCurrentPage()
                        }
                    }
                }

                // v1.16: re-capture + translate whenever scrolling stops
                // (debounce ~600ms) or the page changes, so bubbles further
                // down a tall webtoon page (HAESONG WAKE UP...) get translated
                // instead of only the first screenful.
                LaunchedEffect(translateAuto, translateHidden) {
                    var lastTop: Float? = null
                    var lastPage = -1
                    var stableMs = 0
                    while (true) {
                        delay(100)
                        if (!translateAuto || translateHidden ||
                            !readerPreferences.translateConsented.get() || isTranslating
                        ) {
                            stableMs = 0
                            continue
                        }
                        val top = findVisiblePageRect()?.top
                        val page = (state.currentPage - 1).coerceAtLeast(0)
                        val moved = top == null || lastTop == null ||
                            kotlin.math.abs(top - lastTop!!) > 24f || page != lastPage
                        if (moved) {
                            stableMs = 0
                            lastTop = top
                            lastPage = page
                        } else {
                            stableMs += 100
                            val capturedTop = lastCaptureScrollTop
                            val needCapture = page != lastCapturePageIndex ||
                                capturedTop == null || top == null ||
                                kotlin.math.abs(top - capturedTop) > 80f
                            if (stableMs >= 450 && needCapture) {
                                stableMs = 0
                                translateCurrentPage()
                            }
                        }
                    }
                }

                AppBars(state = state)
            }

            if (showTranslateConsent) {
                AlertDialog(
                    onDismissRequest = { showTranslateConsent = false },
                    title = { Text("Terjemahkan halaman ini?") },
                    text = {
                        Text(
                            "Teks komik dibaca dan diterjemahkan ke Bahasa Indonesia langsung di HP. " +
                                "Pertama kali, model bahasa diunduh sekali (sekitar 30 MB per bahasa), " +
                                "setelah itu bisa offline.",
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                readerPreferences.translateConsented.set(true)
                                showTranslateConsent = false
                                startChapterTranslate()
                                translateCurrentPage()
                            },
                        ) { Text("Lanjut") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showTranslateConsent = false }) { Text("Batal") }
                    },
                )
            }

            if (state.isLoadingAdjacentChapter) {
                AlertDialog(
                    onDismissRequest = {},
                    confirmButton = {},
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator()
                            Text(stringResource(MR.strings.loading))
                        }
                    },
                )
            }

            val onDismissRequest = viewModel::closeDialog
            when (val dialog = state.dialog) {
                is ReaderViewModel.Dialog.Settings -> {
                    ReaderSettingsDialog(
                        onDismissRequest = onDismissRequest,
                        onShowMenus = { setMenuVisibility(true) },
                        onHideMenus = { setMenuVisibility(false) },
                        viewModel = settingsViewModel,
                    )
                }
                is ReaderViewModel.Dialog.ReadingModeSelect -> {
                    ReadingModeSelectDialog(
                        onDismissRequest = onDismissRequest,
                        viewModel = settingsViewModel,
                        onChange = { stringRes ->
                            menuToggleToast?.cancel()
                            if (!readerPreferences.showReadingMode.get()) {
                                menuToggleToast = toast(stringRes)
                            }
                        },
                    )
                }
                is ReaderViewModel.Dialog.OrientationModeSelect -> {
                    OrientationSelectDialog(
                        onDismissRequest = onDismissRequest,
                        viewModel = settingsViewModel,
                        onChange = { stringRes ->
                            menuToggleToast?.cancel()
                            menuToggleToast = toast(stringRes)
                        },
                    )
                }
                is ReaderViewModel.Dialog.PageActions -> {
                    ReaderPageActionsDialog(
                        onDismissRequest = onDismissRequest,
                        onSetAsCover = viewModel::setAsCover,
                        onShare = viewModel::shareImage,
                        onSave = {
                            if (hasLegacyStoragePermission()) {
                                viewModel.saveImage(dialog.page)
                            } else {
                                pageToSave = dialog.page
                                requestStoragePermission.launch(LEGACY_STORAGE_PERMISSION)
                            }
                        },
                    )
                }
                null -> {}
            }
        }

        if (!viewModel.hasValidArgs) {
            finish()
            return
        }

        NotificationReceiver.dismissNotification(
            this,
            viewModel.mangaId.hashCode(),
            Notifications.ID_NEW_CHAPTERS,
        )

        setMenuVisibility(viewModel.state.value.menuVisible)

        // Finish when incognito mode is disabled
        preferences.incognitoMode.changes()
            .drop(1)
            .onEach { if (!it) finish() }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.initError }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach(::setInitialChapterError)
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.manga }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { updateViewer() }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.viewerChapters }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach(::setChapters)
            .launchIn(lifecycleScope)

        viewModel.eventFlow
            .onEach { event ->
                when (event) {
                    ReaderViewModel.Event.ReloadViewerChapters -> {
                        viewModel.state.value.viewerChapters?.let(::setChapters)
                    }
                    ReaderViewModel.Event.PageChanged -> {
                        displayRefreshHost.flash()
                    }
                    is ReaderViewModel.Event.SetOrientation -> {
                        setOrientation(event.orientation)
                    }
                    is ReaderViewModel.Event.SavedImage -> {
                        onSaveImageResult(event.result)
                    }
                    is ReaderViewModel.Event.ShareImage -> {
                        onShareImageResult(event.uri, event.page)
                    }
                    is ReaderViewModel.Event.CopyImage -> {
                        onCopyImageResult(event.uri)
                    }
                    is ReaderViewModel.Event.SetCoverResult -> {
                        onSetAsCoverResult(event.result)
                    }
                }
            }
            .launchIn(lifecycleScope)
    }

    /**
     * Called when the activity is destroyed. Cleans up the viewer and any view.
     */
    override fun onDestroy() {
        super.onDestroy()
        viewer?.destroy()
        menuToggleToast?.cancel()
        readingModeToast?.cancel()
    }

    override fun onPause() {
        viewModel.saveHistory()
        isAutoScrolling = false
        super.onPause()
    }

    /**
     * Set menu visibility again on activity resume to apply immersive mode again if needed.
     * Helps with rotations.
     */
    override fun onResume() {
        super.onResume()
        viewModel.restartReadTimer()
        setMenuVisibility(viewModel.state.value.menuVisible)
    }

    /**
     * Called when the window focus changes. It sets the menu visibility to the last known state
     * to apply immersive mode again if needed.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            setMenuVisibility(viewModel.state.value.menuVisible)
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        assistUrl?.let { outContent.webUri = it.toUri() }
    }

    /**
     * Called when the user clicks the back key or the button on the toolbar. The call is
     * delegated to the presenter.
     */
    override fun finish() {
        viewModel.onActivityFinish()
        super.finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_CLOSE,
                R.anim.shared_axis_x_pop_enter,
                R.anim.shared_axis_x_pop_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.shared_axis_x_pop_enter, R.anim.shared_axis_x_pop_exit)
        }
    }

    @Composable
    private fun ReaderViewer() {
        val viewer by viewerFlow.collectAsState()
        val general by settingsViewModel.general.collectAsState()
        val insets = when {
            !general.fullscreen -> WindowInsets.systemBars
            !general.drawUnderCutout -> WindowInsets.displayCutout
            else -> WindowInsets(0)
        }
        val colorFilter = remember(general.grayscale, general.invertedColors) {
            viewerColorFilter(general.grayscale, general.invertedColors)
        }

        // Each viewer filters its page images alone: transition, loading and error pages keep their colours.
        CompositionLocalProvider(LocalPageColorFilter provides colorFilter) {
            key(viewer) {
                viewer?.Content(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(insets),
                )
            }
        }
    }

    /**
     * Scrolls a screen's height, or turns a page, every [ReaderPreferences.autoScrollInterval] seconds.
     */
    @Composable
    private fun AutoScroll() {
        val viewer by viewerFlow.collectAsState()
        val interval by readerPreferences.autoScrollInterval.collectAsState()
        val screenHeight = LocalWindowInfo.current.containerSize.height
        LaunchedEffect(viewer, interval, screenHeight) {
            val current = viewer ?: return@LaunchedEffect
            if (!current.isScrollable) {
                while (true) {
                    delay(interval.seconds)
                    current.moveForward()
                }
            }
            // Each frame scrolls by how long it took, so the speed holds at any refresh rate
            var lastFrame = withFrameNanos { it }
            while (true) {
                withFrameNanos { frame ->
                    val seconds = (frame - lastFrame) / NANOS_PER_SECOND
                    current.scrollBy(screenHeight * seconds / interval)
                    lastFrame = frame
                }
            }
        }
    }

    private fun startAutoScroll() {
        isAutoScrolling = true
        hideMenu()
    }

    private fun changeAutoScrollInterval(by: Int) {
        val interval = (readerPreferences.autoScrollInterval.get() + by)
            .coerceIn(ReaderPreferences.AUTO_SCROLL_INTERVALS)
        readerPreferences.autoScrollInterval.set(interval)
        val text = if (viewer?.isScrollable == true) {
            MR.plurals.auto_scroll_interval
        } else {
            MR.plurals.auto_flip_interval
        }
        menuToggleToast?.cancel()
        menuToggleToast = toast(pluralStringResource(text, interval, interval))
    }

    /**
     * Handles a key [event] before anything else in the reader. Movement happens on key up, eased in by [easing] on
     * [scope]'s frames in a long strip.
     */
    private fun onKeyEvent(event: KeyEvent, easing: ViewerEasing?, scope: CoroutineScope): Boolean {
        val viewer = viewer ?: return false
        val navigation = settingsViewModel.navigation.value ?: return false
        val isUp = event.type == KeyEventType.KeyUp
        val action = when (event.key) {
            Key.VolumeDown, Key.VolumeUp -> {
                val general = settingsViewModel.general.value
                if (!general.volumeKeysEnabled || viewModel.state.value.menuVisible) return false
                if ((event.key == Key.VolumeDown) != general.volumeKeysInverted) Action.FORWARD else Action.BACKWARD
            }
            Key.DirectionRight -> if (event.isCtrlPressed) {
                Action.FORWARD
            } else {
                navigation.actionOf(
                    NavigationRegion.RIGHT,
                )
            }
            Key.DirectionLeft -> if (event.isCtrlPressed) {
                Action.BACKWARD
            } else {
                navigation.actionOf(
                    NavigationRegion.LEFT,
                )
            }
            Key.DirectionDown, Key.PageDown -> Action.FORWARD
            Key.DirectionUp, Key.PageUp -> Action.BACKWARD
            Key.Menu -> Action.MENU
            Key.N -> {
                if (isUp) {
                    isAutoScrolling = false
                    loadNextChapter()
                }
                return true
            }
            Key.P -> {
                if (isUp) {
                    isAutoScrolling = false
                    loadPreviousChapter()
                }
                return true
            }
            else -> return false
        }
        val scrolls = easing != null && viewer.isScrollable
        val scrollsSmoothly = scrolls && settingsViewModel.general.value.usePageTransitions
        val direction = if (action == Action.FORWARD) 1 else -1
        val screenHeight = resources.displayMetrics.heightPixels.toFloat()
        if (!isUp) {
            // A key released while the reader lost focus never came up, so a press starts afresh
            if (event.nativeKeyEvent.repeatCount == 0) isKeyHeld = false
            // A held key repeats, which scrolls a long strip on steadily, a screen every 5 seconds, rather than in steps.
            // Even without page transitions, as holding asks for scrolling rather than an animated step.
            if (event.nativeKeyEvent.repeatCount > 0 && action != Action.MENU && scrolls) {
                isAutoScrolling = false
                isKeyHeld = true
                val step = screenHeight * ViewConfiguration.getKeyRepeatDelay() / 5000f
                easing.scrollBy(direction * step, scope)
            }
            return true
        }
        isAutoScrolling = false
        if (isKeyHeld) {
            isKeyHeld = false
            return true
        }
        when {
            action == Action.MENU -> toggleMenu()
            scrollsSmoothly -> {
                // As far as a tap scrolls the classic long strip, eased in like the mouse wheel does
                val step = screenHeight * 3 / 4
                easing.scrollBy(direction * step, scope)
            }
            action == Action.FORWARD -> viewer.moveForward()
            else -> viewer.moveBackward()
        }
        return true
    }

    /**
     * Called from the viewer when it's tapped at [pos], given as a fraction of its size.
     */
    fun onViewerTap(pos: Offset) {
        val action = settingsViewModel.navigation.value?.getAction(pos) ?: Action.MENU
        when (action) {
            Action.MENU -> toggleMenu()
            Action.FORWARD -> viewer?.moveForward()
            Action.BACKWARD -> viewer?.moveBackward()
        }
    }

    @Composable
    fun AppBars(state: ReaderViewModel.State) {
        val isHttpSource = state.source is HttpSource
        val readingMode = ReadingMode.fromPreference(viewModel.getMangaReadingMode())

        val cropBorderPaged by readerPreferences.cropBorders.collectAsState()
        val cropBorderWebtoon by readerPreferences.cropBordersWebtoon.collectAsState()
        val isPagerType = ReadingMode.isPagerType(viewModel.getMangaReadingMode())
        val cropEnabled = if (isPagerType) cropBorderPaged else cropBorderWebtoon

        val verticalNavigatorModes by readerPreferences.verticalNavigator.collectAsState()
        val verticalNavigator = verticalNavigatorModes.contains(readingMode)
        val verticalNavigatorOnLeft by readerPreferences.verticalNavigatorOnLeft.collectAsState()
        val verticalNavigatorHeight by readerPreferences.verticalNavigatorHeight.collectAsState()
        val autoScroll by readerPreferences.autoScroll.collectAsState()

        ReaderAppBars(
            visible = state.menuVisible,

            mangaTitle = state.manga?.title,
            chapterTitle = state.currentChapter?.chapter?.name,
            navigateUp = ::navigateUp,
            onClickTopAppBar = ::openMangaScreen,
            bookmarked = state.bookmarked,
            onToggleBookmarked = viewModel::toggleChapterBookmark,
            onOpenInWebView = ::openChapterInWebView.takeIf { isHttpSource },
            onOpenInBrowser = ::openChapterInBrowser.takeIf { isHttpSource },
            onShare = ::shareChapter.takeIf { isHttpSource },

            chapterNavigatorType = if (!verticalNavigator) {
                if (readingMode == ReadingMode.RIGHT_TO_LEFT) {
                    ChapterNavigatorType.HORIZONTAL_RTL
                } else {
                    ChapterNavigatorType.HORIZONTAL_LTR
                }
            } else {
                if (verticalNavigatorOnLeft) {
                    ChapterNavigatorType.VERTICAL_LEFT
                } else {
                    ChapterNavigatorType.VERTICAL_RIGHT
                }
            },
            verticalNavigatorHeight = verticalNavigatorHeight / 100f,
            onNextChapter = ::loadNextChapter,
            enabledNext = state.viewerChapters?.nextChapter != null,
            onPreviousChapter = ::loadPreviousChapter,
            enabledPrevious = state.viewerChapters?.prevChapter != null,
            currentPage = state.currentPage,
            totalPages = state.totalPages,
            onPageIndexChange = {
                isScrollingThroughPages = true
                moveToPageIndex(it)
            },
            onPageIndexChangeFinished = {
                isScrollingThroughPages = false
            },

            showAutoScrollControls = autoScroll,
            onAutoScrollFaster = { changeAutoScrollInterval(-1) },
            onStartAutoScroll = ::startAutoScroll,
            onAutoScrollSlower = { changeAutoScrollInterval(1) },

            readingMode = ReadingMode.fromPreference(
                viewModel.getMangaReadingMode(resolveDefault = false),
            ),
            onClickReadingMode = viewModel::openReadingModeSelectDialog,
            orientation = ReaderOrientation.fromPreference(
                viewModel.getMangaOrientation(resolveDefault = false),
            ),
            onClickOrientation = viewModel::openOrientationModeSelectDialog,
            cropEnabled = cropEnabled,
            onClickCropBorder = {
                val enabled = viewModel.toggleCropBorders()
                menuToggleToast?.cancel()
                menuToggleToast = toast(if (enabled) MR.strings.on else MR.strings.off)
            },
            onClickTranslate = ::onClickTranslate,
            onClickSettings = viewModel::openSettingsDialog,
        )
    }

    /** ZulManga: toggles Indonesian translation of the page on screen. */
    private fun onClickTranslate() {
        if (!readerPreferences.translateConsented.get()) {
            showTranslateConsent = true
            return
        }
        // Button now only hides/shows; translation itself is automatic.
        if (translatedBubbles.isNotEmpty() || chapterBubbles.isNotEmpty()) {
            translateHidden = !translateHidden
            return
        }
        translateHidden = false
        startChapterTranslate()
        translateCurrentPage()
    }

    /** Auto-translates every page of the current chapter in the background. */
    private fun startChapterTranslate() {
        val chapter = viewModel.state.value.currentChapter ?: return
        val pages = chapter.pages ?: return
        if (chapterTranslateChapterId == chapter.chapter.id &&
            chapterTranslateJob?.isActive == true
        ) {
            return
        }
        chapterTranslateJob?.cancel()
        chapterTranslateChapterId = chapter.chapter.id
        chapterBubbles = emptyMap()
        captureBubbles = emptyList(); capturePageIndex = -1; captureAnchorTop = null
        // v1.15: visible page FIRST via screen capture (no download wait),
        // chapter job below prioritises current + next pages in order.
        translateCurrentPage()
        val startPage = (viewModel.state.value.currentPage - 1).coerceIn(0, pages.lastIndex)
        // v1.15 persistent cache: reopened chapter shows instantly.
        chapterBubbles = loadTranslateCache(chapter.chapter.id)
        val allOrder = (startPage..pages.lastIndex) + (0 until startPage)
        val order = allOrder.filter { !chapterBubbles.containsKey(it) }
        chapterTranslateJob = lifecycleScope.launch {
            // v1.14: every page job launches immediately (v1.13's producer
            // waited up to 60 s per page for its stream BEFORE launching,
            // so one slow source froze progress at 0/N). Each page has a
            // hard timeout and always increments progress, even on failure.
            val stats = ChapterTranslateStats(pages.size - order.size)
            val semaphore = Semaphore(6)
            chapterTranslateProgress = "Menerjemahkan chapter ${pages.size - order.size}/${pages.size}"
            coroutineScope {
                val jobs = order.map { index ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            try {
                                val page = pages[index]
                                // Ask the loader, but never let it block the
                                // pipeline: it may queue behind reader preloads.
                                val loadJob = async {
                                    try {
                                        chapter.pageLoader?.loadPage(page)
                                    } catch (e: Exception) {
                                        stats.recordError(e)
                                    }
                                }
                                // Wait briefly for the cached stream, then
                                // fall back to downloading imageUrl directly.
                                var waited = 0
                                while (page.stream == null && waited < 40 &&
                                    page.status.javaClass.simpleName != "Error"
                                ) {
                                    delay(100)
                                    waited++
                                }
                                loadJob.cancel()
                                val bitmap = withTimeoutOrNull(20_000) {
                                    loadPageBitmap(page)
                                }
                                if (bitmap != null) {
                                    stats.loaded(bitmap.width, bitmap.height)
                                    val result = withTimeoutOrNull(35_000) {
                                        PageTranslator.translatePage(bitmap)
                                    }
                                    if (result != null) {
                                        stats.result(result)
                                        val relative = result.bubbles.map { bubble ->
                                            bubble.copy(
                                                rect = android.graphics.RectF(
                                                    bubble.rect.left / bitmap.width,
                                                    bubble.rect.top / bitmap.height,
                                                    bubble.rect.right / bitmap.width,
                                                    bubble.rect.bottom / bitmap.height,
                                                ),
                                            )
                                        }
                                        stats.bubbles(relative.size)
                                        chapterBubbles = chapterBubbles + (index to relative)
                                        saveTranslateCache(chapter.chapter.id, chapterBubbles)
                                    } else {
                                        stats.recordError(
                                            Exception("timeout OCR/terjemah halaman ${index + 1}"),
                                        )
                                        chapterBubbles = chapterBubbles + (index to emptyList())
                                    }
                                    bitmap.recycle()
                                } else {
                                    stats.failed()
                                    chapterBubbles = chapterBubbles + (index to emptyList())
                                }
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                stats.recordError(e)
                                chapterBubbles = chapterBubbles + (index to emptyList())
                            } finally {
                                val done = stats.done()
                                chapterTranslateProgress =
                                    "Menerjemahkan chapter $done/${pages.size}"
                            }
                        }
                    }
                }
                jobs.awaitAll()
            }
            chapterTranslateProgress = null
            toast(stats.toast(pages.size))
        }
    }

    private fun translateCacheFile(chapterId: Long) =
        java.io.File(cacheDir, "translate-cache-$chapterId.json")

    private fun saveTranslateCache(chapterId: Long, map: Map<Int, List<TranslatedBubble>>) {
        try {
            val root = org.json.JSONObject()
            map.forEach { (index, bubbles) ->
                val arr = org.json.JSONArray()
                bubbles.forEach { b ->
                    arr.put(org.json.JSONObject()
                        .put("l", b.rect.left.toDouble()).put("t", b.rect.top.toDouble())
                        .put("r", b.rect.right.toDouble()).put("b", b.rect.bottom.toDouble())
                        .put("o", b.original).put("x", b.translated))
                }
                root.put(index.toString(), arr)
            }
            translateCacheFile(chapterId).writeText(root.toString())
        } catch (e: Exception) { }
    }

    private fun loadTranslateCache(chapterId: Long): Map<Int, List<TranslatedBubble>> {
        return try {
            val file = translateCacheFile(chapterId)
            if (!file.exists()) return emptyMap()
            val root = org.json.JSONObject(file.readText())
            val out = mutableMapOf<Int, List<TranslatedBubble>>()
            root.keys().forEach { key ->
                val arr = root.getJSONArray(key)
                out[key.toInt()] = (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    TranslatedBubble(
                        android.graphics.RectF(o.getDouble("l").toFloat(), o.getDouble("t").toFloat(), o.getDouble("r").toFloat(), o.getDouble("b").toFloat()),
                        o.optString("o"), o.optString("x"),
                    )
                }
            }
            out
        } catch (e: Exception) { emptyMap() }
    }

    /** Thread-safe counters for the parallel chapter translation job. */
    private class ChapterTranslateStats(initialDone: Int = 0) {
        private val doneCount = java.util.concurrent.atomic.AtomicInteger(initialDone)
        private val totalBubbles = java.util.concurrent.atomic.AtomicInteger(0)
        private val loadedPages = java.util.concurrent.atomic.AtomicInteger(0)
        private val failedPages = java.util.concurrent.atomic.AtomicInteger(0)
        private val totalOcrBlocks = java.util.concurrent.atomic.AtomicInteger(0)
        private val totalDialog = java.util.concurrent.atomic.AtomicInteger(0)
        private val sumWidth = java.util.concurrent.atomic.AtomicLong(0)
        private val sumHeight = java.util.concurrent.atomic.AtomicLong(0)
        @Volatile private var firstError: String? = null

        fun done(): Int = doneCount.incrementAndGet()
        fun bubbles(n: Int) { totalBubbles.addAndGet(n) }
        fun failed() { failedPages.incrementAndGet() }
        fun loaded(w: Int, h: Int) {
            loadedPages.incrementAndGet()
            sumWidth.addAndGet(w.toLong())
            sumHeight.addAndGet(h.toLong())
        }
        fun result(r: eu.kanade.tachiyomi.ui.reader.translate.TranslateResult) {
            totalOcrBlocks.addAndGet(r.ocrBlocks)
            totalDialog.addAndGet(r.dialogCount)
            if (firstError == null) firstError = r.error
        }
        fun recordError(e: Exception) {
            if (firstError == null) {
                firstError = e.javaClass.simpleName + ": " + (e.message ?: "-")
            }
        }
        fun toast(total: Int): String {
            val loaded = loadedPages.get()
            val avgW = if (loaded > 0) sumWidth.get() / loaded else 0
            val avgH = if (loaded > 0) sumHeight.get() / loaded else 0
            return "Terjemah chapter: ${totalBubbles.get()} balon, " +
                "$loaded/$total halaman termuat " +
                "(gagal ${failedPages.get()}), bitmap rata-rata ${avgW}x$avgH, " +
                "OCR ${totalOcrBlocks.get()} blok, dialog ${totalDialog.get()}" +
                (firstError?.let { ", error: $it" } ?: "")
        }
    }

    /** Decodes a chapter page image from its stream or image URL. */
    private suspend fun loadPageBitmap(
        page: eu.kanade.tachiyomi.ui.reader.model.ReaderPage,
    ): Bitmap? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val bytes = page.stream?.invoke()?.use { it.readBytes() }
                ?: page.imageUrl?.let { url ->
                    val source = viewModel.getSource()
                    val request = okhttp3.Request.Builder().url(url)
                        .apply { source?.headers?.let { headers(it) } }
                        .build()
                    val client = (source?.client ?: okhttp3.OkHttpClient()).newBuilder()
                        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                        .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) response.body?.bytes() else null
                    }
                }
                ?: return@withContext null
            val bounds = android.graphics.BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 900) sample *= 2
            val options = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (e: Exception) {
            null
        }
    }

    /** Maps relative chapter bubbles onto the visible page view's rect. */
    private fun mapChapterBubbles(
        relative: List<TranslatedBubble>,
    ): List<TranslatedBubble>? {
        val pageRect = findVisiblePageRect() ?: return null
        return relative.map { bubble ->
            bubble.copy(
                rect = android.graphics.RectF(
                    pageRect.left + bubble.rect.left * pageRect.width(),
                    pageRect.top + bubble.rect.top * pageRect.height(),
                    pageRect.left + bubble.rect.right * pageRect.width(),
                    pageRect.top + bubble.rect.bottom * pageRect.height(),
                ),
            )
        }
    }

    /** Screen rect of the most-visible page image view, if any. */
    private fun findVisiblePageRect(): android.graphics.RectF? {
        val decor = window.decorView
        val decorLoc = IntArray(2).also { decor.getLocationOnScreen(it) }
        var best: android.graphics.RectF? = null
        var bestArea = 0f
        fun visit(view: android.view.View) {
            if (view.javaClass.name.contains("ReaderPageImageView") &&
                view.width > 0 && view.height > 0
            ) {
                val loc = IntArray(2).also { view.getLocationOnScreen(it) }
                val rect = android.graphics.RectF(
                    (loc[0] - decorLoc[0]).toFloat(),
                    (loc[1] - decorLoc[1]).toFloat(),
                    (loc[0] - decorLoc[0] + view.width).toFloat(),
                    (loc[1] - decorLoc[1] + view.height).toFloat(),
                )
                val visible = android.graphics.RectF(rect)
                val containsTop = rect.top <= decor.height * 0.25f && rect.bottom > decor.height * 0.25f
                if (containsTop && bestArea < Float.MAX_VALUE / 2) { bestArea = Float.MAX_VALUE / 2; best = rect }
                if (visible.intersect(
                        android.graphics.RectF(
                            0f, 0f, decor.width.toFloat(), decor.height.toFloat(),
                        ),
                    )
                ) {
                    val area = visible.width() * visible.height()
                    if (area > bestArea && bestArea < Float.MAX_VALUE / 2) {
                        bestArea = area
                        best = rect
                    }
                }
            }
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) visit(view.getChildAt(i))
            }
        }
        visit(decor)
        return best
    }

    /** v1.17: drop duplicate overlays (same bounds overlap or same text). */
    private fun dedupeBubbles(list: List<TranslatedBubble>): List<TranslatedBubble> {
        fun norm(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
        val kept = mutableListOf<TranslatedBubble>()
        for (b in list) {
            val dup = kept.any { k ->
                val inter = android.graphics.RectF(k.rect)
                val overlaps = inter.intersect(b.rect) &&
                    inter.width() * inter.height() >
                    0.30f * minOf(k.rect.width() * k.rect.height(), b.rect.width() * b.rect.height())
                val sameText = norm(k.translated) == norm(b.translated) ||
                    norm(k.original) == norm(b.original)
                val near = kotlin.math.abs(k.rect.centerX() - b.rect.centerX()) < 90f &&
                    kotlin.math.abs(k.rect.centerY() - b.rect.centerY()) < 90f
                overlaps || (sameText && near)
            }
            if (!dup) kept += b
        }
        return kept
    }

    private fun translateCurrentPage() {
        if (isTranslating) return
        // Hide the bars first so they are not part of the captured page.
        setMenuVisibility(false)
        hideProgressChip = true
        hideOverlayForCapture = true
        isTranslating = true
        val capturePage = (viewModel.state.value.currentPage - 1).coerceAtLeast(0)
        val pageRectAtCapture = findVisiblePageRect()
        lastCaptureScrollTop = pageRectAtCapture?.top
        lastCapturePageIndex = capturePage
        lifecycleScope.launch {
            delay(140)
            val full = captureWindow()
            hideProgressChip = false
            hideOverlayForCapture = false
            if (full == null) {
                isTranslating = false
                toast("Gagal mengambil gambar halaman")
                return@launch
            }
            // v1.16 speed: crop to the visible page area and shrink to
            // 720px wide before OCR; Latin-only fast path in PageTranslator.
            val cropLeft = (pageRectAtCapture?.left ?: 0f).toInt().coerceIn(0, full.width - 1)
            val cropTop = (pageRectAtCapture?.top ?: 0f).toInt().coerceIn(0, full.height - 1)
            val cropRight = (pageRectAtCapture?.right ?: full.width.toFloat()).toInt()
                .coerceIn(cropLeft + 1, full.width)
            val cropBottom = (pageRectAtCapture?.bottom ?: full.height.toFloat()).toInt()
                .coerceIn(cropTop + 1, full.height)
            var bitmap = Bitmap.createBitmap(
                full, cropLeft, cropTop, cropRight - cropLeft, cropBottom - cropTop,
            )
            var scaleBack = 1f
            if (bitmap.width > 720) {
                scaleBack = bitmap.width.toFloat() / 720f
                bitmap = Bitmap.createScaledBitmap(
                    bitmap, 720, (bitmap.height / scaleBack).toInt().coerceAtLeast(1), true,
                )
            }
            val result = try {
                PageTranslator.translatePage(bitmap, fastVisible = true)
            } catch (e: Exception) {
                null
            }
            isTranslating = false
            val bubbles = result?.bubbles.orEmpty().map { b ->
                b.copy(
                    rect = android.graphics.RectF(
                        cropLeft + b.rect.left * scaleBack,
                        cropTop + b.rect.top * scaleBack,
                        cropLeft + b.rect.right * scaleBack,
                        cropTop + b.rect.bottom * scaleBack,
                    ),
                )
            }
            if (bubbles.isEmpty()) {
                // v1.16: no dialog on this screenful is normal, not an
                // error. Only surface the diagnostic toast for real
                // failures (OCR exception / capture failure).
                if (result?.error != null || lastCaptureRoute.contains("gagal")) {
                    toast(
                        "Terjemah gagal: " + (result?.diagnostic ?: "error") +
                            " tangkap=$lastCaptureRoute",
                    )
                }
                if (capturePageIndex == capturePage) {
                    captureBubbles = emptyList()
                    capturePageIndex = -1
                    captureAnchorTop = null
                }
            } else if (capturePage ==
                (viewModel.state.value.currentPage - 1).coerceAtLeast(0)
            ) {
                // v1.17: merge with previous capture of same page (shifted
                // into the new anchor frame) instead of replacing, so
                // bubbles above/below stay translated while scrolling.
                val newAnchor = findVisiblePageRect()?.top
                val oldAnchor = captureAnchorTop
                val previous = if (capturePageIndex == capturePage && oldAnchor != null && newAnchor != null) {
                    val dy = newAnchor - oldAnchor
                    captureBubbles.map { b ->
                        b.copy(rect = android.graphics.RectF(b.rect.left, b.rect.top + dy, b.rect.right, b.rect.bottom + dy))
                    }
                } else {
                    emptyList()
                }
                captureBubbles = dedupeBubbles(bubbles + previous)
                capturePageIndex = capturePage
                captureAnchorTop = newAnchor
                translatedBubbles = captureBubbles
                translatedBubblesPage = capturePage
            }
        }
    }

    private var lastCaptureRoute: String = "-"

    private suspend fun captureWindow(): Bitmap? {
        val decor = window.decorView
        if (decor.width <= 0 || decor.height <= 0) return null
        // View-draw is PRIMARY: PixelCopy errors out on Zule's Vivo
        // (Android 11) - diagnostic toast v1.7 "error tangkap=PixelCopy".
        // Page image views (WebtoonStripImageView strips,
        // SubsamplingScaleImageView tiles, PhotoView) draw their bitmaps
        // in onDraw, so a software canvas gets the real page. Hardware
        // layers can come out blank in a software canvas, so image views
        // are switched to a software layer just for the capture.
        val drawn = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(drawn)
        canvas.drawColor(android.graphics.Color.BLACK)
        val switched = mutableListOf<Pair<android.view.View, Int>>()
        fun forceSoftware(view: android.view.View) {
            val name = view.javaClass.name
            if (view.layerType == android.view.View.LAYER_TYPE_HARDWARE &&
                (name.contains("ImageView") || name.contains("PhotoView"))
            ) {
                switched += view to view.layerType
                view.setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
            }
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) forceSoftware(view.getChildAt(i))
            }
        }
        try {
            forceSoftware(decor)
            decor.draw(canvas)
        } catch (e: Exception) {
            // fall through to PixelCopy below
        } finally {
            switched.forEach { (view, type) -> view.setLayerType(type, null) }
        }
        if (!isNearUniform(drawn)) {
            lastCaptureRoute = "draw"
            return drawn
        }
        // Draw came out blank: PixelCopy as last resort only.
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        val copied = try {
            kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { continuation ->
                PixelCopy.request(
                    window,
                    bitmap,
                    { result ->
                        if (continuation.isActive) {
                            continuation.resume(result == PixelCopy.SUCCESS)
                        }
                    },
                    Handler(Looper.getMainLooper()),
                )
            }
        } catch (e: Exception) {
            false
        }
        lastCaptureRoute = if (copied && !isNearUniform(bitmap)) {
            "draw kosong->PixelCopy"
        } else {
            "draw+PixelCopy gagal"
        }
        return if (copied && !isNearUniform(bitmap)) bitmap else drawn
    }

    /** True when sampled pixels are (nearly) one colour: blank capture. */
    private fun isNearUniform(bitmap: Bitmap): Boolean {
        val colors = HashSet<Int>()
        val stepX = maxOf(1, bitmap.width / 24)
        val stepY = maxOf(1, bitmap.height / 24)
        var x = 0
        while (x < bitmap.width) {
            var y = 0
            while (y < bitmap.height) {
                colors.add(bitmap.getPixel(x, y))
                if (colors.size > 8) return false
                y += stepY
            }
            x += stepX
        }
        return true
    }

    /**
     * Sets the visibility of the menu according to [visible].
     */
    private fun setMenuVisibility(visible: Boolean) {
        viewModel.showMenus(visible)
        if (visible) {
            // The end of the last chapter shows it too
            isAutoScrolling = false
            windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        } else if (readerPreferences.fullscreen.get()) {
            windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /**
     * Called from the presenter when a manga is ready. Used to instantiate the appropriate viewer.
     */
    private fun updateViewer() {
        val prevViewer = viewer
        val readingMode = viewModel.getMangaReadingMode()
        settingsViewModel.setViewerReadingMode(ReadingMode.fromPreference(readingMode))
        val newViewer = ReadingMode.toViewer(readingMode, this)

        setOrientation(viewModel.getMangaOrientation())

        // Destroy previous viewer if there was one
        prevViewer?.destroy()
        viewerFlow.value = newViewer

        if (readerPreferences.showReadingMode.get()) {
            showReadingModeToast(viewModel.getMangaReadingMode())
        }

        isLoadingViewer = true
    }

    private fun navigateUp() {
        if (isTaskRoot) {
            openMangaScreen()
            finish()
        } else {
            onBackPressedDispatcher.onBackPressed()
        }
    }

    private fun openMangaScreen() {
        viewModel.manga?.id?.let { id ->
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    action = Constants.SHORTCUT_MANGA
                    putExtra(Constants.MANGA_EXTRA, id)
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
        }
    }

    private fun openChapterInWebView() {
        val manga = viewModel.manga ?: return
        val source = viewModel.getSource() ?: return
        assistUrl?.let {
            val intent = WebViewActivity.newIntent(this@ReaderActivity, it, source.id, manga.title)
            startActivity(intent)
        }
    }

    private fun openChapterInBrowser() {
        assistUrl?.let {
            openInBrowser(it.toUri(), forceDefaultBrowser = false)
        }
    }

    private fun shareChapter() {
        assistUrl?.let {
            startActivityOrToast(it.toUri().toShareIntent(this, type = "text/plain"))
        }
    }

    private fun showReadingModeToast(mode: Int) {
        try {
            readingModeToast?.cancel()
            readingModeToast = toast(ReadingMode.fromPreference(mode).stringRes)
        } catch (_: ArrayIndexOutOfBoundsException) {
            logcat(LogPriority.ERROR) { "Unknown reading mode: $mode" }
        }
    }

    /**
     * Called from the presenter whenever a new [viewerChapters] have been set. It delegates the
     * method to the current viewer, but also set the subtitle on the toolbar, and
     * hides or disables the reader prev/next buttons if there's a prev or next chapter
     */
    private fun setChapters(viewerChapters: ViewerChapters) {
        isLoadingViewer = false
        viewer?.setChapters(viewerChapters)

        lifecycleScope.launch(Dispatchers.IO) {
            viewModel.getChapterUrl()?.let { url ->
                assistUrl = url
            }
        }
    }

    /**
     * Called from the presenter if the initial load couldn't load the pages of the chapter. In
     * this case the activity is closed and a toast is shown to the user.
     */
    private fun setInitialChapterError(error: Throwable) {
        logcat(LogPriority.ERROR, error)
        finish()
        toast(error.message)
    }

    /**
     * Moves the viewer to the given page [index]. It does nothing if the viewer is null or the
     * page is not found.
     */
    private fun moveToPageIndex(index: Int) {
        val viewer = this.viewer ?: return
        val currentChapter = viewModel.state.value.currentChapter ?: return
        val page = currentChapter.pages?.getOrNull(index) ?: return
        viewer.moveToPage(page)
    }

    /**
     * Tells the presenter to load the next chapter and mark it as active. The progress dialog
     * should be automatically shown.
     */
    private fun loadNextChapter() {
        lifecycleScope.launch {
            viewModel.loadNextChapter()
            moveToPageIndex(0)
        }
    }

    /**
     * Tells the presenter to load the previous chapter and mark it as active. The progress dialog
     * should be automatically shown.
     */
    private fun loadPreviousChapter() {
        lifecycleScope.launch {
            viewModel.loadPreviousChapter()
            moveToPageIndex(0)
        }
    }

    /**
     * Called from the viewer whenever a [page] is marked as active. It updates the values of the
     * bottom menu and delegates the change to the presenter.
     */
    fun onPageSelected(page: ReaderPage) {
        viewModel.onPageSelected(page)
    }

    /**
     * Called from the viewer whenever a [page] is long clicked. A bottom sheet with a list of
     * actions to perform is shown.
     */
    fun onPageLongTap(page: ReaderPage) {
        viewModel.openPageDialog(page)
    }

    /**
     * Called from the viewer when the given [chapter] should be preloaded. It should be called when
     * the viewer is reaching the beginning or end of a chapter or the transition page is active.
     */
    fun requestPreloadChapter(chapter: ReaderChapter) {
        lifecycleScope.launch(Dispatchers.IO) { viewModel.preload(chapter) }
    }

    /**
     * Called from the viewer to toggle the visibility of the menu. It's implemented on the
     * viewer because each one implements its own touch and key events.
     */
    fun toggleMenu() {
        setMenuVisibility(!viewModel.state.value.menuVisible)
    }

    /**
     * Called from the viewer to show the menu.
     */
    fun showMenu() {
        if (!viewModel.state.value.menuVisible) {
            setMenuVisibility(true)
        }
    }

    /**
     * Called from the viewer to hide the menu.
     */
    fun hideMenu() {
        if (viewModel.state.value.menuVisible) {
            setMenuVisibility(false)
        }
    }

    /**
     * Called from the presenter when a page is ready to be shared. It shows Android's default
     * sharing tool.
     */
    private fun onShareImageResult(uri: Uri, page: ReaderPage) {
        val manga = viewModel.manga ?: return
        val chapter = page.chapter.chapter

        val intent = uri.toShareIntent(
            context = applicationContext,
            message = stringResource(MR.strings.share_page_info, manga.title, chapter.name, page.number),
        )
        startActivityOrToast(intent)
    }

    private fun onCopyImageResult(uri: Uri) {
        val clipboardManager = applicationContext.getSystemService<ClipboardManager>() ?: return
        val clipData = ClipData.newUri(applicationContext.contentResolver, "", uri)
        clipboardManager.setPrimaryClip(clipData)
    }

    /**
     * Called from the presenter when a page is saved or fails. It shows a message or logs the
     * event depending on the [result].
     */
    private fun onSaveImageResult(result: ReaderViewModel.SaveImageResult) {
        when (result) {
            is ReaderViewModel.SaveImageResult.Success -> {
                toast(MR.strings.picture_saved)
            }
            is ReaderViewModel.SaveImageResult.Error -> {
                logcat(LogPriority.ERROR, result.error)
            }
        }
    }

    /**
     * Called from the presenter when a page is set as cover or fails. It shows a different message
     * depending on the [result].
     */
    private fun onSetAsCoverResult(result: ReaderViewModel.SetAsCoverResult) {
        toast(
            when (result) {
                Success -> MR.strings.cover_updated
                AddToLibraryFirst -> MR.strings.notification_first_add_to_library
                Error -> MR.strings.notification_cover_update_failed
            },
        )
    }

    /**
     * Forces the user preferred [orientation] on the activity.
     */
    private fun setOrientation(orientation: Int) {
        val newOrientation = ReaderOrientation.fromPreference(orientation)
        if (newOrientation.flag != requestedOrientation) {
            requestedOrientation = newOrientation.flag
        }
    }

    /**
     * Sets the brightness of the screen. Range is [-75, 100].
     * From -75 to -1 the minimum brightness is used, and the overlay darkens further.
     * From 1 to 100 it sets that value as brightness.
     * 0 sets system brightness.
     */
    private fun setWindowBrightness(value: Int) {
        // Calculate and set reader brightness.
        val readerBrightness = when {
            value > 0 -> {
                value / 100f
            }
            value < 0 -> {
                0.01f
            }
            else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        window.attributes = window.attributes.apply { screenBrightness = readerBrightness }
    }
}

private fun viewerColorFilter(grayscale: Boolean, invertedColors: Boolean): ColorFilter? {
    if (!grayscale && !invertedColors) return null
    val matrix = ColorMatrix()
    if (invertedColors) {
        matrix *= ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }
    if (grayscale) {
        matrix *= ColorMatrix().apply { setToSaturation(0f) }
    }
    return ColorFilter.colorMatrix(matrix)
}

private const val NANOS_PER_SECOND = 1_000_000_000f
