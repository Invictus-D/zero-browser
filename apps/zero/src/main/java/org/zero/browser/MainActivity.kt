package org.zero.browser

import org.wpewebkit.wpeview.WebsiteDataType

import android.app.Activity
import android.Manifest
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import androidx.activity.result.contract.ActivityResultContracts
import org.wpewebkit.wpeview.WPECallback
import com.google.android.material.bottomnavigation.BottomNavigationView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import org.wpewebkit.wpeview.WebContext
import org.wpewebkit.wpeview.WebView
import org.wpewebkit.wpeview.WebViewClient


class MainActivity : AppCompatActivity() {

    private var currentThemeContext: android.content.Context? = null

    private fun themedContext(): android.content.Context = currentThemeContext ?: this

    private fun resolveNightMode(key: String?): Int = when (key) {
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }

    private fun isDarkModeActive(themeKey: String? = null): Boolean {
        val key = themeKey ?: getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getString("theme_mode", "system")
        return when (key) {
            "light" -> false
            "dark" -> true
            else -> (applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
    }

    private fun refreshThemeContext(themeKey: String? = null) {
        val dark = isDarkModeActive(themeKey)
        val nightBits = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val config = Configuration(resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightBits
        }
        val themed = android.view.ContextThemeWrapper(this, R.style.ZeroBrowserTheme).apply {
            applyOverrideConfiguration(config)
        }
        currentThemeContext = com.google.android.material.color.DynamicColors.wrapContextIfAvailable(themed)
    }

    private fun themedColor(attribute: Int, fallbackRes: Int): Int {
        val ctx = themedContext()
        return com.google.android.material.color.MaterialColors.getColor(
            ctx,
            attribute,
            ctx.resources.getColor(fallbackRes, ctx.theme)
        )
    }

    private fun createTransparentIconButton(
        iconRes: Int,
        tint: Int,
        contentDescriptionText: String,
        onClick: (View) -> Unit
    ): ImageButton {
        val outValue = android.util.TypedValue()
        val hasRipple = themedContext().theme.resolveAttribute(
            android.R.attr.selectableItemBackgroundBorderless,
            outValue,
            true
        )
        return ImageButton(this).apply {
            setImageResource(iconRes)
            imageTintList = android.content.res.ColorStateList.valueOf(tint)
            scaleType = ImageView.ScaleType.CENTER
            if (hasRipple) {
                setBackgroundResource(outValue.resourceId)
            } else {
                background = null
            }
            contentDescription = contentDescriptionText
            setPadding(0, 0, 0, 0)
            setOnClickListener { onClick(it) }
        }
    }

    private data class DownloadItem(
        val fileName: String,
        val mimeType: String,
        val sourceUrl: String,
        var received: Long = 0,
        var total: Long = -1,
        var status: String = "Downloading",
        var fileUri: android.net.Uri? = null,
        var task: org.wpewebkit.wpeview.WPEDownload? = null,
        var statusView: TextView? = null,
        var progressView: android.widget.ProgressBar? = null,
        var lastHistorySavedBytes: Long = 0,
        val privateBrowsing: Boolean = false,
        var temporaryFile: java.io.File? = null,
        @Volatile var privateSessionEnded: Boolean = false,
        @Volatile var savingUri: android.net.Uri? = null
    )

    private val downloadItems = mutableListOf<DownloadItem>()
    private data class HttpsFirstUpgrade(val originalHttpUrl: String)
    private data class BrowserHistoryEntry(
        val url: String,
        val title: String,
        val visitedAt: Long
    )

    private data class BrowserBookmark(
        val url: String,
        val title: String,
        val createdAt: Long
    )


    private val adblockRulesLock = Any()
    private val adblockExecutor =
        java.util.concurrent.Executors.newSingleThreadExecutor()
    private val adblockHandler =
        android.os.Handler(android.os.Looper.getMainLooper())

    @Volatile
    private var adblockRulesFuture:
        java.util.concurrent.CompletableFuture<Pair<java.io.File, Long>>? = null
    @Volatile
    private var adblockRulesSourceStamp: Long = Long.MIN_VALUE


    private var pendingFileChooserCallback: WPECallback<Array<String>>? = null
    private var pendingFileChooserView: WebView? = null
    private val uploadFilesByTab = mutableMapOf<WebView, MutableList<java.io.File>>()

    private var pendingWebsitePermissionRequest:
        org.wpewebkit.wpeview.WPEPermissionRequest? = null
    private var pendingWebsitePermissionView: WebView? = null
    private var pendingWebsitePermissionDialog: androidx.appcompat.app.AlertDialog? = null
    private var locationPermissionInFlight = false

    private var pendingNotificationPermissionRequest:
        org.wpewebkit.wpeview.WPEPermissionRequest? = null
    private var pendingNotificationPermissionView: WebView? = null
    private var pendingNotificationPermissionDialog: androidx.appcompat.app.AlertDialog? = null
    private var notificationPermissionInFlight = false
    private var launchedLocationPermissionRequest: org.wpewebkit.wpeview.WPEPermissionRequest? = null
    private var launchedLocationPermissionView: WebView? = null
    private var launchedNotificationPermissionRequest: org.wpewebkit.wpeview.WPEPermissionRequest? = null
    private var launchedNotificationPermissionView: WebView? = null

    private var pendingMediaPermissionRequest: org.wpewebkit.wpeview.WPEPermissionRequest? = null
    private var pendingMediaPermissionView: WebView? = null
    private var pendingMediaPermissionDialog: androidx.appcompat.app.AlertDialog? = null
    private var mediaPermissionInFlight = false
    private var launchedMediaPermissionRequest: org.wpewebkit.wpeview.WPEPermissionRequest? = null
    private var launchedMediaPermissionView: WebView? = null

    private val pendingHttpAuthDialogs =
        mutableMapOf<WebViewClient.HttpAuthHandler, androidx.appcompat.app.AlertDialog>()
    private var activeSslErrorDialog: androidx.appcompat.app.AlertDialog? = null
    private val jsDialogCountsByTab = mutableMapOf<WebView, Int>()
    private val jsDialogSuppressedTabs = mutableSetOf<WebView>()
    private val safeBrowsingBypassedHosts = mutableSetOf<String>()
    private val privacySessionSeed: Int =
        (java.security.SecureRandom().nextInt() and 0x7fffffff).let { if (it == 0) 0x5A17C931 else it }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationPermissionInFlight = false
            val request = launchedNotificationPermissionRequest
            val view = launchedNotificationPermissionView
            launchedNotificationPermissionRequest = null
            launchedNotificationPermissionView = null
            val isCurrent = request != null &&
                pendingNotificationPermissionRequest === request &&
                pendingNotificationPermissionView === view
            if (pendingNotificationPermissionRequest === request) {
                pendingNotificationPermissionRequest = null
                pendingNotificationPermissionView = null
                pendingNotificationPermissionDialog = null
            }

            if (request != null) {
                if (isCurrent && granted && view != null && view in tabs &&
                    view !in privateTabs && !isFinishing && !isDestroyed
                ) {
                    setWebsiteNotificationPermission(request.origin.toString(), true)
                    request.grant(arrayOf(
                        org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_NOTIFICATIONS
                    ))
                } else {
                    request.deny()
                }
            }
        }

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            locationPermissionInFlight = false
            val request = launchedLocationPermissionRequest
            val view = launchedLocationPermissionView
            launchedLocationPermissionRequest = null
            launchedLocationPermissionView = null
            val isCurrent = request != null &&
                pendingWebsitePermissionRequest === request &&
                pendingWebsitePermissionView === view
            if (pendingWebsitePermissionRequest === request) {
                pendingWebsitePermissionRequest = null
                pendingWebsitePermissionView = null
                pendingWebsitePermissionDialog = null
            }

            if (request != null) {
                if (isCurrent && granted && view != null && view in tabs &&
                    view !in privateTabs && !isFinishing && !isDestroyed
                ) {
                    setWebsiteLocationPermission(request.origin.toString(), true)
                    request.grant(arrayOf(
                        org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_LOCATION
                    ))
                } else {
                    request.deny()
                }
            }
        }

    private val mediaPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            mediaPermissionInFlight = false
            val request = launchedMediaPermissionRequest
            val view = launchedMediaPermissionView
            launchedMediaPermissionRequest = null
            launchedMediaPermissionView = null
            val isCurrent = request != null &&
                pendingMediaPermissionRequest === request &&
                pendingMediaPermissionView === view
            if (pendingMediaPermissionRequest === request) {
                pendingMediaPermissionRequest = null
                pendingMediaPermissionView = null
                pendingMediaPermissionDialog = null
            }

            if (request != null) {
                val permissions = BrowserMediaPermissionPolicy.requiredAndroidPermissions(
                    request.resources.toSet()
                )
                val granted = permissions.isNotEmpty() && permissions.all { permission ->
                    results[permission] == true ||
                        checkSelfPermission(permission) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                if (isCurrent && granted && view != null && view in tabs &&
                    view !in privateTabs && !isFinishing && !isDestroyed
                ) {
                    request.grant(request.resources)
                } else {
                    request.deny()
                }
            }
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = pendingFileChooserCallback
            val owner = pendingFileChooserView
            pendingFileChooserCallback = null
            pendingFileChooserView = null

            if (callback != null) {
                val data = result.data
                val uris = linkedSetOf<android.net.Uri>()

                if (result.resultCode == Activity.RESULT_OK && data != null) {
                    data.clipData?.let { clip ->
                        for (index in 0 until clip.itemCount) {
                            clip.getItemAt(index).uri?.let { uris.add(it) }
                        }
                    }
                    data.data?.let { uris.add(it) }
                }

                if (uris.isEmpty() || owner == null) {
                    callback.onResult(null)
                } else {
                    Thread {
                        val copiedFiles = mutableListOf<java.io.File>()
                        val copyError = runCatching {
                            if (uris.size > 50) {
                                throw java.io.IOException("Select no more than 50 files at once")
                            }
                            var totalBytes = 0L
                            uris.forEach { uri ->
                                val copied = copyUploadToPrivateFile(uri, owner)
                                copiedFiles.add(copied)
                                totalBytes += copied.length()
                                if (totalBytes > 200L * 1024L * 1024L) {
                                    throw java.io.IOException("Combined upload selection exceeds 200 MB")
                                }
                            }
                        }.exceptionOrNull()

                        runOnUiThread {
                            when {
                                copyError != null -> {
                                    copiedFiles.forEach { it.delete() }
                                    Toast.makeText(
                                        this,
                                        "Could not read selected file",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    callback.onResult(null)
                                }
                                isFinishing || isDestroyed || owner !in tabs -> {
                                    copiedFiles.forEach { it.delete() }
                                    callback.onResult(null)
                                }
                                else -> {
                                    uploadFilesByTab.getOrPut(owner) { mutableListOf() }
                                        .addAll(copiedFiles)
                                    callback.onResult(copiedFiles.map { it.absolutePath }.toTypedArray())
                                }
                            }
                        }
                    }.start()
                }
            }
        }

    private fun copyUploadToPrivateFile(
        uri: android.net.Uri,
        owner: WebView
    ): java.io.File {
        val directory = java.io.File(
            java.io.File(cacheDir, "uploads"),
            System.identityHashCode(owner).toString()
        )
        if (!directory.exists() && !directory.mkdirs()) {
            throw java.io.IOException("Cannot create temporary upload directory")
        }

        var displayName: String? = null
        contentResolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                displayName = cursor.getString(0)
            }
        }

        val safeName = (displayName ?: "upload")
            .substringAfterLast('/')
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .take(150)
            .ifBlank { "upload" }
        val destination = java.io.File(
            directory,
            "${java.util.UUID.randomUUID()}-$safeName"
        )

        try {
            contentResolver.openInputStream(uri)?.use { input ->
                destination.outputStream().buffered().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var totalBytes = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        totalBytes += count
                        if (totalBytes > 100L * 1024L * 1024L) {
                            throw java.io.IOException("Selected file exceeds the 100 MB upload limit")
                        }
                        output.write(buffer, 0, count)
                    }
                }
            } ?: throw java.io.IOException("Cannot open selected file")
            return destination
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }

    private fun cancelPendingRequestsForTab(view: WebView) {
        jsDialogCountsByTab.remove(view)
        jsDialogSuppressedTabs.remove(view)
        if (pendingFileChooserView === view) {
            val callback = pendingFileChooserCallback
            pendingFileChooserCallback = null
            pendingFileChooserView = null
            callback?.onResult(null)
        }

        if (pendingWebsitePermissionView === view) {
            val request = pendingWebsitePermissionRequest
            pendingWebsitePermissionRequest = null
            pendingWebsitePermissionView = null
            pendingWebsitePermissionDialog?.dismiss()
            pendingWebsitePermissionDialog = null
            request?.deny()
        }

        if (pendingNotificationPermissionView === view) {
            val request = pendingNotificationPermissionRequest
            pendingNotificationPermissionRequest = null
            pendingNotificationPermissionView = null
            pendingNotificationPermissionDialog?.dismiss()
            pendingNotificationPermissionDialog = null
            request?.deny()
        }

        if (pendingMediaPermissionView === view) {
            val request = pendingMediaPermissionRequest
            pendingMediaPermissionRequest = null
            pendingMediaPermissionView = null
            pendingMediaPermissionDialog?.dismiss()
            pendingMediaPermissionDialog = null
            request?.deny()
        }
    }

    private fun cleanupUploadsForTab(view: WebView) {
        uploadFilesByTab.remove(view)?.forEach { it.delete() }
        java.io.File(
            java.io.File(cacheDir, "uploads"),
            System.identityHashCode(view).toString()
        ).deleteRecursively()
    }

    private fun cleanupFilterForTab(view: WebView) {
        java.io.File(
            filesDir,
            "adblock/filter-${System.identityHashCode(view)}"
        ).deleteRecursively()
    }

    private var downloadDialog: android.app.Dialog? = null
    private var downloadListContainer: LinearLayout? = null
    private var findDialog: android.app.Dialog? = null
    private var findTarget: WebView? = null


    private lateinit var browser: WebView
    private lateinit var rootContainer: LinearLayout
    private lateinit var toolbar: LinearLayout
    private lateinit var searchBarShape: com.google.android.material.shape.MaterialShapeDrawable
    private var fullscreenView: WebView? = null
    private var fullscreenPreviousOrientation: Int? = null
    private val historyLock = Any()
    private val statsFlushRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            PrivacyDashboardStats.flushPending(prefs)
        }
    }
    private fun scheduleStatsFlush() {
        adblockHandler.removeCallbacks(statsFlushRunnable)
        adblockHandler.postDelayed(statsFlushRunnable, 1500L)
    }
    private val popupTabs = mutableSetOf<WebView>()
    private lateinit var pageContainer: FrameLayout
    private lateinit var contentFrame: FrameLayout
    private var toolbarCompact = false
    private var bottomNavRevealed = false
    private lateinit var addressBar: EditText
    private lateinit var addressBarContainer: LinearLayout
    private lateinit var urlCenterContainer: LinearLayout
    private lateinit var securityIndicator: ImageView
    private lateinit var pageProgress: android.widget.ProgressBar
    private var lastLoadingUiPageVisible: Boolean? = null
    private var lastLoadingUiIsLoading: Boolean? = null
    private var lastTabIconCount: Int = -1
    private lateinit var homeScreen: LinearLayout
    private lateinit var shortcutsContainer: LinearLayout
    private var homeSearchInput: EditText? = null
    private var topToolbarTargetVisible: Boolean = false
    private lateinit var navigationBar: BottomNavigationView
    private val navHistoryId = 1001
    private val navNewTabId = 1002
    private val navHomeId = 1003
    private val navTabsId = 1004
    private val navMenuId = 1005
    private lateinit var pageMenuButton: TextView
    private lateinit var reloadButton: ImageButton

    private val tabs = mutableListOf<WebView>()
    private val sslFailedTabs = mutableSetOf<WebView>()
    private val loadingTabs = mutableSetOf<WebView>()
    private val terminatedTabs = mutableSetOf<WebView>()
    private val lastProcessReloadAtMs = java.util.WeakHashMap<WebView, Long>()
    private val userStoppedTabs = mutableSetOf<WebView>()
    private val redirectChainState = java.util.WeakHashMap<WebView, Triple<Long, Int, String>>()
    private val privateTabs = mutableSetOf<WebView>()
    private val httpsFirstUpgrades = java.util.WeakHashMap<WebView, HttpsFirstUpgrade>()
    private val tabScrollPositions = java.util.WeakHashMap<WebView, Triple<String, Double, Double>>()
    private val tabIds = java.util.WeakHashMap<WebView, String>()
    private val offlineErrorByTab = java.util.WeakHashMap<WebView, Pair<String, Int>>()
    private var offlineErrorOverlay: LinearLayout? = null
    private var offlineIconView: ImageView? = null
    private var offlineTitleView: TextView? = null
    private var offlineSubtitleView: TextView? = null
    private var offlineCodeView: TextView? = null
    private var offlineRetryButton: com.google.android.material.button.MaterialButton? = null
    private var networkCallbackRegistered = false
    private val connectivityNetworkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) {
            retryActiveOfflineTabIfOnline()
        }

        override fun onCapabilitiesChanged(
            network: android.net.Network,
            capabilities: android.net.NetworkCapabilities
        ) {
            if (capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            ) {
                retryActiveOfflineTabIfOnline()
            }
        }
    }
    private val previewIoExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val tabPreviewCache = object : android.util.LruCache<String, android.graphics.Bitmap>(
        ((Runtime.getRuntime().maxMemory() / 1024L).toInt() / 8).coerceIn(4 * 1024, 16 * 1024)
    ) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }
    private var privateBrowserContext: WebContext? = null
    private val homeTabs = mutableSetOf<WebView>()
    private val audioPlayingTabs = mutableSetOf<WebView>()
    private var activeTabIndex = 0
    private var keyboardVisible = false
    private var addressSubmissionInProgress = false
    private var settingsDialogOpen = false
    private var activeSettingsDialog: android.app.Dialog? = null
    private var activePrivacySettingsDialog: android.app.Dialog? = null
    private var activeAboutDialog: android.app.Dialog? = null
    private var clearSessionOnExit = false
    private var isAppLocked = false
    private var isBiometricPromptShowing = false
    private var lastBackgroundedAtMs = 0L
    private var powerSaveReceiverRegistered = false
    private val powerSaveReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED &&
                !isFinishing && !isDestroyed
            ) {
                configurePreferred120HzDisplayMode()
            }
        }
    }

    private fun isPowerSaveMode(): Boolean {
        val pm = getSystemService(android.os.PowerManager::class.java) ?: return false
        return pm.isPowerSaveMode
    }

    private fun isLowRamOrSmallHeapDevice(): Boolean {
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return false
        return am.isLowRamDevice || am.memoryClass <= 128
    }

    private fun maxTabsForDevice(): Int {
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return 50
        return when {
            am.isLowRamDevice || am.memoryClass <= 128 -> 20
            am.memoryClass <= 256 -> 35
            else -> 50
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val savedTheme = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getString("theme_mode", "system")
        isAppLocked = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getBoolean("app_lock_enabled", false)
        AppCompatDelegate.setDefaultNightMode(resolveNightMode(savedTheme))
        refreshThemeContext(savedTheme)
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleBackNavigation()
                }
            }
        )
        val appCacheDir = cacheDir
        val appFilesDir = filesDir
        runPreviewIo {
            java.io.File(appCacheDir, "uploads").deleteRecursively()
            java.io.File(appCacheDir, "downloads").deleteRecursively()
            java.io.File(appFilesDir, "adblock").listFiles()
                ?.filter { it.isDirectory && it.name.startsWith("filter-") }
                ?.forEach { it.deleteRecursively() }
            SafeBrowsingPolicy.updateDynamicThreatHosts(FilterListUpdater.loadThreatHosts(this@MainActivity))
        }
        loadDownloadHistory()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        configurePreferred120HzDisplayMode()
        runCatching {
            val filter = android.content.IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(powerSaveReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(powerSaveReceiver, filter)
            }
            powerSaveReceiverRegistered = true
        }

        val app = application as ZeroBrowserApplication

        var scrollTouchStartX = 0f
        var scrollTouchStartY = 0f
        var scrollTrackingActive = false
        val root = object : LinearLayout(this) {
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                if (isBottomAddressBar() && ::browser.isInitialized &&
                    !addressBar.hasFocus() && fullscreenView == null
                ) {
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            val inToolbar = ::toolbar.isInitialized && toolbar.visibility == View.VISIBLE &&
                                event.rawY >= toolbar.top
                            scrollTrackingActive = !inToolbar
                            scrollTouchStartX = event.rawX
                            scrollTouchStartY = event.rawY
                        }
                        android.view.MotionEvent.ACTION_MOVE -> {
                            if (scrollTrackingActive) {
                                val dx = event.rawX - scrollTouchStartX
                                val dy = event.rawY - scrollTouchStartY
                                val threshold = 20.dp.toFloat()
                                if (kotlin.math.abs(dy) > threshold && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.2f) {
                                    if (browser in homeTabs) {
                                        if (dy < -threshold && !bottomNavRevealed) {
                                            bottomNavRevealed = true
                                            syncBottomChromeStyle(animate = true)
                                        } else if (dy > threshold && bottomNavRevealed) {
                                            bottomNavRevealed = false
                                            syncBottomChromeStyle(animate = true)
                                        }
                                    } else {
                                        if (dy < -threshold) {
                                            if (bottomNavRevealed) bottomNavRevealed = false
                                            if (!toolbarCompact) setToolbarCompact(true)
                                        } else if (dy > threshold) {
                                            var changed = false
                                            if (!bottomNavRevealed) {
                                                bottomNavRevealed = true
                                                changed = true
                                            }
                                            if (toolbarCompact) {
                                                setToolbarCompact(false)
                                            } else if (changed) {
                                                syncBottomChromeStyle(animate = true)
                                            }
                                        }
                                    }
                                    scrollTouchStartY = event.rawY
                                }
                            }
                        }
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                            scrollTrackingActive = false
                        }
                    }
                } else {
                    scrollTrackingActive = false
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(
                themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background)
            )
            fitsSystemWindows = false
            isFocusable = true
            isFocusableInTouchMode = true
        }
        rootContainer = root

        toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12.dp, 8.dp, 12.dp, 8.dp)
            setBackgroundColor(themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background))
            visibility = View.GONE
        }

        searchBarShape = com.google.android.material.shape.MaterialShapeDrawable(
            com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCornerSizes(20.dp.toFloat())
                .build()
        ).apply {
            fillColor = android.content.res.ColorStateList.valueOf(
                themedColor(
                    com.google.android.material.R.attr.colorSurfaceContainerHigh,
                    R.color.zero_surface
                )
            )
            strokeWidth = 0f
        }

        addressBarContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = searchBarShape
            clipToOutline = false
            elevation = 0f
            stateListAnimator = null
            setPadding(4.dp, 0, 4.dp, 0)
        }

        pageMenuButton = TextView(this).apply {
            text = "aA"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text))
            contentDescription = "Page menu"
            isClickable = true
            isFocusable = true
            setOnClickListener { showPageMenu(it) }
        }
        addressBarContainer.addView(
            pageMenuButton,
            LinearLayout.LayoutParams(44.dp, 46.dp)
        )

        urlCenterContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = false
        }

        securityIndicator = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(4.dp, 11.dp, 2.dp, 11.dp)
            imageTintList = android.content.res.ColorStateList.valueOf(
                themedColor(
                    com.google.android.material.R.attr.colorOnSurfaceVariant,
                    R.color.zero_hint
                )
            )
            visibility = View.GONE
            contentDescription = "Connection security"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setOnClickListener { showConnectionSecurityDetails() }
        }

        urlCenterContainer.addView(
            securityIndicator,
            LinearLayout.LayoutParams(24.dp, 46.dp)
        )

        addressBar = EditText(this).apply {
            hint = "Search or enter website"
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            textSize = 15.5f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text))
            setHintTextColor(themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint))
            background = null
            setPadding(4.dp, 0, 4.dp, 0)
        }
        attachDoubleTapDismiss(addressBar, isActive = { addressBar.hasFocus() }) {
            hideAddressBarKeyboard()
            clearAddressBarFocus()
        }

        fun updateAddressBarLayoutForFocus(focused: Boolean) {
            val onHome = ::browser.isInitialized && browser in homeTabs
            val barH = if (isBottomAddressBar()) 46.dp else 40.dp
            if (focused) {
                if (toolbarCompact) setToolbarCompact(false)
                pageMenuButton.visibility = View.GONE
                securityIndicator.visibility = View.GONE
                reloadButton.visibility = View.VISIBLE
                urlCenterContainer.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                addressBar.layoutParams = LinearLayout.LayoutParams(0, barH, 1f)
                addressBar.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            } else {
                pageMenuButton.visibility = if (onHome || toolbarCompact) View.GONE else View.VISIBLE
                reloadButton.visibility = if (onHome || toolbarCompact) View.GONE else View.VISIBLE
                urlCenterContainer.gravity = Gravity.CENTER
                addressBar.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    barH
                )
                addressBar.gravity = Gravity.CENTER_VERTICAL
                if (::browser.isInitialized) {
                    updateSecurityIndicator(browser, browser.url.orEmpty())
                }
            }
            updateAddressBarStartPadding()
            updateRightAddressButton()
            syncBottomChromeStyle(animate = false)
        }

        addressBar.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                if (addressBar.hasFocus()) updateRightAddressButton()
            }
        })

        val swipeSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        var swipeDownX = 0f
        var swipeDownY = 0f
        var swipeDragging = false
        var urlCenterDoubleTapDismissed = false
        val urlCenterDoubleTapDetector = android.view.GestureDetector(
            this,
            object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                    if (addressBar.hasFocus()) {
                        urlCenterDoubleTapDismissed = true
                        hideAddressBarKeyboard()
                        clearAddressBarFocus()
                        return true
                    }
                    return false
                }
            }
        )
        urlCenterContainer.setOnTouchListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                urlCenterDoubleTapDismissed = false
            }
            if (addressBar.hasFocus() || urlCenterDoubleTapDismissed) {
                urlCenterDoubleTapDetector.onTouchEvent(event)
                if (urlCenterDoubleTapDismissed) {
                    if (event.actionMasked == android.view.MotionEvent.ACTION_UP ||
                        event.actionMasked == android.view.MotionEvent.ACTION_CANCEL
                    ) {
                        urlCenterDoubleTapDismissed = false
                    }
                    return@setOnTouchListener true
                }
            }
            if (addressBar.hasFocus() || !::browser.isInitialized || browser in homeTabs) {
                if (event.actionMasked == android.view.MotionEvent.ACTION_UP) {
                    addressBar.requestFocus()
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                    imm?.showSoftInput(addressBar, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                }
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    swipeDownX = event.rawX
                    swipeDownY = event.rawY
                    swipeDragging = false
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - swipeDownX
                    val dy = event.rawY - swipeDownY
                    if (!swipeDragging && kotlin.math.abs(dx) > swipeSlop && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.3f) {
                        swipeDragging = true
                    }
                    if (swipeDragging) {
                        addressBarContainer.translationX = dx.coerceIn(-48.dp.toFloat(), 48.dp.toFloat())
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    val dx = event.rawX - swipeDownX
                    addressBarContainer.animate().translationX(0f).setDuration(150L).start()
                    if (swipeDragging && event.actionMasked == android.view.MotionEvent.ACTION_UP) {
                        val threshold = 48.dp.toFloat()
                        if (dx < -threshold) {
                            if (activeTabIndex + 1 < tabs.size) {
                                switchToTab(activeTabIndex + 1)
                            } else {
                                createNewTab(isPrivate = browser in privateTabs)
                            }
                        } else if (dx > threshold && activeTabIndex > 0) {
                            switchToTab(activeTabIndex - 1)
                        }
                    } else if (!swipeDragging && event.actionMasked == android.view.MotionEvent.ACTION_UP) {
                        if (toolbarCompact) {
                            bottomNavRevealed = false
        setToolbarCompact(false)
                        }
                        addressBar.requestFocus()
                        val imm = getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                        imm?.showSoftInput(addressBar, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    }
                    swipeDragging = false
                    true
                }
                else -> false
            }
        }

        addressBar.setOnFocusChangeListener { _, focused ->
            updateAddressBarLayoutForFocus(focused)
            if (focused) {
                prefetchConfiguredSearchEngineHost()
            }
            if (::browser.isInitialized && browser !in homeTabs) {
                if (focused) {
                    val currentUrl = browser.url.orEmpty()
                    if (currentUrl.isNotBlank()) {
                        addressBar.setText(currentUrl)
                        addressBar.selectAll()
                        addressBar.post {
                            if (addressBar.hasFocus()) addressBar.selectAll()
                        }
                    }
                } else if (!addressSubmissionInProgress) {
                    showCleanUrlInAddressBar(browser)
                }
            }
        }

        urlCenterContainer.addView(
            addressBar,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 46.dp)
        )
        addressBarContainer.addView(
            urlCenterContainer,
            LinearLayout.LayoutParams(0, 46.dp, 1f)
        )

        reloadButton = ImageButton(this).apply {
            setImageResource(R.drawable.ic_browser_reload)
            imageTintList = android.content.res.ColorStateList.valueOf(
                themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
            )
            scaleType = ImageView.ScaleType.CENTER
            background = null
            contentDescription = "Reload page"
            setPadding(0, 0, 0, 0)

            setOnClickListener {
                if (addressBar.hasFocus()) {
                    addressBar.text.clear()
                    return@setOnClickListener
                }
                if (pageProgress.visibility == View.VISIBLE &&
                    pageProgress.progress < 100
                ) {
                    userStoppedTabs.add(browser)
                    browser.stopLoading()
                    loadingTabs.remove(browser)
                    updateLoadingUi()
                } else if (browser.visibility == View.VISIBLE) {
                    userStoppedTabs.remove(browser)
                    browser.reload()
                }
            }
        }

        addressBarContainer.addView(
            reloadButton,
            LinearLayout.LayoutParams(44.dp, 46.dp)
        )

        toolbar.addView(
            addressBarContainer,
            LinearLayout.LayoutParams(0, 50.dp, 1f)
        )

        pageProgress = android.widget.ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = 0
            isIndeterminate = false
            progressTintList = android.content.res.ColorStateList.valueOf(
                themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent)
            )
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(
                themedColor(com.google.android.material.R.attr.colorSurfaceVariant, R.color.zero_surface)
            )
            visibility = View.GONE
        }

        homeScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        shortcutsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24.dp, 28.dp, 24.dp, 28.dp)
        }
        val homeScrollView = android.widget.ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                shortcutsContainer,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.CENTER
                }
            )
        }
        homeScreen.addView(
            homeScrollView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        )
        // Populate saved frequent sites and privacy hero immediately when the homepage is created.
        refreshHomeShortcuts()

        pageContainer = FrameLayout(this)

        pageContainer.addView(
            homeScreen,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        browser = createBrowserTab()
        tabs.add(browser)
        homeTabs.add(browser)

        pageContainer.addView(
            browser,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val offlineOverlay = buildOfflineErrorOverlay()
        offlineErrorOverlay = offlineOverlay
        pageContainer.addView(
            offlineOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        runCatching {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            cm?.registerDefaultNetworkCallback(connectivityNetworkCallback)
            networkCallbackRegistered = cm != null
        }

        root.addView(toolbar)
        root.addView(
            pageProgress,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                2.dp
            )
        )

        contentFrame = FrameLayout(this).apply {
            addView(
                pageContainer,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        root.addView(
            contentFrame,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        navigationBar = BottomNavigationView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                46.dp
            )
            val surfaceColor = themedColor(
                com.google.android.material.R.attr.colorSurface,
                R.color.zero_background
            )
            val primaryColor = themedColor(
                com.google.android.material.R.attr.colorPrimary,
                R.color.zero_accent
            )
            val secondaryTextColor = themedColor(
                com.google.android.material.R.attr.colorOnSurfaceVariant,
                R.color.zero_hint
            )
            background = android.graphics.drawable.ColorDrawable(surfaceColor)
            elevation = 0f
            labelVisibilityMode = BottomNavigationView.LABEL_VISIBILITY_UNLABELED
            isItemHorizontalTranslationEnabled = false
            isItemActiveIndicatorEnabled = false
            itemIconSize = 22.dp
            itemIconTintList = android.content.res.ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_checked),
                    intArrayOf()
                ),
                intArrayOf(primaryColor, secondaryTextColor)
            )
            setItemRippleColor(
                android.content.res.ColorStateList.valueOf(
                    androidx.core.graphics.ColorUtils.setAlphaComponent(primaryColor, 20)
                )
            )
            minimumHeight = 46.dp
            setPadding(8.dp, 0, 8.dp, 0)

            menu.add(android.view.Menu.NONE, navHistoryId, 0, "History")
                .setIcon(R.drawable.ic_menu_history)
                .contentDescription = "History"
            menu.add(android.view.Menu.NONE, navNewTabId, 1, "New tab")
                .setIcon(R.drawable.ic_nav_add)
                .contentDescription = "New tab"
            menu.add(android.view.Menu.NONE, navHomeId, 2, "Home")
                .setIcon(R.drawable.ic_nav_home)
                .contentDescription = "Home & Bookmarks"
            menu.add(android.view.Menu.NONE, navTabsId, 3, "Tabs 1")
                .setIcon(createTabCountIconDrawable(1))
                .contentDescription = "Open tabs"
            menu.add(android.view.Menu.NONE, navMenuId, 4, "Menu")
                .setIcon(R.drawable.ic_nav_menu)
                .contentDescription = "Browser menu"
            menu.setGroupCheckable(android.view.Menu.NONE, true, false)
            menu.findItem(navHomeId)?.isChecked = true
        }

        root.addView(
            navigationBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                46.dp
            )
        )
        applyAddressBarPosition()

        setContentView(root)

        val initialNightMode = isDarkModeActive()

        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !initialNightMode
            isAppearanceLightNavigationBars = !initialNightMode
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safeInsets = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout()
            )
            val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = imeInsets.bottom > 0
            if (imeVisible != keyboardVisible) {
                keyboardVisible = imeVisible
                syncNavigationBarVisibility()
            }
            view.setPadding(
                safeInsets.left,
                safeInsets.top,
                safeInsets.right,
                maxOf(safeInsets.bottom, imeInsets.bottom)
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)

        restoreBrowserSession()
        if (::browser.isInitialized) {
            prepareAndInstallAdblockForTab(browser)
            prefetchConfiguredSearchEngineHost()
        }
        handleWebsiteNotificationIntent(intent)

        root.viewTreeObserver.addOnGlobalLayoutListener {
            val visibleFrame = android.graphics.Rect()
            root.getWindowVisibleDisplayFrame(visibleFrame)
            val keyboardNowVisible = root.rootView.height - visibleFrame.height() > 180.dp

            if (keyboardNowVisible != keyboardVisible) {
                keyboardVisible = keyboardNowVisible
                syncNavigationBarVisibility()
            }
        }

        updateNavigationButtons()

        if (savedInstanceState?.getBoolean("settings_dialog_open") == true) {
            root.post { if (!isFinishing && !isDestroyed) showSettings() }
        }

        navigationBar.setOnItemSelectedListener { item ->
            animateNavigationItem(item.itemId)
            when (item.itemId) {
                navHistoryId -> {
                    showHistory()
                    false
                }
                navNewTabId -> {
                    createNewTab(isPrivate = ::browser.isInitialized && browser in privateTabs)
                    false
                }
                navHomeId -> {
                    if (::browser.isInitialized && browser in homeTabs) {
                        showBookmarks()
                    } else {
                        showHome()
                        updateNavigationButtons()
                    }
                    true
                }
                navTabsId -> {
                    showTabSwitcher()
                    false
                }
                navMenuId -> {
                    showBrowserMenu()
                    false
                }
                else -> false
            }
        }

        addressBar.setOnEditorActionListener { _, actionId, event ->
            val isSubmitAction = actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_SEND ||
                actionId == EditorInfo.IME_ACTION_NEXT
            val isEnterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER ||
                event?.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            if (isSubmitAction || isEnterKey) {
                if (!isSubmitAction && event?.action != KeyEvent.ACTION_DOWN) {
                    return@setOnEditorActionListener true
                }
                addressSubmissionInProgress = true
                val navigated: Boolean
                try {
                    navigated = navigate()
                    clearAddressBarFocus()
                } finally {
                    addressSubmissionInProgress = false
                }
                if (navigated && ::browser.isInitialized && browser !in homeTabs) {
                    showCleanUrlInAddressBar(browser)
                }
                hideAddressBarKeyboard()
                true
            } else {
                false
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("settings_dialog_open", settingsDialogOpen)
        super.onSaveInstanceState(outState)
    }

    private fun mobileUserAgent(): String {
        // Brave/Chromium Reduced User-Agent: masks real Android version and device model
        // to prevent passive device fingerprinting while preserving site compatibility.
        return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }

    private fun desktopUserAgent(): String {
        // A conventional desktop Chromium UA makes the desktop request explicit
        // without advertising an obsolete Safari build.
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    private fun mobileWebKitUserAgent(): String {
        return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/18.2 Mobile Safari/605.1.15"
    }

    private fun desktopWebKitUserAgent(): String {
        return "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/18.2 Safari/605.1.15"
    }

    private fun applyDesktopSite(tab: WebView, enabled: Boolean, url: String? = tab.url) {
        val desired = BrowserUrlResolver.selectUserAgent(
            url = url,
            desktopSite = enabled,
            mobileDefaultUa = mobileUserAgent(),
            desktopDefaultUa = desktopUserAgent(),
            mobileWebKitUa = mobileWebKitUserAgent(),
            desktopWebKitUa = desktopWebKitUserAgent()
        )
        if (tab.settings.userAgentString != desired) {
            tab.settings.userAgentString = desired
        }
    }

    private fun applyPageZoom(tab: WebView) {
        val zoom = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getInt("page_zoom", 100)
        tab.settings.textZoom = zoom
    }

    private fun showPageZoom() {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val surface = themedColor(
            com.google.android.material.R.attr.colorSurface,
            R.color.zero_background
        )
        val container = themedColor(
            com.google.android.material.R.attr.colorSurfaceContainer,
            R.color.zero_surface
        )
        val onSurface = themedColor(
            com.google.android.material.R.attr.colorOnSurface,
            R.color.zero_text
        )
        val onVariant = themedColor(
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            R.color.zero_hint
        )
        val primary = themedColor(
            com.google.android.material.R.attr.colorPrimary,
            R.color.zero_accent
        )
        val currentZoom = prefs.getInt("page_zoom", 100).coerceIn(75, 200)

        val dialog = android.app.Dialog(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp, 20.dp, 24.dp, 20.dp)
            setBackground(
                com.google.android.material.shape.MaterialShapeDrawable(
                    com.google.android.material.shape.ShapeAppearanceModel.builder()
                        .setAllCorners(com.google.android.material.shape.RoundedCornerTreatment())
                        .setAllCornerSizes(28.dp.toFloat())
                        .build()
                ).apply {
                    fillColor = android.content.res.ColorStateList.valueOf(surface)
                }
            )
        }

        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headingText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        headingText.addView(TextView(this).apply {
            text = "Page zoom"
            textSize = 21f
            typeface = android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL
            )
            setTextColor(onSurface)
        })
        headingText.addView(TextView(this).apply {
            text = "Adjust the text size on all open tabs"
            textSize = 13f
            setTextColor(onVariant)
            setPadding(0, 3.dp, 0, 0)
        })
        heading.addView(headingText, LinearLayout.LayoutParams(0, -2, 1f))
        val resetButton = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.borderlessButtonStyle
        ).apply {
            text = "Reset"
            isAllCaps = false
            setTextColor(primary)
            insetTop = 0
            insetBottom = 0
            minimumHeight = 40.dp
            setPadding(8.dp, 0, 8.dp, 0)
        }
        heading.addView(resetButton)
        content.addView(heading)

        val preview = TextView(this).apply {
            text = "Aa"
            textSize = 42f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL
            )
            setTextColor(onSurface)
            background = com.google.android.material.shape.MaterialShapeDrawable(
                com.google.android.material.shape.ShapeAppearanceModel.builder()
                    .setAllCorners(com.google.android.material.shape.RoundedCornerTreatment())
                    .setAllCornerSizes(20.dp.toFloat())
                    .build()
            ).apply {
                fillColor = android.content.res.ColorStateList.valueOf(container)
            }
            setPadding(16.dp, 16.dp, 16.dp, 16.dp)
        }
        content.addView(preview, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 112.dp
        ).apply {
            topMargin = 22.dp
        })

        val valueLabel = TextView(this).apply {
            text = "$currentZoom%"
            textSize = 32f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL
            )
            setTextColor(primary)
            setPadding(0, 18.dp, 0, 4.dp)
        }
        content.addView(valueLabel)

        val scaleLabel = TextView(this).apply {
            text = "75%                                         200%"
            textSize = 12f
            setTextColor(onVariant)
        }
        content.addView(scaleLabel)

        val seekBar = android.widget.SeekBar(this).apply {
            max = 125
            progress = currentZoom - 75
            progressTintList = android.content.res.ColorStateList.valueOf(primary)
            thumbTintList = android.content.res.ColorStateList.valueOf(primary)
        }
        content.addView(seekBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 44.dp
        ))

        val presets = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 8.dp, 0, 4.dp)
        }
        val presetValues = listOf(75, 90, 100, 110, 125, 150, 175, 200)
        presetValues.forEach { value ->
            val button = com.google.android.material.button.MaterialButton(
                this, null,
                if (value == currentZoom) {
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                } else {
                    com.google.android.material.R.attr.borderlessButtonStyle
                }
            ).apply {
                text = if (value == 100) "100" else value.toString()
                textSize = 10f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minimumHeight = 36.dp
                insetTop = 0
                insetBottom = 0
                setPadding(5.dp, 0, 5.dp, 0)
                setTextColor(if (value == currentZoom) primary else onVariant)
                setOnClickListener {
                    seekBar.progress = value - 75
                }
            }
            presets.addView(button, LinearLayout.LayoutParams(0, 40.dp, 1f))
        }
        content.addView(presets)

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 16.dp, 0, 0)
        }
        footer.addView(TextView(this).apply {
            text = "Changes apply instantly"
            textSize = 12f
            setTextColor(onVariant)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val doneButton = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonStyle
        ).apply {
            text = "Done"
            isAllCaps = false
            insetTop = 0
            insetBottom = 0
            setOnClickListener { dialog.dismiss() }
        }
        footer.addView(doneButton)
        content.addView(footer)

        fun applyZoom(value: Int) {
            val zoom = value.coerceIn(75, 200)
            valueLabel.text = "$zoom%"
            preview.textSize = (42f * zoom / 100f).coerceIn(28f, 72f)
            presetValues.forEachIndexed { index, preset ->
                val button = presets.getChildAt(index) as? com.google.android.material.button.MaterialButton
                    ?: return@forEachIndexed
                button.setTextColor(if (preset == zoom) primary else onVariant)
                button.strokeColor = android.content.res.ColorStateList.valueOf(
                    if (preset == zoom) primary else android.graphics.Color.TRANSPARENT
                )
            }
            prefs.edit().putInt("page_zoom", zoom).apply()
            tabs.forEach { it.settings.textZoom = zoom }
        }

        seekBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                applyZoom(75 + progress)
            }
            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
        })
        resetButton.setOnClickListener {
            seekBar.progress = 25
        }

        dialog.setContentView(content)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels - 32.dp).coerceAtLeast(280.dp),
            android.view.WindowManager.LayoutParams.WRAP_CONTENT
        )
    }

    private fun websiteLocationPermission(origin: String): Boolean? {
        val prefs = getSharedPreferences("zero_website_permissions", MODE_PRIVATE)
        val key = "location:$origin"
        return if (prefs.contains(key)) prefs.getBoolean(key, false) else null
    }

    private fun setWebsiteLocationPermission(origin: String, allowed: Boolean) {
        getSharedPreferences("zero_website_permissions", MODE_PRIVATE)
            .edit()
            .putBoolean("location:$origin", allowed)
            .apply()
    }

    private fun websiteNotificationPermission(origin: String): Boolean? {
        val prefs = getSharedPreferences("zero_website_permissions", MODE_PRIVATE)
        val key = "notifications:$origin"
        return if (prefs.contains(key)) prefs.getBoolean(key, false) else null
    }

    private fun setWebsiteNotificationPermission(origin: String, allowed: Boolean) {
        getSharedPreferences("zero_website_permissions", MODE_PRIVATE)
            .edit()
            .putBoolean("notifications:$origin", allowed)
            .apply()
        (application as ZeroBrowserApplication).refreshNotificationPermissions()
    }

    private fun websiteMediaPermission(origin: String, resource: String): Boolean? {
        val prefix = when (resource) {
            org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_CAMERA -> "camera"
            org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_MICROPHONE -> "microphone"
            else -> return null
        }
        val prefs = getSharedPreferences("zero_website_permissions", MODE_PRIVATE)
        val key = "$prefix:$origin"
        return if (prefs.contains(key)) prefs.getBoolean(key, false) else null
    }

    private fun setWebsiteMediaPermission(
        origin: String,
        resources: Set<String>,
        allowed: Boolean
    ) {
        val editor = getSharedPreferences("zero_website_permissions", MODE_PRIVATE).edit()
        resources.forEach { resource ->
            val prefix = when (resource) {
                org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_CAMERA -> "camera"
                org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_MICROPHONE -> "microphone"
                else -> null
            }
            if (prefix != null) editor.putBoolean("$prefix:$origin", allowed)
        }
        editor.apply()
    }

    private fun hasAndroidMediaPermissions(resources: Set<String>): Boolean {
        val permissions = BrowserMediaPermissionPolicy.requiredAndroidPermissions(resources)
        return permissions.isNotEmpty() && permissions.all { permission ->
            checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    private fun launchAndroidMediaPermissionRequest(
        view: WebView,
        request: org.wpewebkit.wpeview.WPEPermissionRequest,
        permissions: List<String>
    ) {
        if (mediaPermissionInFlight || permissions.isEmpty()) {
            request.deny()
            return
        }
        pendingMediaPermissionRequest = request
        pendingMediaPermissionView = view
        mediaPermissionInFlight = true
        launchedMediaPermissionRequest = request
        launchedMediaPermissionView = view
        try {
            mediaPermissionLauncher.launch(permissions.toTypedArray())
        } catch (_: Exception) {
            mediaPermissionInFlight = false
            launchedMediaPermissionRequest = null
            launchedMediaPermissionView = null
            if (pendingMediaPermissionRequest === request) {
                pendingMediaPermissionRequest = null
                pendingMediaPermissionView = null
                pendingMediaPermissionDialog = null
            }
            request.deny()
        }
    }

    private fun requestWebsiteMediaPermission(
        view: WebView,
        request: org.wpewebkit.wpeview.WPEPermissionRequest
    ) {
        val resources = request.resources.toSet()
        val mediaResources = setOf(
            org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_CAMERA,
            org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_MICROPHONE
        )
        if (resources.isEmpty() || !mediaResources.containsAll(resources) ||
            view !in tabs || view in privateTabs || mediaPermissionInFlight
        ) {
            request.deny()
            return
        }

        val origin = request.origin.toString()
        val decisions = resources.associateWith { resource ->
            websiteMediaPermission(origin, resource)
        }
        if (BrowserMediaPermissionPolicy.isExplicitlyBlocked(decisions)) {
            request.deny()
            return
        }
        if (BrowserMediaPermissionPolicy.isExplicitlyAllowed(decisions)) {
            if (hasAndroidMediaPermissions(resources)) {
                request.grant(request.resources)
            } else {
                launchAndroidMediaPermissionRequest(
                    view,
                    request,
                    BrowserMediaPermissionPolicy.requiredAndroidPermissions(resources)
                )
            }
            return
        }

        pendingMediaPermissionDialog?.dismiss()
        pendingMediaPermissionDialog = null
        pendingMediaPermissionRequest?.deny()
        pendingMediaPermissionRequest = request
        pendingMediaPermissionView = view

        val host = request.origin.host ?: origin
        val labels = resources.mapNotNull { resource ->
            when (resource) {
                org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_CAMERA -> "camera"
                org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_MICROPHONE -> "microphone"
                else -> null
            }
        }.joinToString(" and ")
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Media permission")
            .setMessage("$host wants to use your $labels.")
            .setPositiveButton("Allow") { _, _ ->
                if (pendingMediaPermissionRequest !== request ||
                    pendingMediaPermissionView !== view ||
                    view !in tabs || view in privateTabs ||
                    isFinishing || isDestroyed
                ) {
                    request.deny()
                    return@setPositiveButton
                }
                setWebsiteMediaPermission(origin, resources, true)
                pendingMediaPermissionRequest = null
                pendingMediaPermissionView = null
                pendingMediaPermissionDialog = null
                if (hasAndroidMediaPermissions(resources)) {
                    request.grant(request.resources)
                } else {
                    launchAndroidMediaPermissionRequest(
                        view,
                        request,
                        BrowserMediaPermissionPolicy.requiredAndroidPermissions(resources)
                    )
                }
            }
            .setNegativeButton("Block") { _, _ ->
                if (pendingMediaPermissionRequest === request) {
                    setWebsiteMediaPermission(origin, resources, false)
                    pendingMediaPermissionRequest = null
                    pendingMediaPermissionView = null
                    pendingMediaPermissionDialog = null
                }
                request.deny()
            }
            .setOnCancelListener {
                if (pendingMediaPermissionRequest === request) {
                    pendingMediaPermissionRequest = null
                    pendingMediaPermissionView = null
                    pendingMediaPermissionDialog = null
                    request.deny()
                }
            }
            .create()

        pendingMediaPermissionDialog = dialog
        dialog.show()
    }

    private fun requestWebsiteNotificationPermission(
        view: WebView,
        request: org.wpewebkit.wpeview.WPEPermissionRequest
    ) {
        if (view !in tabs || view in privateTabs || notificationPermissionInFlight) {
            request.deny()
            return
        }

        val origin = request.origin.toString()
        when (websiteNotificationPermission(origin)) {
            false -> {
                request.deny()
                return
            }
            true -> {
                if (hasAndroidNotificationPermission()) {
                    request.grant(arrayOf(
                        org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_NOTIFICATIONS
                    ))
                    return
                }
                pendingNotificationPermissionRequest = request
                pendingNotificationPermissionView = view
                try {
                    notificationPermissionInFlight = true
                    launchedNotificationPermissionRequest = request
                    launchedNotificationPermissionView = view
                    notificationPermissionLauncher.launch(
                        Manifest.permission.POST_NOTIFICATIONS
                    )
                } catch (_: Exception) {
                    notificationPermissionInFlight = false
                    pendingNotificationPermissionRequest = null
                    pendingNotificationPermissionView = null
                    request.deny()
                }
                return
            }
            null -> Unit
        }

        pendingNotificationPermissionDialog?.dismiss()
        pendingNotificationPermissionDialog = null
        pendingNotificationPermissionRequest?.deny()
        pendingNotificationPermissionRequest = request
        pendingNotificationPermissionView = view

        val host = request.origin.host ?: origin
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Notification permission")
            .setMessage("$host wants to show notifications.")
            .setPositiveButton("Allow") { _, _ ->
                if (
                    pendingNotificationPermissionRequest !== request ||
                    pendingNotificationPermissionView !== view ||
                    view !in tabs || view in privateTabs ||
                    isFinishing || isDestroyed
                ) {
                    request.deny()
                    return@setPositiveButton
                }
                if (hasAndroidNotificationPermission()) {
                    setWebsiteNotificationPermission(origin, true)
                    pendingNotificationPermissionRequest = null
                    pendingNotificationPermissionView = null
                    pendingNotificationPermissionDialog = null
                    request.grant(arrayOf(
                        org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_NOTIFICATIONS
                    ))
                } else {
                    try {
                        notificationPermissionInFlight = true
                        launchedNotificationPermissionRequest = request
                        launchedNotificationPermissionView = view
                        notificationPermissionLauncher.launch(
                            Manifest.permission.POST_NOTIFICATIONS
                        )
                    } catch (_: Exception) {
                        notificationPermissionInFlight = false
                        pendingNotificationPermissionRequest = null
                        pendingNotificationPermissionView = null
                        pendingNotificationPermissionDialog = null
                        request.deny()
                    }
                }
            }
            .setNegativeButton("Block") { _, _ ->
                if (pendingNotificationPermissionRequest === request) {
                    setWebsiteNotificationPermission(origin, false)
                    pendingNotificationPermissionRequest = null
                    pendingNotificationPermissionView = null
                    pendingNotificationPermissionDialog = null
                }
                request.deny()
            }
            .setOnCancelListener {
                if (pendingNotificationPermissionRequest === request) {
                    pendingNotificationPermissionRequest = null
                    pendingNotificationPermissionView = null
                    pendingNotificationPermissionDialog = null
                    request.deny()
                }
            }
            .create()

        pendingNotificationPermissionDialog = dialog
        dialog.show()
    }

    private fun handleWebsiteNotificationIntent(intent: android.content.Intent?) {
        if (intent?.action != ACTION_OPEN_WEBSITE_NOTIFICATION) return

        val id = intent.getIntExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, 0)
        val url = intent.getStringExtra(
            NotificationActionReceiver.EXTRA_NOTIFICATION_URL
        )?.takeIf { it.isNotBlank() }

        if (id != 0) NotificationActionReceiver.click(id)

        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull()
        if (uri == null ||
            (uri.scheme != "http" && uri.scheme != "https") ||
            uri.host.isNullOrBlank()
        ) return

        val origin = uri.buildUpon()
            .path("")
            .clearQuery()
            .fragment(null)
            .build()
            .toString()
            .trimEnd('/')

        val existingIndex = tabs.indexOfFirst { tab ->
            tab !in privateTabs &&
                runCatching {
                    val tabUri = android.net.Uri.parse(tab.url)
                    tabUri.scheme == uri.scheme &&
                        tabUri.host.equals(uri.host, ignoreCase = true) &&
                        tabUri.port == uri.port
                }.getOrDefault(false)
        }
        if (existingIndex >= 0) {
            switchToTab(existingIndex)
        } else {
            if (createNewTab()) {
                openUrlInTab(browser, origin)
            }
        }
    }

    private fun ensureWebsiteNotificationChannel() {
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            val channel = android.app.NotificationChannel(
                "website_notifications",
                "Website notifications",
                android.app.NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications sent by websites in Zero Browser"
            }
            getSystemService(android.app.NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun displayWebsiteNotification(
        view: WebView,
        notification: org.wpewebkit.wpeview.WPENotification
    ) {
        if (view in privateTabs ||
            !hasAndroidNotificationPermission() ||
            !androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()
        ) {
            notification.close()
            return
        }

        ensureWebsiteNotificationChannel()

        val id = NotificationActionReceiver.register(notification)
        val origin = notification.origin.toString()

        val openIntent = android.content.Intent(this, MainActivity::class.java).apply {
            action = ACTION_OPEN_WEBSITE_NOTIFICATION
            data = android.net.Uri.parse("zero-notification://open/$id")
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, id)
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_URL, origin)
        }

        val contentPendingIntent = android.app.PendingIntent.getActivity(
            this,
            id,
            openIntent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                android.app.PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = android.content.Intent(
            this,
            NotificationActionReceiver::class.java
        ).apply {
            action = NotificationActionReceiver.ACTION_DISMISS
            data = android.net.Uri.parse("zero-notification://dismiss/$id")
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, id)
        }

        val deletePendingIntent = android.app.PendingIntent.getBroadcast(
            this,
            id,
            dismissIntent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                android.app.PendingIntent.FLAG_IMMUTABLE
        )

        val builder = androidx.core.app.NotificationCompat.Builder(
            this,
            "website_notifications"
        )
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(notification.title)
            .setContentText(notification.body)
            .setStyle(
                androidx.core.app.NotificationCompat.BigTextStyle()
                    .bigText(notification.body)
            )
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(deletePendingIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(notification.replaced != null)

        try {
            androidx.core.app.NotificationManagerCompat.from(this).notify(id, builder.build())
        } catch (error: SecurityException) {
            NotificationActionReceiver.remove(notification)
            notification.close()
        }
    }

    private companion object {
        const val ACTION_OPEN_WEBSITE_NOTIFICATION =
            "org.zero.browser.OPEN_WEBSITE_NOTIFICATION"
    }

    private fun hasAndroidNotificationPermission(): Boolean {
        return android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun hasAndroidLocationPermission(): Boolean {
        return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun createBrowserTab(isPrivate: Boolean = false): WebView {
        val app = application as ZeroBrowserApplication
        val context = if (isPrivate) {
            privateBrowserContext ?: WebContext(this, false, true).also {
                val trackingEnabled = getSharedPreferences(
                    "zero_browser_settings", MODE_PRIVATE
                ).getBoolean("tracking_prevention_enabled", true)
                it.setTrackingPreventionEnabled(trackingEnabled)
                app.applyCookiePolicy(it)
                app.applyLanguagePolicy(it)
                privateBrowserContext = it
            }
        } else {
            app.browserContext
        }

        return WebView(this, context).also {
            tabIds[it] = java.util.UUID.randomUUID().toString()
            configureBrowserTab(it, isPrivate)
        }
    }

    private fun currentAdblockSourceStamp(): Long {
        val directory = java.io.File(filesDir, "adblock")
        val files = FilterListUpdater.rawFilterFiles(this) +
            listOf(java.io.File(directory, "active-blocklist.json"))
        return files.fold(17L) { stamp, file ->
            (stamp * 31L) + file.lastModified() + file.length()
        }
    }

    private fun recordAdblockBlocked(category: Int) {
        val statCategory = when (category) {
            1 -> ShieldStatCategory.SCRIPTS_TRACKERS
            2 -> ShieldStatCategory.COOKIES
            3 -> ShieldStatCategory.TRACKING_PARAMS
            else -> ShieldStatCategory.ADS
        }
        PrivacyDashboardStats.queueIncrement(statCategory)
        scheduleStatsFlush()
    }

    private fun applyAdblockPolicyToTab(view: WebView, overrideUrl: String? = null) {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val shieldOverride = SiteShieldPolicy.loadOverride(
            getSharedPreferences(SiteShieldPolicy.PREFS_NAME, MODE_PRIVATE),
            overrideUrl ?: view.url
        )
        val adblockEnabled = SiteShieldPolicy.effectiveAdblock(
            prefs.getBoolean("adblock_enabled", true),
            shieldOverride
        )
        val scriptBlockEnabled = prefs.getBoolean("adblock_script_blocking_enabled", true)
        val cosmeticEnabled = prefs.getBoolean("adblock_cosmetic_enabled", true)
        val cookieBlockEnabled = prefs.getBoolean("adblock_cookie_blocking_enabled", true)
        val aggressiveAdblock = prefs.getString("adblock_mode", "standard") == "aggressive"

        view.setAdblockPolicy(
            adblockEnabled,
            scriptBlockEnabled,
            cosmeticEnabled,
            cookieBlockEnabled,
            aggressiveAdblock
        )
        view.setAdblockBlockedListener { category, _ ->
            recordAdblockBlocked(category)
        }
        if (!adblockEnabled) {
            view.removeContentFilter("zero-browser-adblock")
        } else {
            prepareAndInstallAdblockForTab(view)
        }
    }

    private fun applyAdblockPolicyToAllTabs() {
        tabs.toList().forEach { tab ->
            applyAdblockPolicyToTab(tab)
        }
    }

    private fun refreshAdblockRulesForOpenTabs() {
        val currentStamp = currentAdblockSourceStamp()
        val shouldRefresh = synchronized(adblockRulesLock) {
            val future = adblockRulesFuture
            future == null ||
                adblockRulesSourceStamp != currentStamp ||
                (future.isDone && (future.isCompletedExceptionally || future.isCancelled))
        }
        if (!shouldRefresh) return

        synchronized(adblockRulesLock) {
            adblockRulesFuture = null
            adblockRulesSourceStamp = Long.MIN_VALUE
        }

        tabs.toList().forEach { tab ->
            applyAdblockPolicyToTab(tab)
            prepareAndInstallAdblockForTab(tab)
        }
    }

    private fun ensureBundledBlocklistFile(directory: java.io.File): java.io.File {
        val target = java.io.File(directory, "bundled-blocklist.json")
        if (!target.isFile || target.length() == 0L) {
            val tmp = java.io.File(directory, "bundled-blocklist.json.tmp")
            assets.open("adblock/blocklist.json").use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            tmp.renameTo(target)
        }
        return target
    }

    private fun prepareAndInstallAdblockForTab(view: WebView) {
        val adblockEnabled = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getBoolean("adblock_enabled", true)
        if (!adblockEnabled) return

        val sourceStamp = currentAdblockSourceStamp()
        val future = synchronized(adblockRulesLock) {
            if (adblockRulesFuture != null && adblockRulesSourceStamp != sourceStamp) {
                adblockRulesFuture = null
            }
            adblockRulesFuture ?: java.util.concurrent.CompletableFuture.supplyAsync(
                java.util.function.Supplier {
                    val adblockDir = java.io.File(filesDir, "adblock")
                    if (!adblockDir.exists()) adblockDir.mkdirs()

                    val rawFiles = FilterListUpdater.rawFilterFiles(this)
                    val engineCache = java.io.File(adblockDir, "engine.dat")
                    if (rawFiles.isNotEmpty()) {
                        val initialized = WebView.initAdblockEngineFromFiles(
                            rawFiles.map { it.absolutePath }.toTypedArray(),
                            engineCache.absolutePath
                        )
                        android.util.Log.i(
                            "ZeroBrowser",
                            "Rust adblock engine initialized=$initialized from ${rawFiles.size} filter files"
                        )
                    }

                    val activeFilterFile = java.io.File(adblockDir, "active-blocklist.json")
                    val downloadedRaw = java.io.File(adblockDir, "raw")
                        .listFiles()
                        ?.any { it.isFile && it.length() > 0 } == true

                    val jsonFile = if (activeFilterFile.isFile && activeFilterFile.length() > 2) {
                        activeFilterFile
                    } else if (downloadedRaw && rawFiles.isNotEmpty()) {
                        val generated = WebView.convertAdblockFilesToJson(
                            rawFiles.map { it.absolutePath }.toTypedArray(),
                            activeFilterFile.absolutePath
                        )
                        if (!generated.isNullOrBlank() && activeFilterFile.isFile) {
                            activeFilterFile
                        } else {
                            ensureBundledBlocklistFile(adblockDir)
                        }
                    } else {
                        ensureBundledBlocklistFile(adblockDir)
                    }

                    jsonFile to sourceStamp
                },
                adblockExecutor
            ).also {
                adblockRulesFuture = it
                adblockRulesSourceStamp = sourceStamp
            }
        }

        future.whenComplete { result, error ->
            adblockHandler.post {
                if (isFinishing || isDestroyed || view !in tabs) return@post
                if (sourceStamp != currentAdblockSourceStamp()) return@post
                if (error != null || result == null) {
                    synchronized(adblockRulesLock) {
                        if (adblockRulesFuture === future) {
                            adblockRulesFuture = null
                            adblockRulesSourceStamp = Long.MIN_VALUE
                        }
                    }
                    android.util.Log.e("ZeroBrowser", "Adblock preparation failed", error)
                } else {
                    installAdblockRulesForTab(view, result.first, result.second)
                    triggerInitialFilterDownloadIfNeeded()
                }
            }
        }
    }

    @Volatile
    private var initialFilterDownloadTriggered = false

    private fun triggerInitialFilterDownloadIfNeeded() {
        if (initialFilterDownloadTriggered) return
        val rawDir = java.io.File(filesDir, "adblock/raw")
        val hasDownloadedLists = rawDir.listFiles()?.any { it.isFile && it.length() > 0 } == true
        if (hasDownloadedLists) {
            initialFilterDownloadTriggered = true
            return
        }
        initialFilterDownloadTriggered = true
        val appContext = applicationContext
        adblockExecutor.execute {
            runCatching {
                FilterListUpdater.update(appContext)
            }.onSuccess {
                adblockHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        refreshAdblockRulesForOpenTabs()
                    }
                }
            }.onFailure { err ->
                android.util.Log.w("ZeroBrowser", "Initial background filter update deferred", err)
            }
        }
    }

    private fun installAdblockRulesForTab(
        view: WebView,
        jsonFile: java.io.File,
        sourceStamp: Long
    ) {
        if (view !in tabs || isFinishing || isDestroyed) return
        val adblockDir = java.io.File(filesDir, "adblock")
        val hasCompiledRustEngine = java.io.File(adblockDir, "engine.dat").let { it.isFile && it.length() > 0L }
        if (hasCompiledRustEngine) {
            // Let the Rust ZeroWebExtension engine handle all network blocking so
            // Standard/Aggressive modes, script/cookie policies, and Privacy Dashboard
            // stats stay 100% accurate instead of being silently dropped by WebKit's filter.
            view.removeContentFilter("zero-browser-adblock")
            return
        }
        try {
            val storeDirectory = java.io.File(filesDir, "adblock/compiled-store")
            if (!storeDirectory.exists() && !storeDirectory.mkdirs()) {
                throw IllegalStateException("Cannot create filter storage")
            }
            val filterId = "zero-browser-adblock"
            val stampFile = java.io.File(storeDirectory, ".stamp")
            val cachedStamp = runCatching { stampFile.readText(Charsets.UTF_8).toLongOrNull() }.getOrNull()

            if (cachedStamp == sourceStamp &&
                java.io.File(storeDirectory, filterId).exists()
            ) {
                view.loadCachedContentFilter(storeDirectory.absolutePath, filterId) { loaded ->
                    if (loaded) {
                        android.util.Log.i("ZeroBrowser", "Loaded cached adblock filter ($sourceStamp)")
                    } else if (view in tabs && !isFinishing && !isDestroyed) {
                        view.installContentFilterFromFile(
                            storeDirectory.absolutePath,
                            filterId,
                            jsonFile.absolutePath
                        ) { success ->
                            if (success) {
                                runCatching { stampFile.writeText(sourceStamp.toString(), Charsets.UTF_8) }
                            }
                        }
                    }
                }
            } else {
                view.installContentFilterFromFile(
                    storeDirectory.absolutePath,
                    filterId,
                    jsonFile.absolutePath
                ) { success ->
                    if (success && view in tabs && !isFinishing && !isDestroyed) {
                        runCatching { stampFile.writeText(sourceStamp.toString(), Charsets.UTF_8) }
                        android.util.Log.i("ZeroBrowser", "Adblock filter installed (stamp $sourceStamp)")
                    } else if (!view.isAttachedToWindow || view !in tabs) {
                        cleanupFilterForTab(view)
                    } else {
                        android.util.Log.e("ZeroBrowser", "Adblock filter installation failed")
                    }
                }
            }
        } catch (error: Exception) {
            android.util.Log.e("ZeroBrowser", "Ad Blocker unavailable", error)
        }
    }

    private fun applyWebRtcAndDnsSettings(tab: WebView) {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val mode = WebRtcPrivacyPolicy.normalizeMode(
            prefs.getString("webrtc_policy", null),
            prefs.getBoolean("block_webrtc_enabled", true)
        )
        val enableWebRtc = mode != WebRtcPrivacyPolicy.MODE_BLOCK
        tab.settings.setWebRTCEnabled(enableWebRtc)
        tab.settings.setMediaStreamEnabled(enableWebRtc)
    }

    private fun disposePrivateBrowserContext() {
        clearPrivateDownloads()
        val context = privateBrowserContext ?: return
        privateBrowserContext = null
        val allTypes = java.util.EnumSet.allOf(
            org.wpewebkit.wpeview.WebsiteDataType::class.java
        )
        runCatching { context.clearFavicons() }
        runCatching {
            context.clearWebsiteData(allTypes) {
                runCatching { context.clearTrackingPreventionData { runCatching { context.destroy() } } }
                    .onFailure { runCatching { context.destroy() } }
            }
        }.onFailure {
            runCatching { context.destroy() }
        }
    }

    private fun configureBrowserTab(view: WebView, isPrivate: Boolean = view in privateTabs) {
        view.apply {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                importantForAutofill = if (isPrivate) {
                    View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                } else {
                    View.IMPORTANT_FOR_AUTOFILL_AUTO
                }
            }
            applyJavaScriptSetting(this, getUrl())

            val desktopEnabled = getSharedPreferences(
                "zero_browser_settings", MODE_PRIVATE
            ).getBoolean("desktop_site", false)
            applyDesktopSite(this, desktopEnabled)
            applyPageZoom(this)

            // Keep WebKit's same-origin and local-file boundaries enforced.
            // Normal browser settings must never relax these protections.
            getSettings().setAllowFileAccessFromFileURLs(false)
            getSettings().setAllowUniversalAccessFromFileURLs(false)
            getSettings().setDisableWebSecurity(false)
            getSettings().setDeveloperExtrasEnabled(false)
            val blockPersonalizedLearning = getSharedPreferences(
                "zero_browser_settings", MODE_PRIVATE
            ).getBoolean("block_personalized_learning", true)
            getSettings().setPersonalizedLearningEnabled(!isPrivate && !blockPersonalizedLearning)
            getSettings().setAutofillMode(
                if (isPrivate) org.wpewebkit.wpeview.WebSettings.AUTOFILL_FILL_ONLY
                else org.wpewebkit.wpeview.WebSettings.AUTOFILL_FILL_AND_SAVE
            )
            applyWebRtcAndDnsSettings(this)
            applyPrivacyScript(this)
            applyNativePrivacyRequestPolicy(this)

            val requireMediaGesture = getSharedPreferences(
                "zero_browser_settings", MODE_PRIVATE
            ).getBoolean("media_autoplay_requires_gesture", true)
            getSettings().setMediaPlaybackRequiresUserGesture(requireMediaGesture)
            val allowBackgroundAudio = getSharedPreferences(
                "zero_browser_settings", MODE_PRIVATE
            ).getBoolean("background_audio_allowed", true)
            getSettings().setAudiblePlaybackRequiresPageVisibility(!allowBackgroundAudio)
            applyAdblockPolicyToTab(this)
            prepareAndInstallAdblockForTab(this)
            refreshAdblockRulesForOpenTabs()

            setWebViewClient(object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: org.wpewebkit.wpeview.WPEResourceRequest
                ): Boolean {
                    val uri = request.url
                    val scheme = uri.scheme?.lowercase() ?: return true
                    if (request.isForMainFrame()) {
                        if (request.isRedirect() && (scheme == "http" || scheme == "https")) {
                            val now = android.os.SystemClock.elapsedRealtime()
                            val host = uri.host.orEmpty().lowercase()
                            val prev = redirectChainState[view]
                            val nextCount = if (prev != null && now - prev.first < 3500L && host != prev.third) {
                                prev.second + 1
                            } else {
                                1
                            }
                            redirectChainState[view] = Triple(now, nextCount, host)
                            val adblockActive = SiteShieldPolicy.effectiveAdblock(
                                getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
                                    .getBoolean("adblock_enabled", true),
                                SiteShieldPolicy.loadOverride(
                                    getSharedPreferences(SiteShieldPolicy.PREFS_NAME, MODE_PRIVATE),
                                    view.url
                                )
                            )
                            if (adblockActive && nextCount >= 4) {
                                redirectChainState.remove(view)
                                PrivacyDashboardStats.queueIncrement(ShieldStatCategory.ADS)
                                scheduleStatsFlush()
                                if (view === browser) {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Blocked ad redirect chain",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                return true
                            }
                        } else {
                            redirectChainState.remove(view)
                        }
                        if (!request.isRedirect()) {
                            val cleanedUrl = cleanTrackingParameters(uri.toString())
                            if (cleanedUrl != uri.toString()) {
                                loadUrlWithHttpsFirst(view, cleanedUrl)
                                return true
                            }
                        }
                        val desktopEnabled = getSharedPreferences(
                            "zero_browser_settings", MODE_PRIVATE
                        ).getBoolean("desktop_site", false)
                        applyDesktopSite(view, desktopEnabled, uri.toString())
                    }
                    if (
                        (scheme == "http" || scheme == "https") &&
                        request.isForMainFrame() &&
                        getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
                            .getBoolean("safe_browsing_enabled", true) &&
                        SafeBrowsingPolicy.isThreatUrl(uri.toString(), safeBrowsingBypassedHosts)
                    ) {
                        showSafeBrowsingWarning(view, uri.toString())
                        return true
                    }
                    if (
                        scheme == "http" &&
                        request.isForMainFrame() &&
                        !(request.isRedirect() && view in httpsFirstUpgrades) &&
                        SiteShieldPolicy.effectiveHttpsFirst(
                            getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
                                .getBoolean("https_first_enabled", true),
                            SiteShieldPolicy.loadOverride(
                                getSharedPreferences(SiteShieldPolicy.PREFS_NAME, MODE_PRIVATE),
                                uri.toString()
                            )
                        )
                    ) {
                        loadUrlWithHttpsFirst(view, uri.toString())
                        return true
                    }
                    if (scheme == "data" && request.isForMainFrame()) {
                        android.util.Log.w(
                            "ZeroBrowser",
                            "Blocked top-level data: URI navigation for security"
                        )
                        if (view === browser) {
                            Toast.makeText(
                                this@MainActivity,
                                "Blocked unsafe top-level data: navigation",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        return true
                    }
                    when (scheme) {
                        "http", "https", "data", "blob" -> return false
                        "about" -> return uri.toString().lowercase() !in setOf("about:blank", "about:srcdoc")
                        "mailto", "tel", "sms", "geo" -> {
                            if (!request.hasGesture()) return true
                            val action = when (scheme) {
                                "tel" -> android.content.Intent.ACTION_DIAL
                                "mailto", "sms" -> android.content.Intent.ACTION_SENDTO
                                else -> android.content.Intent.ACTION_VIEW
                            }
                            return try {
                                val intent = android.content.Intent(action, uri)
                                if (intent.resolveActivity(packageManager) != null) {
                                    val host = BrowserUrlResolver.formatDisplayHost(view.url).ifBlank { "This page" }
                                    com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                                        .setTitle("Open external app?")
                                        .setMessage("$host wants to open an external app for this $scheme link.")
                                        .setPositiveButton("Open") { _, _ ->
                                            runCatching { startActivity(intent) }
                                        }
                                        .setNegativeButton("Cancel", null)
                                        .show()
                                } else {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "No app can open this link",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                true
                            } catch (error: Exception) {
                                android.util.Log.w("ZeroBrowser", "External link could not be opened", error)
                                true
                            }
                        }
                        else -> {
                            android.util.Log.w(
                                "ZeroBrowser",
                                "Blocked unsupported navigation scheme: $scheme"
                            )
                            return true
                        }
                    }
                }

                override fun onMainFrameNavigation(view: WebView, uri: String) {
                    if (view !in tabs) return
                    val desktopEnabled = getSharedPreferences(
                        "zero_browser_settings", MODE_PRIVATE
                    ).getBoolean("desktop_site", false)
                    applyDesktopSite(view, desktopEnabled, uri)
                    applyJavaScriptSetting(view, uri)
                    applyAdblockPolicyToTab(view, uri)
                    applyPrivacyScript(view, uri)
                    sslFailedTabs.remove(view)
                    offlineErrorByTab.remove(view)
                    if (view === browser) syncOfflineErrorOverlay()
                    userStoppedTabs.remove(view)
                    jsDialogCountsByTab.remove(view)
                    jsDialogSuppressedTabs.remove(view)
                    tabScrollPositions.remove(view)
                    loadingTabs.add(view)

                    if (tabs.indexOf(view) == activeTabIndex && view !in homeTabs) {
                        bottomNavRevealed = false
                        syncBottomChromeStyle(animate = false)
                        pageProgress.progress = 0
                        updateLoadingUi()
                        setSecurityIndicatorGone()
                    }
                }

                override fun onPageStarted(view: WebView, url: String) {
                    if (view !in tabs) return
                    offlineErrorByTab.remove(view)
                    if (view === browser) syncOfflineErrorOverlay()
                    userStoppedTabs.remove(view)
                    loadingTabs.add(view)
                    if (tabs.indexOf(view) == activeTabIndex && view !in homeTabs) {
                        bottomNavRevealed = false
                        syncBottomChromeStyle(animate = false)
                        pageProgress.progress = 0
                        if (!addressBar.hasFocus()) {
                            if (!toolbarCompact && ::pageMenuButton.isInitialized) pageMenuButton.visibility = View.VISIBLE
                            if (!toolbarCompact && ::reloadButton.isInitialized) reloadButton.visibility = View.VISIBLE
                            showCleanUrlInAddressBar(view, url)
                        }
                        updateLoadingUi()
                        setSecurityIndicatorGone()
                    }
                }

                override fun doUpdateVisitedHistory(
                    view: WebView,
                    url: String,
                    isReload: Boolean
                ) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    if (view !in tabs || view in homeTabs) return
                    if (tabs.indexOf(view) == activeTabIndex) {
                        if (!addressBar.hasFocus()) {
                            showCleanUrlInAddressBar(view, url)
                        }
                        updateSecurityIndicator(view, url)
                        updateNavigationButtons()
                    }
                }

                override fun onDownloadStart(
                    view: WebView,
                    download: org.wpewebkit.wpeview.WPEDownload
                ) {
                    handleDownload(download, view in privateTabs)
                }

                override fun onReceivedError(
                    view: WebView,
                    request: org.wpewebkit.wpeview.WPEResourceRequest,
                    error: org.wpewebkit.wpeview.WPEResourceError
                ) {
                    super.onReceivedError(view, request, error)

                    if (!request.isForMainFrame()) return
                    val upgrade = httpsFirstUpgrades.remove(view)
                    if (upgrade != null) {
                        val failedUrl = request.url.toString()
                        if (HttpsFirstPolicy.canOfferHttpFallback(
                                upgrade.originalHttpUrl,
                                failedUrl,
                                error.errorCode
                            )
                        ) {
                            showHttpsFallbackWarning(view, failedUrl)
                        } else if (error.errorCode ==
                            org.wpewebkit.wpeview.WPEResourceError.ERROR_FAILED_SSL_HANDSHAKE
                        ) {
                            Toast.makeText(
                                this@MainActivity,
                                "HTTPS handshake failed. HTTP downgrade was blocked.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    val wasUserStopped = userStoppedTabs.remove(view)
                    redirectChainState.remove(view)
                    loadingTabs.remove(view)
                    if (error.errorCode ==
                        org.wpewebkit.wpeview.WPEResourceError.ERROR_FAILED_SSL_HANDSHAKE
                    ) {
                        sslFailedTabs.add(view)
                    } else if (!wasUserStopped && upgrade == null) {
                        offlineErrorByTab[view] = request.url.toString() to error.errorCode
                    }
                    if (tabs.indexOf(view) != activeTabIndex) return
                    updateLoadingUi()
                    syncOfflineErrorOverlay()
                    if (!::securityIndicator.isInitialized) return

                    if (view in sslFailedTabs) {
                        updateSecurityIndicator(view, view.url.orEmpty())
                        showSslErrorInterstitial(view, request.url.toString())
                    }
                }

                override fun onReceivedHttpAuthRequest(
                    view: WebView,
                    handler: WebViewClient.HttpAuthHandler,
                    host: String,
                    realm: String
                ) {
                    if (view !in tabs || isFinishing || isDestroyed) {
                        handler.cancel()
                        return
                    }
                    showHttpAuthDialog(view, handler, host, realm)
                }

                override fun onHttpAuthRequestCanceled(
                    view: WebView,
                    handler: WebViewClient.HttpAuthHandler
                ) {
                    pendingHttpAuthDialogs.remove(handler)?.dismiss()
                }

                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    httpsFirstUpgrades.remove(view)
                    if (view !in tabs) return
                    if (view !in privateTabs && view !in homeTabs && url != "about:blank") {
                        saveHistory(url, view.title.orEmpty())
                    }

                    userStoppedTabs.remove(view)
                    redirectChainState.remove(view)
                    loadingTabs.remove(view)
                    if (tabs.indexOf(view) == activeTabIndex && view !in homeTabs) {
                        if (!addressBar.hasFocus()) {
                            showCleanUrlInAddressBar(view, url)
                        }
                        updateSecurityIndicator(view, url)
                        updateLoadingUi()
                        if (BuildConfig.DEBUG && url.startsWith("http")) {
                            view.evaluateJavascript(
                                "(() => { const n = performance.getEntriesByType('navigation')[0]; if (!n) return Math.round(performance.now()); return n.loadEventEnd > 0 ? Math.round(n.loadEventEnd - n.startTime) : Math.round(performance.now()); })()"
                            ) { res ->
                                android.util.Log.i("ZeroPerf", "PageLoadMs=$res url=$url")
                            }
                        }
                        updateNavigationButtons()
                        restoreTabScrollIfNeeded(view, url)
                    }
                    if (view !in privateTabs && view !in homeTabs && url != "about:blank") {
                        view.postDelayed({
                            if (!isFinishing && !isDestroyed && view in tabs &&
                                view !in privateTabs && view !in homeTabs &&
                                view.visibility == View.VISIBLE
                            ) {
                                captureTabPreview(view)
                            }
                        }, 900L)
                    }
                }

                override fun onWebProcessTerminated(view: WebView, reason: Int) {
                    if (view !in tabs) return
                    loadingTabs.remove(view)
                    audioPlayingTabs.remove(view)
                    if (view === browser) {
                        updateLoadingUi()
                        updateKeepScreenOn()
                        val now = android.os.SystemClock.elapsedRealtime()
                        val lastReload = lastProcessReloadAtMs[view] ?: 0L
                        if (view !in homeTabs && !view.url.isNullOrBlank() && now - lastReload > 5000L) {
                            lastProcessReloadAtMs[view] = now
                            view.reload()
                        }
                    } else if (view !in homeTabs) {
                        terminatedTabs.add(view)
                        updateKeepScreenOn()
                    }
                }
            })

            setWebChromeClient(object : org.wpewebkit.wpeview.WebChromeClient() {
                override fun onReceivedTitle(view: WebView, title: String) {
                    // Address bar intentionally displays clean host URL instead of page title.
                }

                override fun onFaviconChanged(view: WebView) {
                    cacheHomeShortcutFavicon(view)
                }

                override fun onShowFileChooser(
                view: WebView,
                params: org.wpewebkit.wpeview.WebChromeClient.FileChooserParams,
                filePathCallback: WPECallback<Array<String>>
            ): Boolean {
                pendingFileChooserCallback?.onResult(null)
                pendingFileChooserView = null
                pendingFileChooserCallback = filePathCallback
                pendingFileChooserView = view

                val acceptedTypes = params.acceptTypes
                    .filter { it.isNotBlank() && '/' in it }
                    .distinct()

                val pickerIntent = android.content.Intent(
                    android.content.Intent.ACTION_OPEN_DOCUMENT
                ).apply {
                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    type = if (acceptedTypes.size == 1) acceptedTypes[0] else "*/*"

                    if (acceptedTypes.size > 1) {
                        putExtra(
                            android.content.Intent.EXTRA_MIME_TYPES,
                            acceptedTypes.toTypedArray()
                        )
                    }

                    putExtra(
                        android.content.Intent.EXTRA_ALLOW_MULTIPLE,
                        params.mode ==
                            org.wpewebkit.wpeview.WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
                    )
                }

                try {
                    fileChooserLauncher.launch(pickerIntent)
                } catch (error: Exception) {
                    pendingFileChooserCallback = null
                    pendingFileChooserView = null
                    filePathCallback.onResult(null)
                    Toast.makeText(
                        this@MainActivity,
                        "Unable to open file picker",
                        Toast.LENGTH_SHORT
                    ).show()
                }

                return true
            }

            override fun onJsAlert(
                view: WebView,
                url: String?,
                message: String?,
                result: org.wpewebkit.wpeview.WPEJsResult
            ): Boolean {
                if (view in jsDialogSuppressedTabs) {
                    result.cancel()
                    return true
                }
                val count = (jsDialogCountsByTab[view] ?: 0) + 1
                jsDialogCountsByTab[view] = count
                val host = BrowserUrlResolver.formatDisplayHost(url).ifBlank { "JavaScript alert" }
                val suppressBox = if (count >= 2) {
                    android.widget.CheckBox(this@MainActivity).apply {
                        text = "Prevent this page from creating additional dialogs"
                    }
                } else null
                val builder = com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                    .setTitle(host)
                    .setMessage(message.orEmpty())
                    .setPositiveButton("OK") { _, _ ->
                        if (suppressBox?.isChecked == true) jsDialogSuppressedTabs.add(view)
                        result.confirm()
                    }
                    .setOnCancelListener {
                        if (suppressBox?.isChecked == true) jsDialogSuppressedTabs.add(view)
                        result.cancel()
                    }
                if (suppressBox != null) builder.setView(suppressBox)
                builder.show()
                return true
            }

            override fun onJsConfirm(
                view: WebView,
                url: String?,
                message: String?,
                result: org.wpewebkit.wpeview.WPEJsResult
            ): Boolean {
                if (view in jsDialogSuppressedTabs) {
                    result.cancel()
                    return true
                }
                val count = (jsDialogCountsByTab[view] ?: 0) + 1
                jsDialogCountsByTab[view] = count
                val host = BrowserUrlResolver.formatDisplayHost(url).ifBlank { "Confirm" }
                val suppressBox = if (count >= 2) {
                    android.widget.CheckBox(this@MainActivity).apply {
                        text = "Prevent this page from creating additional dialogs"
                    }
                } else null
                val builder = com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                    .setTitle(host)
                    .setMessage(message.orEmpty())
                    .setPositiveButton("OK") { _, _ ->
                        if (suppressBox?.isChecked == true) jsDialogSuppressedTabs.add(view)
                        result.confirm()
                    }
                    .setNegativeButton("Cancel") { _, _ ->
                        if (suppressBox?.isChecked == true) jsDialogSuppressedTabs.add(view)
                        result.cancel()
                    }
                    .setOnCancelListener {
                        if (suppressBox?.isChecked == true) jsDialogSuppressedTabs.add(view)
                        result.cancel()
                    }
                if (suppressBox != null) builder.setView(suppressBox)
                builder.show()
                return true
            }

            override fun onJsPrompt(
                view: WebView,
                url: String?,
                message: String?,
                defaultValue: String,
                result: org.wpewebkit.wpeview.WPEJsPromptResult
            ): Boolean {
                if (view in jsDialogSuppressedTabs) {
                    result.cancel()
                    return true
                }
                val count = (jsDialogCountsByTab[view] ?: 0) + 1
                jsDialogCountsByTab[view] = count
                val host = BrowserUrlResolver.formatDisplayHost(url).ifBlank { "Input requested" }
                val input = EditText(this@MainActivity).apply {
                    setText(defaultValue)
                    setSingleLine(true)
                    setSelection(text.length)
                    if (view in privateTabs) {
                        imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    }
                }
                val container = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(20.dp, 8.dp, 20.dp, 4.dp)
                    addView(input)
                }
                val suppressBox = if (count >= 2) {
                    android.widget.CheckBox(this@MainActivity).apply {
                        text = "Prevent this page from creating additional dialogs"
                    }.also { container.addView(it) }
                } else null

                com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                    .setTitle(host)
                    .setMessage(message.orEmpty())
                    .setView(container)
                    .setPositiveButton("OK") { _, _ ->
                        if (suppressBox?.isChecked == true) jsDialogSuppressedTabs.add(view)
                        result.confirm(input.text.toString())
                    }
                    .setNegativeButton("Cancel") { _, _ ->
                        if (suppressBox?.isChecked == true) jsDialogSuppressedTabs.add(view)
                        result.cancel()
                    }
                    .setOnCancelListener {
                        if (suppressBox?.isChecked == true) jsDialogSuppressedTabs.add(view)
                        result.cancel()
                    }
                    .show()
                return true
            }

            override fun onJsBeforeUnload(
                view: WebView,
                url: String?,
                message: String?,
                result: org.wpewebkit.wpeview.WPEJsResult
            ): Boolean {
                val host = runCatching { android.net.Uri.parse(url).host }.getOrNull()
                com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                    .setTitle(if (host.isNullOrBlank()) "Leave this page?" else "Leave $host?")
                    .setMessage(message?.takeIf { it.isNotBlank() }
                        ?: "This page wants to confirm that you want to leave.")
                    .setPositiveButton("Leave") { _, _ -> result.confirm() }
                    .setNegativeButton("Stay") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onShowNotification(
                view: WebView,
                notification: org.wpewebkit.wpeview.WPENotification
            ) {
                displayWebsiteNotification(view, notification)
            }

            override fun onCloseNotification(
                view: WebView,
                notification: org.wpewebkit.wpeview.WPENotification
            ) {
                val id = NotificationActionReceiver.remove(notification)
                if (id != null) {
                    androidx.core.app.NotificationManagerCompat.from(this@MainActivity)
                        .cancel(id)
                }
            }

            override fun onPermissionRequest(
                view: WebView,
                request: org.wpewebkit.wpeview.WPEPermissionRequest
            ) {
                if (request.resources.isEmpty() || view !in tabs || view in privateTabs) {
                    request.deny()
                    return
                }

                val resources = request.resources.toSet()
                val locationResource =
                    org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_LOCATION
                val notificationResource =
                    org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_NOTIFICATIONS
                val mediaResources = setOf(
                    org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_CAMERA,
                    org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_MICROPHONE
                )

                when {
                    resources == setOf(locationResource) -> {
                        if (locationPermissionInFlight) {
                            request.deny()
                            return
                        }
                        val origin = request.origin.toString()
                        when (websiteLocationPermission(origin)) {
                            false -> {
                                request.deny()
                                return
                            }
                            true -> {
                                if (hasAndroidLocationPermission()) {
                                    request.grant(arrayOf(locationResource))
                                    return
                                }
                            }
                            null -> Unit
                        }

                        pendingWebsitePermissionDialog?.dismiss()
                        pendingWebsitePermissionDialog = null
                        pendingWebsitePermissionRequest?.deny()
                        pendingWebsitePermissionRequest = request
                        pendingWebsitePermissionView = view

                        val host = request.origin.host ?: origin
                        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                            .setTitle("Location permission")
                            .setMessage("$host wants to access your device location.")
                            .setPositiveButton("Allow") { _, _ ->
                                if (
                                    pendingWebsitePermissionRequest !== request ||
                                    pendingWebsitePermissionView !== view ||
                                    view !in tabs || view in privateTabs ||
                                    isFinishing || isDestroyed
                                ) {
                                    request.deny()
                                    return@setPositiveButton
                                }
                                if (hasAndroidLocationPermission()) {
                                    setWebsiteLocationPermission(origin, true)
                                    pendingWebsitePermissionRequest = null
                                    pendingWebsitePermissionView = null
                                    pendingWebsitePermissionDialog = null
                                    request.grant(arrayOf(locationResource))
                                } else {
                                    try {
                                        locationPermissionInFlight = true
                                        launchedLocationPermissionRequest = request
                                        launchedLocationPermissionView = view
                                        locationPermissionLauncher.launch(
                                            Manifest.permission.ACCESS_COARSE_LOCATION
                                        )
                                    } catch (_: Exception) {
                                        locationPermissionInFlight = false
                                        pendingWebsitePermissionRequest = null
                                        pendingWebsitePermissionView = null
                                        pendingWebsitePermissionDialog = null
                                        request.deny()
                                    }
                                }
                            }
                            .setNegativeButton("Block") { _, _ ->
                                if (pendingWebsitePermissionRequest === request) {
                                    setWebsiteLocationPermission(origin, false)
                                    pendingWebsitePermissionRequest = null
                                    pendingWebsitePermissionView = null
                                    pendingWebsitePermissionDialog = null
                                }
                                request.deny()
                            }
                            .setOnCancelListener {
                                if (pendingWebsitePermissionRequest === request) {
                                    pendingWebsitePermissionRequest = null
                                    pendingWebsitePermissionView = null
                                    pendingWebsitePermissionDialog = null
                                    request.deny()
                                }
                            }
                            .create()

                        pendingWebsitePermissionDialog = dialog
                        dialog.show()
                    }

                    resources == setOf(notificationResource) ->
                        requestWebsiteNotificationPermission(view, request)

                    resources.isNotEmpty() && mediaResources.containsAll(resources) ->
                        requestWebsiteMediaPermission(view, request)

                    else -> request.deny()
                }
            }

            override fun onPermissionRequestCanceled(
                view: WebView,
                request: org.wpewebkit.wpeview.WPEPermissionRequest
            ) {
                if (pendingWebsitePermissionRequest === request) {
                    pendingWebsitePermissionRequest = null
                    pendingWebsitePermissionView = null
                    pendingWebsitePermissionDialog?.dismiss()
                    pendingWebsitePermissionDialog = null
                }

                if (pendingNotificationPermissionRequest === request) {
                    pendingNotificationPermissionRequest = null
                    pendingNotificationPermissionView = null
                    pendingNotificationPermissionDialog?.dismiss()
                    pendingNotificationPermissionDialog = null
                }

                if (pendingMediaPermissionRequest === request) {
                    pendingMediaPermissionRequest = null
                    pendingMediaPermissionView = null
                    pendingMediaPermissionDialog?.dismiss()
                    pendingMediaPermissionDialog = null
                }
            }

            override fun onQueryPermissionState(
                view: WebView,
                query: org.wpewebkit.wpeview.WPEPermissionStateQuery
            ): Boolean {
                val state = when {
                    view in privateTabs ->
                        org.wpewebkit.wpeview.WPEPermissionStateQuery.STATE_DENIED

                    query.resource ==
                        org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_LOCATION ->
                        when (websiteLocationPermission(query.origin.toString())) {
                            false -> org.wpewebkit.wpeview.WPEPermissionStateQuery.STATE_DENIED
                            true -> if (hasAndroidLocationPermission()) {
                                org.wpewebkit.wpeview.WPEPermissionStateQuery.STATE_GRANTED
                            } else {
                                org.wpewebkit.wpeview.WPEPermissionStateQuery.STATE_PROMPT
                            }
                            null -> org.wpewebkit.wpeview.WPEPermissionStateQuery.STATE_PROMPT
                        }

                    query.resource ==
                        org.wpewebkit.wpeview.WPEPermissionRequest.RESOURCE_NOTIFICATIONS ->
                        when (websiteNotificationPermission(query.origin.toString())) {
                            false -> org.wpewebkit.wpeview.WPEPermissionStateQuery.STATE_DENIED
                            true -> if (hasAndroidNotificationPermission()) {
                                org.wpewebkit.wpeview.WPEPermissionStateQuery.STATE_GRANTED
                            } else {
                                org.wpewebkit.wpeview.WPEPermissionStateQuery.STATE_PROMPT
                            }
                            null -> org.wpewebkit.wpeview.WPEPermissionStateQuery.STATE_PROMPT
                        }

                    else -> return false
                }

                query.answer(state)
                return true            }

            override fun onCreateWindow(view: WebView, isUserGesture: Boolean): WebView? {
                val privatePopup = view in privateTabs
                if (!isUserGesture || !canCreateTab(isPrivate = privatePopup)) return null

                var popup: WebView? = null
                try {
                    popup = WebView(this@MainActivity, view)
                    tabIds[popup] = java.util.UUID.randomUUID().toString()
                    if (privatePopup) {
                        privateTabs.add(popup)
                    }
                    configureBrowserTab(popup, privatePopup)

                    popupTabs.add(popup)
                    tabs.add(popup)
                    pageContainer.addView(
                        popup,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    )

                    switchToTab(tabs.lastIndex)
                    return popup
                } catch (error: Exception) {
                    android.util.Log.e("ZeroBrowser", "Unable to create popup window", error)
                    popup?.let {
                        sslFailedTabs.remove(it)
                        tabs.remove(it)
                        popupTabs.remove(it)
                        privateTabs.remove(it)
                        pageContainer.removeView(it)
                        runCatching { it.destroy() }
                        cleanupFilterForTab(it)
                    }
                    updateTabButton()
                    return null
                }
            }

            override fun onCloseWindow(window: WebView) {
                closePopupWindow(window)
            }

            override fun onEnterFullscreen(view: WebView) {
                if (fullscreenView != null && fullscreenView !== view) {
                    fullscreenView?.exitFullscreen()
                }

                fullscreenView = view
                updateKeepScreenOn()
                if (fullscreenPreviousOrientation == null) {
                    fullscreenPreviousOrientation = requestedOrientation
                }
                requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

                setTopToolbarVisible(visible = false, animate = false)
                pageProgress.visibility = View.GONE
                navigationBar.visibility = View.GONE
                pageContainer.requestLayout()

                val controller = WindowInsetsControllerCompat(
                    window,
                    window.decorView
                )
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }

            override fun onExitFullscreen(view: WebView) {
                if (fullscreenView !== view) return

                fullscreenView = null
                updateKeepScreenOn()

                fullscreenPreviousOrientation?.let { requestedOrientation = it }
                fullscreenPreviousOrientation = null

                setTopToolbarVisible(
                    visible = ::browser.isInitialized && browser !in homeTabs,
                    animate = false
                )
                pageProgress.visibility = if (pageProgress.progress >= 100) {
                    View.GONE
                } else {
                    View.VISIBLE
                }
                syncNavigationBarVisibility()

                WindowInsetsControllerCompat(
                    window,
                    window.decorView
                ).show(WindowInsetsCompat.Type.systemBars())
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (view in userStoppedTabs || newProgress >= 100) {
                    loadingTabs.remove(view)
                } else {
                    loadingTabs.add(view)
                }
                if (tabs.indexOf(view) == activeTabIndex) {
                    val clampedProgress = newProgress.coerceIn(0, 100)
                    if (pageProgress.progress != clampedProgress) {
                        pageProgress.progress = clampedProgress
                    }
                    updateLoadingUi()
                }
            }

                override fun onPlayingAudioChanged(
                    view: WebView,
                    isPlayingAudio: Boolean
                ) {
                    runOnUiThread {
                        if (isPlayingAudio) {
                            audioPlayingTabs.add(view)
                        } else {
                            audioPlayingTabs.remove(view)
                        }
                        updateKeepScreenOn()
                    }
                }
            })

            setOnLongPressListener { pageView, x, y ->
                val zoom = (pageView.settings.textZoom / 100.0).coerceAtLeast(0.1)
                val jsX = x / zoom
                val jsY = y / zoom
                val script = """
                    (function() {
                        function imageSrcFromElement(el) {
                            if (!el) return '';
                            if (el.tagName === 'IMG') {
                                return el.currentSrc || el.src || el.getAttribute('src') || '';
                            }
                            if (el.tagName === 'PICTURE') {
                                var picImg = el.querySelector && el.querySelector('img');
                                if (picImg) return picImg.currentSrc || picImg.src || picImg.getAttribute('src') || '';
                            }
                            if (el.tagName && el.tagName.toLowerCase() === 'image') {
                                return (el.href && el.href.baseVal) || el.getAttribute('href') || el.getAttribute('xlink:href') || '';
                            }
                            return '';
                        }

                        function bgImageFromElement(el) {
                            if (!el || !window.getComputedStyle) return '';
                            try {
                                var bg = getComputedStyle(el).backgroundImage;
                                if (!bg || bg === 'none') return '';
                                var m = bg.match(/url\(["']?([^"')]+)["']?\)/i);
                                return m && m[1] ? m[1] : '';
                            } catch (_) {
                                return '';
                            }
                        }

                        function collectAtPoint(rootDoc, px, py, depth) {
                            if (!rootDoc || depth > 4) return [];
                            var list = rootDoc.elementsFromPoint
                                ? Array.prototype.slice.call(rootDoc.elementsFromPoint(px, py))
                                : (rootDoc.elementFromPoint(px, py) ? [rootDoc.elementFromPoint(px, py)] : []);
                            var out = [];
                            for (var i = 0; i < list.length; i++) {
                                var el = list[i];
                                if (!el) continue;
                                out.push(el);
                                if (el.shadowRoot) {
                                    var nested = collectAtPoint(el.shadowRoot, px, py, depth + 1);
                                    for (var j = 0; j < nested.length; j++) out.push(nested[j]);
                                }
                                if (el.tagName === 'IFRAME') {
                                    try {
                                        var idoc = el.contentDocument;
                                        if (idoc) {
                                            var rect = el.getBoundingClientRect();
                                            var frameEls = collectAtPoint(idoc, px - rect.left, py - rect.top, depth + 1);
                                            for (var k = 0; k < frameEls.length; k++) out.push(frameEls[k]);
                                        }
                                    } catch (_) {}
                                }
                            }
                            return out;
                        }

                        function findImageByRect(root, px, py, depth) {
                            if (!root || depth > 4 || !root.querySelectorAll) return '';
                            var imgs = root.querySelectorAll('img');
                            for (var i = imgs.length - 1; i >= 0; i--) {
                                var img = imgs[i];
                                var src = imageSrcFromElement(img);
                                if (!src) continue;
                                var r = img.getBoundingClientRect();
                                if (r.width > 0 && r.height > 0 && px >= r.left && px <= r.right && py >= r.top && py <= r.bottom) {
                                    var st = window.getComputedStyle ? getComputedStyle(img) : null;
                                    if (!st || (st.visibility !== 'hidden' && st.display !== 'none')) {
                                        return src;
                                    }
                                }
                            }
                            return '';
                        }

                        var stack = collectAtPoint(document, $jsX, $jsY, 0);
                        for (var i = 0; i < stack.length; i++) {
                            var el = stack[i];
                            var imgEl = el.closest ? (el.closest('img') || el.closest('picture')) : null;
                            var src = imageSrcFromElement(imgEl || el);
                            if (src) return { type: 'image', url: src };
                        }

                        var rectImgSrc = findImageByRect(document, $jsX, $jsY, 0);
                        if (rectImgSrc) return { type: 'image', url: rectImgSrc };

                        for (var i = 0; i < stack.length; i++) {
                            var a = stack[i].closest ? stack[i].closest('a[href]') : null;
                            if (a && a.href) return { type: 'link', url: a.href };
                        }

                        for (var i = 0; i < stack.length; i++) {
                            var bgUrl = bgImageFromElement(stack[i]);
                            if (bgUrl) return { type: 'image', url: bgUrl };
                        }

                        return null;
                    })();
                """.trimIndent()

                pageView.evaluateJavascript(script) { result ->
                    val payload = try {
                        when (val parsed = org.json.JSONTokener(result).nextValue()) {
                            is org.json.JSONObject -> parsed
                            is String -> parsed.takeIf { it.isNotBlank() }?.let { org.json.JSONObject(it) }
                            else -> null
                        }
                    } catch (_: Exception) {
                        null
                    }

                    val type = payload?.optString("type").orEmpty()
                    val url = payload?.optString("url").orEmpty()

                    if (url.isBlank()) return@evaluateJavascript

                    when (type) {
                        "image" -> {
                            showLongPressActionPopup(pageView, x, y, true, url) { which ->
                                when (which) {
                                    0 -> {
                                        val scheme = android.net.Uri.parse(url).scheme?.lowercase()
                                        if (scheme in setOf("http", "https", "data", "blob")) {
                                            pageView.getPage()?.downloadUrl(url)
                                        } else {
                                            Toast.makeText(
                                                this@MainActivity,
                                                "Unsupported image URL",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                    1 -> {
                                        val clipboard = getSystemService(
                                            CLIPBOARD_SERVICE
                                        ) as android.content.ClipboardManager
                                        clipboard.setPrimaryClip(
                                            android.content.ClipData.newPlainText(
                                                "Image URL", url
                                            )
                                        )
                                        Toast.makeText(
                                            this@MainActivity,
                                            "Image URL copied",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            }
                        }

                        "link" -> {
                            if (!url.startsWith("http://", ignoreCase = true) &&
                                !url.startsWith("https://", ignoreCase = true)) {
                                return@evaluateJavascript
                            }

                            showLongPressActionPopup(pageView, x, y, false, url) { which ->
                                when (which) {
                                    0 -> {
                                        if (createNewTab(isPrivate = pageView in privateTabs)) {
                                            openUrlInTab(browser, url)
                                        }
                                    }
                                    1 -> {
                                        val clipboard = getSystemService(
                                            CLIPBOARD_SERVICE
                                        ) as android.content.ClipboardManager
                                        clipboard.setPrimaryClip(
                                            android.content.ClipData.newPlainText(
                                                "Link", url
                                            )
                                        )
                                        Toast.makeText(
                                            this@MainActivity,
                                            "Link copied",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            }
                        }
                    }
                }
            }

            visibility = View.GONE
        }
    }

    private fun showLongPressActionPopup(
        anchor: View,
        touchX: Float,
        touchY: Float,
        isImage: Boolean,
        url: String,
        onAction: (Int) -> Unit
    ) {
        val accent = themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent)
        val surface = themedColor(com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.zero_surface)
        val textColor = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val hintColor = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        val outlineColor = themedColor(com.google.android.material.R.attr.colorOutlineVariant, R.color.zero_hint)

        val actions = if (isImage) {
            listOf(
                "Save Image" to R.drawable.ic_context_save_image,
                "Copy Image URL" to R.drawable.ic_context_image_url
            )
        } else {
            listOf(
                "Open in New Tab" to R.drawable.ic_context_new_tab,
                "Copy Link" to R.drawable.ic_context_copy_link
            )
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14.dp, 13.dp, 14.dp, 10.dp)
            background = com.google.android.material.shape.MaterialShapeDrawable(
                com.google.android.material.shape.ShapeAppearanceModel.builder()
                    .setAllCorners(
                        com.google.android.material.shape.RoundedCornerTreatment()
                    )
                    .setAllCornerSizes(20.dp.toFloat())
                    .build()
            ).apply {
                fillColor = android.content.res.ColorStateList.valueOf(surface)
                elevation = 14.dp.toFloat()
            }
        }

        if (isImage) {
            val imageHeader = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val imageBadge = FrameLayout(this).apply {
                background = com.google.android.material.shape.MaterialShapeDrawable().apply {
                    shapeAppearanceModel = com.google.android.material.shape.ShapeAppearanceModel.builder()
                        .setAllCornerSizes(16.dp.toFloat())
                        .build()
                    fillColor = android.content.res.ColorStateList.valueOf(
                        themedColor(com.google.android.material.R.attr.colorPrimaryContainer, R.color.zero_surface)
                    )
                }
            }
            val imageGlyph = ImageView(this).apply {
                setImageResource(R.drawable.ic_context_save_image)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    themedColor(com.google.android.material.R.attr.colorOnPrimaryContainer, textColor)
                )
            }
            imageBadge.addView(imageGlyph, FrameLayout.LayoutParams(24.dp, 24.dp, Gravity.CENTER))
            imageHeader.addView(imageBadge, LinearLayout.LayoutParams(44.dp, 44.dp).apply {
                marginEnd = 12.dp
            })
            val imageTitles = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
            }
            imageTitles.addView(TextView(this).apply {
                text = "Image options"
                textSize = 16f
                setTextColor(textColor)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            })
            imageTitles.addView(TextView(this).apply {
                text = "Save this image or copy its address"
                textSize = 12f
                setTextColor(hintColor)
            })
            imageHeader.addView(imageTitles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            container.addView(imageHeader, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 12.dp
            })
        } else {
            val heading = TextView(this).apply {
                text = "LINK ACTIONS"
                textSize = 11f
                letterSpacing = 0.09f
                setTextColor(accent)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            container.addView(heading, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 7.dp
            })
        }

        val address = TextView(this).apply {
            text = if (url.length > 260) url.take(220) + "…" else url
            textSize = if (isImage) 11.5f else 12f
            setTextColor(hintColor)
            maxLines = if (isImage) 2 else 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        container.addView(
            address,
            LinearLayout.LayoutParams(                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 9.dp
            }
        )

        val divider = View(this).apply {
            setBackgroundColor(hintColor)
            alpha = 0.35f
        }
        container.addView(
            divider,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                1.dp
            ).apply {
                bottomMargin = 5.dp
            }
        )

        val popupWidth = if (isImage) 296.dp else 276.dp
        val popup = PopupWindow(
            container,
            popupWidth,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            elevation = 14.dp.toFloat()
            setBackgroundDrawable(
                android.graphics.drawable.ColorDrawable(
                    android.graphics.Color.TRANSPARENT
                )
            )
            isOutsideTouchable = true
        }

        actions.forEachIndexed { index, action ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(9.dp, 0, 9.dp, 0)
                isClickable = true
                isFocusable = true
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(
                        (accent and 0x00ffffff) or 0x26000000
                    ),
                    android.graphics.drawable.ColorDrawable(surface),
                    android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE)
                )
            }

            val icon = ImageView(this).apply {
                setImageResource(action.second)
                imageTintList = android.content.res.ColorStateList.valueOf(textColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            item.addView(
                icon,
                LinearLayout.LayoutParams(22.dp, 22.dp).apply {
                    marginEnd = 14.dp
                }
            )

            val label = TextView(this).apply {
                text = action.first
                textSize = 14.5f
                setTextColor(textColor)
                typeface = android.graphics.Typeface.create(
                    "sans-serif-medium",
                    android.graphics.Typeface.NORMAL
                )
                gravity = Gravity.CENTER_VERTICAL
            }
            item.addView(
                label,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                )
            )

            item.setOnClickListener {
                popup.dismiss()
                onAction(index)
            }

            container.addView(
                item,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    49.dp
                )
            )
        }

        container.measure(
            View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)

        val density = resources.displayMetrics.density
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val popupHeight = container.measuredHeight

        val screenX = location[0] + (touchX * density).toInt()
        val screenY = location[1] + (touchY * density).toInt()

        val left = (screenX - popupWidth / 2)
            .coerceIn(8.dp, (screenWidth - popupWidth - 8.dp).coerceAtLeast(8.dp))

        val top = if (screenY + popupHeight + 12.dp > screenHeight) {
            (screenY - popupHeight - 12.dp).coerceAtLeast(8.dp)
        } else {
            (screenY + 12.dp).coerceAtMost(screenHeight - popupHeight - 8.dp)
        }

        popup.showAtLocation(anchor, Gravity.TOP or Gravity.START, left, top)
    }

    private fun closePopupWindow(window: WebView) {
        val index = tabs.indexOf(window)
        if (index < 0 || window !in popupTabs) return

        if (fullscreenView === window) window.exitFullscreen()
        cancelPendingRequestsForTab(window)

        val wasPrivate = privateTabs.remove(window)
        popupTabs.remove(window)
        homeTabs.remove(window)
        audioPlayingTabs.remove(window)
        tabs.removeAt(index)
        sslFailedTabs.remove(window)
        loadingTabs.remove(window)
        terminatedTabs.remove(window)
        userStoppedTabs.remove(window)
        httpsFirstUpgrades.remove(window)
        tabScrollPositions.remove(window)
        removeTabPreview(window)
        tabIds.remove(window)
        pageContainer.removeView(window)
        if (findTarget === window) findDialog?.dismiss()
        cleanupUploadsForTab(window)
        window.stopLoading()
        window.destroy()
        cleanupFilterForTab(window)
        updateKeepScreenOn()

        if (wasPrivate && privateTabs.isEmpty()) {
            disposePrivateBrowserContext()
        }

        if (tabs.isEmpty()) {
            val normalTab = createBrowserTab()
            tabs.add(normalTab)
            pageContainer.addView(
                normalTab,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            homeTabs.add(normalTab)
            activeTabIndex = 0
            browser = normalTab
        } else {
            activeTabIndex = when {
                index < activeTabIndex -> activeTabIndex - 1
                index == activeTabIndex -> index.coerceAtMost(tabs.lastIndex)
                else -> activeTabIndex
            }
        }

        switchToTab(activeTabIndex)
    }

    private fun handleDownload(
        download: org.wpewebkit.wpeview.WPEDownload,
        privateBrowsing: Boolean
    ) {
        val suggestedName = download.getSuggestedFileName()
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trimStart('.')
            .take(180)
            .ifBlank { "download" }
        val dangerousExts = setOf(
            "apk", "apks", "xapk", "exe", "bat", "cmd", "sh", "msi", "vbs", "ps1", "dex", "jar"
        )
        val ext = suggestedName.substringAfterLast('.', "").lowercase()
        val isPotentiallyDangerous = ext in dangerousExts ||
            download.getMimeType().equals("application/vnd.android.package-archive", ignoreCase = true)

        val nameInput = EditText(this).apply {
            setText(suggestedName)
            setSelection(text.length)
            setSingleLine(true)
            if (privateBrowsing) {
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }
            setPadding(20.dp, 12.dp, 20.dp, 12.dp)
        }

        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp, 8.dp, 20.dp, 4.dp)

            addView(TextView(this@MainActivity).apply {
                text = "File size: ${formatDownloadSize(download.getContentLength())}"
                textSize = 14f
            })
            addView(TextView(this@MainActivity).apply {
                text = "File name"
                textSize = 14f
                setPadding(0, 12.dp, 0, 4.dp)
            })
            addView(nameInput)
            addView(TextView(this@MainActivity).apply {
                text = "Save location: Downloads/Zero Browser"
                textSize = 13f
                setPadding(0, 14.dp, 0, 0)
            })
            if (privateBrowsing) {
                addView(TextView(this@MainActivity).apply {
                    text = "Note: Downloaded files are saved to shared Downloads/Zero Browser storage and remain on your device after closing private tabs."
                    textSize = 12.5f
                    setPadding(0, 10.dp, 0, 0)
                })
            }
            if (isPotentiallyDangerous) {
                addView(TextView(this@MainActivity).apply {
                    text = "Warning: This file type (.$ext) can install apps or run code on your device. Only download from trusted sources."
                    textSize = 13f
                    setTextColor(
                        themedColor(
                            com.google.android.material.R.attr.colorError,
                            android.R.color.holo_red_dark
                        )
                    )
                    setPadding(0, 12.dp, 0, 0)
                })
            }
        }

        com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle(if (isPotentiallyDangerous) "Download potentially unsafe file?" else "Download file?")
            .setView(details)
            .setPositiveButton("Download") { _, _ ->
                val chosenName = nameInput.text.toString().trim()
                    .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
                    .trimStart('.')
                    .take(180)

                if (chosenName.isBlank() || chosenName == "." || chosenName == "..") {
                    download.cancel()
                    Toast.makeText(this, "Invalid file name", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                val item = DownloadItem(
                    fileName = chosenName,
                    mimeType = download.getMimeType(),
                    sourceUrl = download.getUrl().toString(),
                    total = download.getContentLength(),
                    task = download,
                    privateBrowsing = privateBrowsing
                )
                downloadItems.add(0, item)
                saveDownloadHistory()
                renderDownloadManager()
                startSelectedDownload(download, item)
            }
            .setNegativeButton("Cancel") { _, _ -> download.cancel() }
            .setOnCancelListener { download.cancel() }
            .show()
    }

    private fun startSelectedDownload(
        download: org.wpewebkit.wpeview.WPEDownload,
        item: DownloadItem
    ) {
        val tempDirectory = java.io.File(cacheDir, "downloads").apply { mkdirs() }
        val tempFile = java.io.File(
            tempDirectory,
            "${java.util.UUID.randomUUID()}_${item.fileName}"
        )
        item.temporaryFile = tempFile

        Toast.makeText(this, "Download started: ${item.fileName}", Toast.LENGTH_SHORT).show()

        try {
            download.start(tempFile, object : org.wpewebkit.wpeview.WPEDownload.Listener {
                override fun onProgress(
                    download: org.wpewebkit.wpeview.WPEDownload,
                    receivedBytes: Long,
                    totalBytes: Long
                ) {
                    runOnUiThread {
                        if (item.privateSessionEnded || downloadItems.none { it === item }) return@runOnUiThread
                        item.received = receivedBytes
                        item.total = totalBytes

                        if (receivedBytes - item.lastHistorySavedBytes >= 5L * 1024L * 1024L) {
                            item.lastHistorySavedBytes = receivedBytes
                            saveDownloadHistory()
                        }

                        item.statusView?.text =
                            "Downloading  •  ${formatDownloadSize(receivedBytes)}" +
                                if (totalBytes >= 0) " / ${formatDownloadSize(totalBytes)}" else ""
                        item.progressView?.apply {
                            isIndeterminate = totalBytes <= 0
                            if (totalBytes > 0) {
                                progress = ((receivedBytes * 100) / totalBytes)
                                    .toInt().coerceIn(0, 100)
                            }
                        }
                    }
                }

                override fun onFinished(download: org.wpewebkit.wpeview.WPEDownload) {
                    // MediaStore copying can involve large files; never do it on WebKit's UI callback thread.
                    runOnUiThread {
                        if (item.privateSessionEnded || downloadItems.none { it === item }) return@runOnUiThread
                        item.status = "Saving"
                        item.task = null
                        renderDownloadManager()
                    }
                    Thread({
                        var savedUri: android.net.Uri? = null
                        try {
                            if (item.privateSessionEnded) {
                                throw java.util.concurrent.CancellationException("Private session ended")
                            }
                            val values = android.content.ContentValues().apply {
                                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, item.fileName)
                                put(
                                    android.provider.MediaStore.MediaColumns.MIME_TYPE,
                                    item.mimeType.ifBlank { "application/octet-stream" }
                                )
                                put(
                                    android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                                    "${android.os.Environment.DIRECTORY_DOWNLOADS}/Zero Browser"
                                )
                                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                            }

                            savedUri = contentResolver.insert(
                                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                values
                            ) ?: throw IllegalStateException("Could not create download file")
                            item.savingUri = savedUri

                            contentResolver.openOutputStream(savedUri)?.use { output ->
                                tempFile.inputStream().buffered().use { input ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        if (item.privateSessionEnded) {
                                            throw java.util.concurrent.CancellationException("Private session ended")
                                        }
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        output.write(buffer, 0, count)
                                    }
                                }
                            } ?: throw IllegalStateException("Could not write download file")

                            if (item.privateSessionEnded) {
                                throw java.util.concurrent.CancellationException("Private session ended")
                            }
                            val completedSize = tempFile.length()
                            val publishedUri = savedUri
                            val publishedRows = contentResolver.update(
                                publishedUri,
                                android.content.ContentValues().apply {
                                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                                },
                                null,
                                null
                            )
                            if (publishedRows <= 0) {
                                throw IllegalStateException("Could not publish downloaded file")
                            }
                            if (item.privateSessionEnded) {
                                contentResolver.delete(publishedUri, null, null)
                                throw java.util.concurrent.CancellationException("Private session ended")
                            }
                            item.savingUri = null
                            tempFile.delete()
                            item.temporaryFile = null

                            runOnUiThread {
                                if (item.privateSessionEnded || downloadItems.none { it === item }) {
                                    runCatching { contentResolver.delete(publishedUri, null, null) }
                                    return@runOnUiThread
                                }
                                item.fileUri = publishedUri
                                item.received = completedSize
                                item.status = "Completed"
                                saveDownloadHistory()
                                renderDownloadManager()
                                Toast.makeText(
                                    this@MainActivity,
                                    "Saved to Downloads/Zero Browser",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        } catch (error: Exception) {
                            savedUri?.let { uri ->
                                runCatching { contentResolver.delete(uri, null, null) }
                            }
                            item.savingUri = null
                            tempFile.delete()
                            item.temporaryFile = null
                            if (error !is java.util.concurrent.CancellationException) {
                                android.util.Log.e("ZeroBrowser", "Download save failed", error)
                            }
                            runOnUiThread {
                                if (item.privateSessionEnded || downloadItems.none { it === item }) return@runOnUiThread
                                item.status = "Failed: ${error.message ?: "Could not save file"}"
                                saveDownloadHistory()
                                renderDownloadManager()
                                Toast.makeText(
                                    this@MainActivity,
                                    "Download save failed",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }, "ZeroDownloadSave").start()
                }

                override fun onFailed(
                    download: org.wpewebkit.wpeview.WPEDownload,
                    errorCode: Int,
                    description: String
                ) {
                    tempFile.delete()
                    item.temporaryFile = null
                    runOnUiThread {
                        if (item.privateSessionEnded || downloadItems.none { it === item }) return@runOnUiThread
                        val wasCancelled = item.status == "Cancelled" ||
                            errorCode == org.wpewebkit.wpeview.WPEDownload.ERROR_CANCELLED
                        item.status = if (wasCancelled) "Cancelled" else "Failed: $description"
                        item.task = null
                        saveDownloadHistory()
                        renderDownloadManager()
                        if (!wasCancelled) {
                            Toast.makeText(
                                this@MainActivity,
                                "Download failed: $description",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            })
        } catch (error: Exception) {
            tempFile.delete()
            item.temporaryFile = null
            if (!item.privateSessionEnded && downloadItems.any { it === item }) {
                item.status = "Failed: ${error.message ?: "Could not start"}"
                item.task = null
                saveDownloadHistory()
                renderDownloadManager()
                android.util.Log.e("ZeroBrowser", "Could not start download", error)
                Toast.makeText(this, "Could not start download", Toast.LENGTH_LONG).show()
            }
        }
    }


    private fun clearPrivateDownloads() {
        val privateItems = downloadItems.filter { it.privateBrowsing }
        privateItems.forEach { item ->
            item.privateSessionEnded = true
            runCatching { item.task?.cancel() }
            item.temporaryFile?.delete()
            item.savingUri?.let { uri ->
                runCatching { contentResolver.delete(uri, null, null) }
            }
            item.savingUri = null
        }
        downloadItems.removeAll { it.privateBrowsing }
        saveDownloadHistory()
    }

    private fun saveDownloadHistory() {
        try {
            val array = org.json.JSONArray()
            downloadItems.filterNot { it.privateBrowsing }.forEach { item ->
                val obj = org.json.JSONObject()
                obj.put("fileName", item.fileName)
                obj.put("mimeType", item.mimeType)
                obj.put("sourceUrl", item.sourceUrl)
                obj.put("received", item.received)
                obj.put("total", item.total)
                obj.put("status", item.status)
                obj.put("fileUri", item.fileUri?.toString() ?: "")
                array.put(obj)
            }
            getSharedPreferences("zero_download_history", MODE_PRIVATE)
                .edit()
                .putString("items", SecureStorage.encrypt(array.toString()))
                .apply()
        } catch (error: Exception) {
            android.util.Log.e("ZeroBrowser", "Could not save download history", error)
        }
    }

    private fun loadDownloadHistory() {
        try {
            val raw = getSharedPreferences("zero_download_history", MODE_PRIVATE)
                .getString("items", "[]") ?: "[]"
            val json = SecureStorage.decrypt(raw) ?: "[]"
            val array = org.json.JSONArray(json)

            downloadItems.clear()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val savedStatus = obj.optString("status", "Interrupted")
                val item = DownloadItem(
                    fileName = obj.optString("fileName", "Unknown file"),
                    mimeType = obj.optString("mimeType", "application/octet-stream"),
                    sourceUrl = obj.optString("sourceUrl", ""),
                    received = obj.optLong("received", 0),
                    total = obj.optLong("total", -1),
                    status = if (savedStatus == "Downloading" || savedStatus == "Saving") "Interrupted" else savedStatus,
                    fileUri = obj.optString("fileUri", "")
                        .takeIf { it.isNotBlank() }
                        ?.let { android.net.Uri.parse(it) }
                )
                downloadItems.add(item)
            }

            saveDownloadHistory()
        } catch (error: Exception) {
            android.util.Log.e("ZeroBrowser", "Could not load download history", error)
        }
    }

    private fun formatDownloadSize(bytes: Long): String {
        if (bytes < 0) return "Unknown size"
        if (bytes < 1024) return "$bytes B"
        if (bytes < 1024 * 1024) return "%.1f KB".format(bytes / 1024.0)
        if (bytes < 1024L * 1024L * 1024L) return "%.1f MB".format(bytes / (1024.0 * 1024.0))
        return "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    }

    private var downloadFilter: String = "All"
    private var downloadSearchQuery: String = ""

    private fun locateDownloadedFile(item: DownloadItem) {
        val googleFilesPkg = "com.google.android.apps.nbu.files"
        val folderUri = android.provider.DocumentsContract.buildTreeDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Download/Zero Browser"
        )
        val pm = packageManager
        var launched = false
        val isInstalled = try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(googleFilesPkg, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(googleFilesPkg, 0)
            }
            true
        } catch (_: Exception) {
            false
        }

        if (isInstalled) {
            try {
                val intent = if (item.fileUri != null) {
                    android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                        setDataAndType(item.fileUri, item.mimeType.ifBlank { "*/*" })
                        setPackage(googleFilesPkg)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                } else {
                    android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                        setDataAndType(folderUri, "resource/folder")
                        setPackage(googleFilesPkg)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                if (intent.resolveActivity(pm) != null) {
                    startActivity(intent)
                    launched = true
                } else {
                    val launchIntent = pm.getLaunchIntentForPackage(googleFilesPkg)
                    if (launchIntent != null) {
                        launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launchIntent)
                        launched = true
                    }
                }
            } catch (_: Exception) {
                launched = false
            }
        }

        if (!launched) {
            try {
                val fallbackIntent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, folderUri)
                }
                startActivity(fallbackIntent)
            } catch (e: Exception) {
                val container = downloadListContainer ?: pageContainer
                com.google.android.material.snackbar.Snackbar.make(
                    container,
                    "Google Files is not installed. You can install it from Google Play.",
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                ).setAction("Install") {
                    try {
                        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$googleFilesPkg")))
                    } catch (_: Exception) {
                        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://play.google.com/store/apps/details?id=$googleFilesPkg")))
                    }
                }.show()
            }
        }
    }

    private fun showDownloadManager() {
        val surface = themedColor(
            com.google.android.material.R.attr.colorSurface,
            R.color.zero_background
        )
        val surfaceContainer = themedColor(
            com.google.android.material.R.attr.colorSurfaceContainer,
            R.color.zero_surface
        )
        val onSurface = themedColor(
            com.google.android.material.R.attr.colorOnSurface,
            R.color.zero_text
        )
        val onSurfaceVariant = themedColor(
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            R.color.zero_hint
        )
        val outline = themedColor(
            com.google.android.material.R.attr.colorOutlineVariant,
            R.color.zero_hint
        )

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, systemBars.top, 0, systemBars.bottom)
            insets
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp, 12.dp, 16.dp, 12.dp)
            setBackgroundColor(surfaceContainer)
        }

        val back = createTransparentIconButton(
            iconRes = R.drawable.ic_arrow_back,
            tint = onSurface,
            contentDescriptionText = "Back"
        ) { downloadDialog?.dismiss() }
        header.addView(back, LinearLayout.LayoutParams(48.dp, 48.dp))

        header.addView(TextView(this).apply {
            text = "Downloads"
            textSize = 22f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(onSurface)
            setPadding(14.dp, 0, 0, 0)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        // Search bar
        val searchCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12.dp, 2.dp, 12.dp, 2.dp)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 22.dp.toFloat()
                setColor(surfaceContainer)
            }
        }
        val searchIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
        }
        searchCard.addView(searchIcon, LinearLayout.LayoutParams(20.dp, 20.dp).apply { marginEnd = 8.dp })
        val searchInput = EditText(this).apply {
            hint = "Search downloads"
            setHintTextColor(onSurfaceVariant)
            setTextColor(onSurface)
            textSize = 14f
            background = null
            setSingleLine(true)
            setText(downloadSearchQuery)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    downloadSearchQuery = s?.toString().orEmpty()
                    renderDownloadManager()
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
        }
        searchCard.addView(searchInput, LinearLayout.LayoutParams(0, -2, 1f))
        val clearBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
            setPadding(4.dp, 4.dp, 4.dp, 4.dp)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                searchInput.setText("")
                downloadSearchQuery = ""
                renderDownloadManager()
            }
        }
        searchCard.addView(clearBtn, LinearLayout.LayoutParams(28.dp, 28.dp))
        root.addView(searchCard, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(16.dp, 10.dp, 16.dp, 8.dp)
        })

        // Filter chips bar
        val chipsScroll = android.widget.HorizontalScrollView(this).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val chipsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16.dp, 0, 16.dp, 8.dp)
        }
        val filterOptions = listOf(
            "All" to R.drawable.ic_chip_all,
            "Images" to R.drawable.ic_chip_image,
            "Videos" to R.drawable.ic_chip_video,
            "Docs" to R.drawable.ic_chip_doc,
            "Others" to R.drawable.ic_chip_other
        )
        fun refreshChips() {
            chipsBar.removeAllViews()
            filterOptions.forEach { (name, iconRes) ->
                val selected = downloadFilter == name
                val chip = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = 36.dp
                    setPadding(12.dp, 6.dp, 14.dp, 6.dp)
                    isClickable = true
                    isFocusable = true
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 18.dp.toFloat()
                        if (selected) {
                            setColor(themedColor(com.google.android.material.R.attr.colorSecondaryContainer, R.color.zero_surface))
                        } else {
                            setColor(surfaceContainer)
                        }
                    }
                    setOnClickListener {
                        downloadFilter = name
                        refreshChips()
                        renderDownloadManager()
                    }
                }
                val chipIcon = ImageView(this).apply {
                    setImageResource(iconRes)
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        if (selected) themedColor(com.google.android.material.R.attr.colorOnSecondaryContainer, R.color.zero_text)
                        else onSurfaceVariant
                    )
                }
                chip.addView(chipIcon, LinearLayout.LayoutParams(18.dp, 18.dp).apply { marginEnd = 6.dp })
                val chipText = TextView(this).apply {
                    text = name
                    textSize = 13f
                    setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    setTextColor(
                        if (selected) themedColor(com.google.android.material.R.attr.colorOnSecondaryContainer, R.color.zero_text)
                        else onSurface
                    )
                }
                chip.addView(chipText)
                chipsBar.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 8.dp })
            }
        }
        refreshChips()
        chipsScroll.addView(chipsBar)
        root.addView(chipsScroll, LinearLayout.LayoutParams(-1, -2))

        val content = android.widget.ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 8.dp, 16.dp, 24.dp)
        }
        content.addView(list)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        downloadListContainer = list

        val dialog = android.app.Dialog(this)
        downloadDialog = dialog
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.MATCH_PARENT
            )
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else false
        }
        dialog.setOnDismissListener {
            downloadDialog = null
            downloadListContainer = null
        }
        renderDownloadManager()
        dialog.show()
        dialog.window?.setLayout(
            android.view.WindowManager.LayoutParams.MATCH_PARENT,
            android.view.WindowManager.LayoutParams.MATCH_PARENT
        )
    }

    private fun renderDownloadManager() {
        val list = downloadListContainer ?: return
        list.removeAllViews()

        val onSurface = themedColor(
            com.google.android.material.R.attr.colorOnSurface,
            R.color.zero_text
        )
        val onSurfaceVariant = themedColor(
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            R.color.zero_hint
        )
        val cardColor = themedColor(
            com.google.android.material.R.attr.colorSurfaceContainer,
            R.color.zero_surface
        )
        val outlineColor = themedColor(
            com.google.android.material.R.attr.colorOutlineVariant,
            R.color.zero_surface
        )

        fun actionIconButton(
            label: String,
            icon: Int,
            onClick: () -> Unit
        ): com.google.android.material.button.MaterialButton {
            return com.google.android.material.button.MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = ""
                contentDescription = label
                setIconResource(icon)
                iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START
                iconPadding = 0
                iconSize = 20.dp
                iconTint = android.content.res.ColorStateList.valueOf(onSurface)
                minWidth = 48.dp
                minimumWidth = 48.dp
                minHeight = 48.dp
                minimumHeight = 48.dp
                insetTop = 0
                insetBottom = 0
                setPadding(0, 0, 0, 0)
                cornerRadius = 24.dp
                strokeColor = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
                backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
                setOnClickListener { onClick() }
            }
        }

        fun addActionRow(card: LinearLayout, buttons: List<com.google.android.material.button.MaterialButton>) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setPadding(0, 8.dp, 0, 0)
            }
            buttons.forEachIndexed { index, button ->
                row.addView(
                    button,
                    LinearLayout.LayoutParams(48.dp, 48.dp).apply {
                        if (index > 0) marginStart = 8.dp
                    }
                )
            }
            card.addView(row)
        }

        // Filtering
        val filtered = downloadItems.filter { item ->
            val matchesSearch = downloadSearchQuery.isBlank() ||
                item.fileName.contains(downloadSearchQuery, ignoreCase = true)
            val ext = item.fileName.substringAfterLast('.', "").lowercase()
            val matchesFilter = when (downloadFilter) {
                "Images" -> item.mimeType.startsWith("image/", ignoreCase = true) ||
                    ext in setOf("jpg", "jpeg", "png", "gif", "webp", "svg", "bmp")
                "Videos" -> item.mimeType.startsWith("video/", ignoreCase = true) ||
                    ext in setOf("mp4", "mkv", "webm", "avi", "mov", "3gp")
                "Docs" -> item.mimeType.startsWith("text/", ignoreCase = true) ||
                    item.mimeType == "application/pdf" ||
                    ext in setOf("pdf", "doc", "docx", "txt", "md", "csv", "json", "xml")
                "Others" -> {
                    val isImg = item.mimeType.startsWith("image/", ignoreCase = true) ||
                        ext in setOf("jpg", "jpeg", "png", "gif", "webp", "svg", "bmp")
                    val isVid = item.mimeType.startsWith("video/", ignoreCase = true) ||
                        ext in setOf("mp4", "mkv", "webm", "avi", "mov", "3gp")
                    val isDoc = item.mimeType.startsWith("text/", ignoreCase = true) ||
                        item.mimeType == "application/pdf" ||
                        ext in setOf("pdf", "doc", "docx", "txt", "md", "csv", "json", "xml")
                    !isImg && !isVid && !isDoc
                }
                else -> true
            }
            matchesSearch && matchesFilter
        }

        if (filtered.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(24.dp, 56.dp, 24.dp, 56.dp)
            }
            empty.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_downloads_empty)
                imageTintList = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
                contentDescription = null
            }, LinearLayout.LayoutParams(64.dp, 64.dp))
            empty.addView(TextView(this).apply {
                text = if (downloadSearchQuery.isNotBlank() || downloadFilter != "All") "No matching downloads" else "No downloads yet"
                textSize = 17f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(onSurface)
                gravity = Gravity.CENTER
                setPadding(0, 16.dp, 0, 4.dp)
            })
            empty.addView(TextView(this).apply {
                text = "Files you download will appear here."
                textSize = 13f
                setTextColor(onSurfaceVariant)
                gravity = Gravity.CENTER
            })
            list.addView(empty)
            return
        }

        filtered.forEach { item ->
            val ext = item.fileName.substringAfterLast('.', "").lowercase()
            val fileIconRes = when {
                item.mimeType.startsWith("image/", ignoreCase = true) ||
                    ext in setOf("jpg", "jpeg", "png", "gif", "webp", "svg") -> R.drawable.ic_chip_image
                item.mimeType.startsWith("video/", ignoreCase = true) ||
                    ext in setOf("mp4", "mkv", "webm", "avi", "mov") -> R.drawable.ic_chip_video
                item.mimeType.startsWith("text/", ignoreCase = true) ||
                    item.mimeType == "application/pdf" ||
                    ext in setOf("pdf", "doc", "docx", "txt", "md") -> R.drawable.ic_chip_doc
                else -> R.drawable.ic_download_file
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16.dp, 14.dp, 16.dp, 14.dp)
                background = com.google.android.material.shape.MaterialShapeDrawable(
                    com.google.android.material.shape.ShapeAppearanceModel.builder()
                        .setAllCorners(com.google.android.material.shape.RoundedCornerTreatment())
                        .setAllCornerSizes(20.dp.toFloat())
                        .build()
                ).apply {
                    fillColor = android.content.res.ColorStateList.valueOf(cardColor)
                }
            }
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(ImageView(this).apply {
                setImageResource(fileIconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(onSurface)
                contentDescription = null
            }, LinearLayout.LayoutParams(28.dp, 28.dp))
            titleRow.addView(TextView(this).apply {
                text = item.fileName
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(onSurface)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(12.dp, 0, 0, 0)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(titleRow)

            val statusLabel = TextView(this).apply {
                text = "${item.status}  •  ${formatDownloadSize(item.received)}" +
                    if (item.total >= 0) " / ${formatDownloadSize(item.total)}" else ""
                textSize = 12f
                setTextColor(onSurfaceVariant)
                setPadding(40.dp, 6.dp, 0, 8.dp)
            }
            item.statusView = statusLabel
            card.addView(statusLabel)

            if (item.status == "Downloading" || item.status == "Saving") {
                val primaryColor = themedColor(
                    com.google.android.material.R.attr.colorPrimary,
                    R.color.zero_accent
                )
                val progress = android.widget.ProgressBar(
                    this, null, android.R.attr.progressBarStyleHorizontal
                ).apply {
                    max = 100
                    progress = if (item.total > 0) {
                        ((item.received * 100) / item.total).toInt().coerceIn(0, 100)
                    } else 0
                    isIndeterminate = item.total <= 0
                    progressTintList = android.content.res.ColorStateList.valueOf(primaryColor)
                    indeterminateTintList = android.content.res.ColorStateList.valueOf(primaryColor)
                }
                item.progressView = progress
                card.addView(progress, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 6.dp
                ).apply { bottomMargin = 12.dp })

                if (item.status == "Downloading") {
                    addActionRow(card, listOf(
                        actionIconButton("Cancel", R.drawable.ic_download_cancel) {
                            val activeTask = item.task
                            item.status = "Cancelled"
                            item.task = null
                            activeTask?.cancel()
                            item.temporaryFile?.delete()
                            item.temporaryFile = null
                            saveDownloadHistory()
                            renderDownloadManager()
                        }
                    ))
                }
            } else if (item.status == "Completed" && item.fileUri != null) {
                val buttons = mutableListOf<com.google.android.material.button.MaterialButton>()
                buttons.add(actionIconButton("Open", R.drawable.ic_download_open) {
                    try {
                        val intent = android.content.Intent(
                            android.content.Intent.ACTION_VIEW
                        ).apply {
                            setDataAndType(
                                item.fileUri,
                                item.mimeType.ifBlank { "*/*" }
                            )
                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(intent)
                    } catch (error: Exception) {
                        Toast.makeText(
                            this@MainActivity,
                            "No app found to open this file",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                })
                buttons.add(actionIconButton("Share", R.drawable.ic_download_share) {
                    try {
                        val shareIntent = android.content.Intent(
                            android.content.Intent.ACTION_SEND
                        ).apply {
                            type = item.mimeType.ifBlank { "*/*" }
                            putExtra(android.content.Intent.EXTRA_STREAM, item.fileUri)
                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(
                            android.content.Intent.createChooser(
                                shareIntent,
                                "Share ${item.fileName}"
                            )
                        )
                    } catch (error: Exception) {
                        Toast.makeText(
                            this@MainActivity,
                            "Could not share this file",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                })
                buttons.add(actionIconButton("Show in Google Files", R.drawable.ic_download_folder) {
                    locateDownloadedFile(item)
                })
                buttons.add(actionIconButton("Delete", R.drawable.ic_download_delete) {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                        .setTitle("Remove download entry?")
                        .setMessage(
                            "This removes the entry from Zero Browser history. " +
                                "The downloaded file itself will remain on your device."
                        )
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove") { _, _ ->
                            downloadItems.remove(item)
                            saveDownloadHistory()
                            renderDownloadManager()
                        }
                        .show()
                })
                addActionRow(card, buttons)
            } else {
                // Cancelled or Failed
                val buttons = mutableListOf<com.google.android.material.button.MaterialButton>()
                if (item.sourceUrl.isNotBlank()) {
                    buttons.add(actionIconButton("Retry", R.drawable.ic_download_retry) {
                        val targetPage = tabs.getOrNull(activeTabIndex)?.getPage()
                            ?: tabs.firstNotNullOfOrNull { it.getPage() }
                        if (targetPage == null) {
                            Toast.makeText(this@MainActivity, "Open a tab to retry this download", Toast.LENGTH_SHORT).show()
                        } else {
                            downloadItems.remove(item)
                            saveDownloadHistory()
                            renderDownloadManager()
                            targetPage.downloadUrl(item.sourceUrl)
                            Toast.makeText(this@MainActivity, "Retrying download...", Toast.LENGTH_SHORT).show()
                        }
                    })
                }
                buttons.add(actionIconButton("Remove", R.drawable.ic_download_delete) {
                    downloadItems.remove(item)
                    saveDownloadHistory()
                    renderDownloadManager()
                })
                addActionRow(card, buttons)
            }

            list.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 12.dp })
        }
    }

    private fun updateKeepScreenOn() {
        val isActiveTabPlaying = ::browser.isInitialized &&
            browser !in homeTabs &&
            browser.visibility == View.VISIBLE &&
            (browser in audioPlayingTabs || browser.isPlayingAudio)
        if (BrowserPowerPolicy.shouldKeepScreenOn(fullscreenView != null, isActiveTabPlaying)) {
            window.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        } else {
            window.clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
    }

    private fun canCreateTab(isPrivate: Boolean = false): Boolean {
        val tabCount = tabs.count { tab ->
            tab !in popupTabs && (tab in privateTabs) == isPrivate
        }

        val maxTabs = maxTabsForDevice()
        if (tabCount < maxTabs) return true

        val message = if (isPrivate) {
            "Maximum $maxTabs private tabs allowed"
        } else {
            "Maximum $maxTabs normal tabs allowed"
        }

        android.widget.Toast.makeText(
            this,
            message,
            android.widget.Toast.LENGTH_SHORT
        ).show()
        return false
    }

    private fun createNewTab(isPrivate: Boolean = false): Boolean {
        if (!canCreateTab(isPrivate = isPrivate)) return false

        val newTab = createBrowserTab(isPrivate = isPrivate)
        tabs.add(newTab)
        if (isPrivate) privateTabs.add(newTab)
        homeTabs.add(newTab)
        pageContainer.addView(
            newTab,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        switchToTab(tabs.lastIndex)
        return true
    }

    private fun createPrivateTab(): Boolean = createNewTab(isPrivate = true)

    private fun tabPreviewKey(tab: WebView): String {
        return tabIds[tab] ?: java.util.UUID.randomUUID().toString().also { tabIds[tab] = it }
    }

    private fun tabPreviewDir(): java.io.File = java.io.File(cacheDir, "tab-previews")

    private fun tabPreviewFile(key: String): java.io.File = java.io.File(tabPreviewDir(), "$key.webp")

    private fun runPreviewIo(task: () -> Unit) {
        if (!previewIoExecutor.isShutdown) {
            runCatching { previewIoExecutor.execute(task) }
        }
    }

    private fun removeTabPreview(tab: WebView) {
        val key = tabIds[tab] ?: return
        tabPreviewCache.remove(key)
        runPreviewIo {
            runCatching { tabPreviewFile(key).delete() }
        }
    }

    private fun clearAllTabPreviews() {
        tabPreviewCache.evictAll()
        runPreviewIo {
            runCatching { tabPreviewDir().deleteRecursively() }
        }
    }

    private fun cropTopToPreview(
        source: android.graphics.Bitmap,
        targetW: Int,
        targetH: Int
    ): android.graphics.Bitmap? {
        if (source.isRecycled || source.width <= 1 || source.height <= 1) return null
        return runCatching {
            val out = android.graphics.Bitmap.createBitmap(
                targetW,
                targetH,
                android.graphics.Bitmap.Config.RGB_565
            )
            val canvas = android.graphics.Canvas(out)
            val scale = targetW.toFloat() / source.width.toFloat()
            val matrix = android.graphics.Matrix().apply { setScale(scale, scale) }
            val paint = android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG
            )
            canvas.drawBitmap(source, matrix, paint)
            out
        }.getOrNull()
    }

    private fun storeTabPreview(tab: WebView, preview: android.graphics.Bitmap) {
        if (tab !in tabs || tab in privateTabs || tab in homeTabs) return
        val key = tabPreviewKey(tab)
        tabPreviewCache.put(key, preview)
        runPreviewIo {
            runCatching {
                val dir = tabPreviewDir()
                if (!dir.exists() && !dir.mkdirs()) return@runPreviewIo
                val tmp = java.io.File(dir, "$key.webp.tmp")
                val dest = tabPreviewFile(key)
                java.io.FileOutputStream(tmp).use { output ->
                    preview.compress(android.graphics.Bitmap.CompressFormat.WEBP_LOSSY, 85, output)
                }
                if (!tmp.renameTo(dest)) tmp.delete()
            }
        }
    }

    private fun loadTabPreviewFromDisk(
        tab: WebView,
        onLoaded: (android.graphics.Bitmap?) -> Unit
    ) {
        if (tab !in tabs || tab in privateTabs || tab in homeTabs) {
            onLoaded(null)
            return
        }
        val key = tabPreviewKey(tab)
        tabPreviewCache.get(key)?.let { cached ->
            if (!cached.isRecycled) {
                onLoaded(cached)
                return
            }
            tabPreviewCache.remove(key)
        }
        runPreviewIo {
            val file = tabPreviewFile(key)
            val decoded = if (file.isFile) {
                runCatching { android.graphics.BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            } else {
                null
            }
            adblockHandler.post {
                if (decoded != null && tab in tabs && tab !in privateTabs && tab !in homeTabs) {
                    tabPreviewCache.put(key, decoded)
                    onLoaded(decoded)
                } else {
                    decoded?.recycle()
                    onLoaded(null)
                }
            }
        }
    }

    private fun captureSnapshotFallback(
        tab: WebView,
        targetW: Int,
        targetH: Int,
        onCaptured: ((android.graphics.Bitmap?) -> Unit)?
    ) {
        if (tab !in tabs || tab in homeTabs || tab in privateTabs || isFinishing || isDestroyed) {
            onCaptured?.invoke(null)
            return
        }
        val viewW = tab.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val viewH = tab.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val sampleH = (targetW.toFloat() * viewH / viewW.coerceAtLeast(1)).toInt().coerceIn(320, 1600)
        runCatching {
            tab.captureSnapshot(WebView.SNAPSHOT_REGION_VISIBLE, targetW, sampleH) { raw ->
                if (raw == null) {
                    onCaptured?.invoke(null)
                    return@captureSnapshot
                }
                val cropped = cropTopToPreview(raw, targetW, targetH)
                if (cropped !== raw) raw.recycle()
                if (cropped != null && tab in tabs && tab !in privateTabs && tab !in homeTabs) {
                    storeTabPreview(tab, cropped)
                    onCaptured?.invoke(cropped)
                } else {
                    cropped?.recycle()
                    onCaptured?.invoke(null)
                }
            }
        }.onFailure {
            onCaptured?.invoke(null)
        }
    }

    private fun captureTabPreview(
        tab: WebView,
        onCaptured: ((android.graphics.Bitmap?) -> Unit)? = null
    ) {
        if (tab !in tabs || tab in homeTabs || tab in privateTabs || isFinishing || isDestroyed) {
            onCaptured?.invoke(null)
            return
        }
        val cardW = (resources.displayMetrics.widthPixels - 52.dp).coerceAtLeast(320)
        val cardH = 180.dp.coerceAtLeast(180)
        val targetW = 640
        val targetH = (targetW.toFloat() * cardH / cardW.toFloat()).toInt().coerceIn(240, 480)

        val surfaceView = if (tab.visibility == View.VISIBLE && tab.isAttachedToWindow) {
            (0 until tab.childCount)
                .asSequence()
                .map { tab.getChildAt(it) }
                .filterIsInstance<android.view.SurfaceView>()
                .firstOrNull()
        } else {
            null
        }

        if (surfaceView != null && surfaceView.width > 0 && surfaceView.height > 0 &&
            surfaceView.holder.surface.isValid
        ) {
            val sampleH = (targetW.toFloat() * surfaceView.height / surfaceView.width.coerceAtLeast(1))
                .toInt()
                .coerceIn(1, 1600)
            val raw = runCatching {
                android.graphics.Bitmap.createBitmap(
                    targetW,
                    sampleH,
                    android.graphics.Bitmap.Config.ARGB_8888
                )
            }.getOrNull()
            if (raw != null) {
                try {
                    android.view.PixelCopy.request(
                        surfaceView,
                        raw,
                        { copyResult ->
                            if (copyResult == android.view.PixelCopy.SUCCESS && !isFinishing && !isDestroyed) {
                                val cropped = cropTopToPreview(raw, targetW, targetH)
                                if (cropped !== raw) raw.recycle()
                                if (cropped != null && tab in tabs && tab !in privateTabs && tab !in homeTabs) {
                                    storeTabPreview(tab, cropped)
                                    onCaptured?.invoke(cropped)
                                } else {
                                    cropped?.recycle()
                                    onCaptured?.invoke(null)
                                }
                            } else {
                                raw.recycle()
                                captureSnapshotFallback(tab, targetW, targetH, onCaptured)
                            }
                        },
                        adblockHandler
                    )
                    return
                } catch (_: Exception) {
                    raw.recycle()
                }
            }
        }
        captureSnapshotFallback(tab, targetW, targetH, onCaptured)
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return

        val previousTab = if (::browser.isInitialized) browser else null
        if (previousTab != null && previousTab !== tabs[index] && previousTab in tabs && previousTab !in homeTabs) {
            captureTabScrollPosition(previousTab)
            if (previousTab !in privateTabs) {
                captureTabPreview(previousTab)
            }
        }

        fullscreenView?.takeIf { it !== tabs[index] }?.exitFullscreen()

        activeTabIndex = index
        browser = tabs[index]
        updateWindowSecureFlag()
        updateAddressBarInputPrivacy()
        if (findTarget != null && findTarget !== browser) findDialog?.dismiss()

        for (tab in tabs) {
            if (tab === browser) {
                tab.visibility = View.VISIBLE
                tab.alpha = 1f
                tab.isClickable = true
                tab.isFocusable = true
                tab.isFocusableInTouchMode = true
            } else {
                // WPE WebView renders through a SurfaceView. Alpha=0 does not
                // reliably hide its independent surface and can cover the
                // selected tab (notably while YouTube is playing audio).
                // GONE unmaps the inactive surface; WebKit keeps media playing
                // in the background unless audible-page-visibility is required.
                tab.visibility = View.GONE
                tab.alpha = 1f
                tab.isClickable = false
                tab.isFocusable = false
                tab.isFocusableInTouchMode = false
            }
        }

        bottomNavRevealed = false
        setToolbarCompact(false)
        if (browser in homeTabs) {
            if (previousTab !== browser) {
                homeSearchInput?.text?.clear()
            }
            refreshHomeShortcuts()
            userStoppedTabs.add(browser)
            browser.stopLoading()
            loadingTabs.remove(browser)
            browser.visibility = View.GONE
            homeScreen.visibility = View.VISIBLE
            homeScreen.bringToFront()
            setTopToolbarVisible(visible = isBottomAddressBar(), animate = false)
            pageMenuButton.visibility = View.GONE
            reloadButton.visibility = View.GONE
            addressBar.hint = if (browser in privateTabs) "Search privately or enter URL" else "Search or enter website"
            addressBar.text.clear()
        } else {
            homeScreen.visibility = View.GONE
            browser.visibility = View.VISIBLE
            browser.bringToFront()
            setTopToolbarVisible(visible = true, animate = false)
            if (!addressBar.hasFocus()) {
                pageMenuButton.visibility = View.VISIBLE
                reloadButton.visibility = View.VISIBLE
            }
            if (addressBar.hasFocus()) {
                addressBar.setText(browser.url ?: "")
                addressBar.selectAll()
            } else {
                showCleanUrlInAddressBar(browser)
            }
            restoreTabScrollIfNeeded(browser, browser.url.orEmpty())
            if (terminatedTabs.remove(browser) && !browser.url.isNullOrBlank()) {
                browser.reload()
            }
        }
        updateSecurityIndicator(browser, browser.url.orEmpty())
        updateLoadingUi()
        updateKeepScreenOn()

        updateNavigationButtons()
        updateTabButton()
        syncOfflineErrorOverlay()
        syncBottomChromeStyle(animate = false)
    }

    private fun isDeviceOnline(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun retryActiveOfflineTabIfOnline() {
        runOnUiThread {
            if (isFinishing || isDestroyed || !::browser.isInitialized || browser in homeTabs) return@runOnUiThread
            val failed = offlineErrorByTab[browser] ?: return@runOnUiThread
            if (!isDeviceOnline()) return@runOnUiThread
            offlineErrorByTab.remove(browser)
            syncOfflineErrorOverlay()
            loadUrlWithHttpsFirst(browser, failed.first)
        }
    }

    private fun buildOfflineErrorOverlay(): LinearLayout {
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32.dp, 32.dp, 32.dp, 32.dp)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_offline_wifi)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        offlineIconView = icon
        overlay.addView(icon, LinearLayout.LayoutParams(56.dp, 56.dp).apply {
            bottomMargin = 18.dp
        })
        val title = TextView(this).apply {
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        offlineTitleView = title
        overlay.addView(title, LinearLayout.LayoutParams(-2, -2).apply {
            bottomMargin = 8.dp
        })
        val subtitle = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.25f)
        }
        offlineSubtitleView = subtitle
        overlay.addView(subtitle, LinearLayout.LayoutParams(-2, -2).apply {
            bottomMargin = 10.dp
        })
        val codeView = TextView(this).apply {
            textSize = 11.5f
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
        }
        offlineCodeView = codeView
        overlay.addView(codeView, LinearLayout.LayoutParams(-2, -2).apply {
            bottomMargin = 22.dp
        })
        val retryBtn = com.google.android.material.button.MaterialButton(this).apply {
            text = "Try again"
            isAllCaps = false
            cornerRadius = 20.dp
            minimumHeight = 44.dp
            setPadding(24.dp, 0, 24.dp, 0)
            setOnClickListener {
                if (!::browser.isInitialized || browser in homeTabs) return@setOnClickListener
                val failed = offlineErrorByTab.remove(browser)
                syncOfflineErrorOverlay()
                val targetUrl = failed?.first ?: browser.url.orEmpty()
                if (targetUrl.isNotBlank() && targetUrl != "about:blank") {
                    loadUrlWithHttpsFirst(browser, targetUrl)
                } else {
                    browser.reload()
                }
            }
        }
        offlineRetryButton = retryBtn
        overlay.addView(retryBtn, LinearLayout.LayoutParams(-2, -2))
        updateOfflineOverlayTheme()
        return overlay
    }

    private fun updateOfflineOverlayTheme() {
        val bg = themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background)
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val onVariant = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        val primary = themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent)
        val onPrimary = themedColor(com.google.android.material.R.attr.colorOnPrimary, android.R.color.white)
        offlineErrorOverlay?.setBackgroundColor(bg)
        offlineIconView?.imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
        offlineTitleView?.setTextColor(onSurface)
        offlineSubtitleView?.setTextColor(onVariant)
        offlineCodeView?.setTextColor(onVariant)
        offlineRetryButton?.backgroundTintList = android.content.res.ColorStateList.valueOf(primary)
        offlineRetryButton?.setTextColor(onPrimary)
    }

    private fun syncOfflineErrorOverlay() {
        val overlay = offlineErrorOverlay ?: return
        if (!::browser.isInitialized || browser in homeTabs) {
            overlay.visibility = View.GONE
            return
        }
        val errorState = offlineErrorByTab[browser]
        if (errorState == null) {
            overlay.visibility = View.GONE
            return
        }
        val online = isDeviceOnline()
        val errorLabel = when (errorState.second) {
            org.wpewebkit.wpeview.WPEResourceError.ERROR_HOST_LOOKUP ->
                if (online) "ERR_NAME_NOT_RESOLVED" else "ERR_INTERNET_DISCONNECTED"
            org.wpewebkit.wpeview.WPEResourceError.ERROR_TIMEOUT -> "ERR_CONNECTION_TIMED_OUT"
            org.wpewebkit.wpeview.WPEResourceError.ERROR_CONNECT ->
                if (online) "ERR_CONNECTION_REFUSED" else "ERR_INTERNET_DISCONNECTED"
            org.wpewebkit.wpeview.WPEResourceError.ERROR_REDIRECT_LOOP -> "ERR_TOO_MANY_REDIRECTS"
            else -> if (online) "ERR_CONNECTION_FAILED" else "ERR_INTERNET_DISCONNECTED"
        }
        offlineTitleView?.text = if (online) "This site can't be reached" else "No internet connection"
        offlineSubtitleView?.text = if (online) {
            "The webpage couldn't be loaded. Check the web address or try again."
        } else {
            "Check your Wi-Fi or mobile data connection, or turn off Airplane mode."
        }
        offlineCodeView?.text = errorLabel
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
    }

    private fun updateLoadingUi() {
        if (!::pageProgress.isInitialized || !::reloadButton.isInitialized || !::browser.isInitialized) return

        val pageVisible = browser.visibility == View.VISIBLE && browser !in homeTabs
        val isLoading = pageVisible && browser in loadingTabs
        if (lastLoadingUiPageVisible == pageVisible && lastLoadingUiIsLoading == isLoading) return
        lastLoadingUiPageVisible = pageVisible
        lastLoadingUiIsLoading = isLoading

        pageProgress.visibility = if (isLoading) View.VISIBLE else View.GONE
        if (!isLoading) pageProgress.progress = 0
        updateRightAddressButton()
    }

    private fun updateRightAddressButton() {
        if (!::reloadButton.isInitialized || !::addressBar.isInitialized || !::browser.isInitialized) return
        val focused = addressBar.hasFocus()
        if (focused) {
            val hasText = addressBar.text.isNotEmpty()
            reloadButton.setImageResource(R.drawable.ic_browser_stop)
            reloadButton.contentDescription = "Clear address"
            reloadButton.isEnabled = hasText
            reloadButton.alpha = if (hasText) 1f else 0.3f
            return
        }
        reloadButton.alpha = 1f
        val pageVisible = browser.visibility == View.VISIBLE && browser !in homeTabs
        val isLoading = pageVisible && browser in loadingTabs
        reloadButton.setImageResource(if (isLoading) R.drawable.ic_browser_stop else R.drawable.ic_browser_reload)
        reloadButton.contentDescription = if (isLoading) "Stop loading" else "Reload page"
        reloadButton.isEnabled = pageVisible
    }

    private fun showPageMenu(anchor: View) {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val surface = themedColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.zero_surface)

        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8.dp, 8.dp, 8.dp, 8.dp)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 18.dp.toFloat()
                setColor(surface)
            }
        }
        val popup = PopupWindow(menu, 240.dp, -2, true).apply {
            elevation = 12.dp.toFloat()
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            isOutsideTouchable = true
        }
        val desktopEnabled = prefs.getBoolean("desktop_site", false)
        val actions: List<Triple<Int, String, () -> Unit>> = listOf(
            Triple(R.drawable.ic_nav_bookmark_add, "Add bookmark") { addBookmark() },
            Triple(R.drawable.ic_settings_zoom, "Page zoom") { showPageZoom() },
            Triple(
                R.drawable.ic_menu_desktop,
                if (desktopEnabled) "Request mobile site" else "Request desktop site"
            ) {
                val next = !desktopEnabled
                prefs.edit().putBoolean("desktop_site", next).apply()
                tabs.forEach { tab -> applyDesktopSite(tab, next) }
                tabs.getOrNull(activeTabIndex)?.reload()
            },
            Triple(R.drawable.ic_menu_find, "Find in page") { showFindInPage() },
            Triple(R.drawable.ic_security_lock, "Connection security") { showConnectionSecurityDetails() },
            Triple(R.drawable.ic_menu_shield, "Protection dashboard") { showPrivacyDashboard() },
            Triple(R.drawable.ic_download_share, "Share page") {
                val url = if (browser in homeTabs) "" else browser.url.orEmpty()
                if (url.isNotBlank() && url != "about:blank") {
                    val share = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_TEXT, url)
                    }
                    startActivity(android.content.Intent.createChooser(share, "Share page"))
                } else {
                    Toast.makeText(this, "Open a website to share", Toast.LENGTH_SHORT).show()
                }
            }
        )
        actions.forEach { (iconRes, label, action) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = 46.dp
                setPadding(12.dp, 8.dp, 12.dp, 8.dp)
                isClickable = true
                isFocusable = true
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener {
                    popup.dismiss()
                    action()
                }
            }
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(onSurface)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(icon, LinearLayout.LayoutParams(20.dp, 20.dp).apply {
                marginEnd = 12.dp
            })
            val text = TextView(this).apply {
                this.text = label
                textSize = 14f
                setTextColor(onSurface)
            }
            row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            menu.addView(row)
        }
        if (isBottomAddressBar()) {
            menu.measure(
                View.MeasureSpec.makeMeasureSpec(240.dp, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val loc = IntArray(2)
            anchor.getLocationInWindow(loc)
            val yAbove = (loc[1] - menu.measuredHeight - 8.dp).coerceAtLeast(8.dp)
            popup.showAtLocation(anchor, Gravity.NO_GRAVITY, loc[0], yAbove)
        } else {
            popup.showAsDropDown(anchor, 0, 8.dp)
        }
    }

    private fun updateAddressBarStartPadding() {
        if (!::addressBar.isInitialized || !::securityIndicator.isInitialized) return
        val focused = addressBar.hasFocus()
        val startPadding = when {
            focused -> 12.dp
            securityIndicator.visibility == View.VISIBLE -> 2.dp
            else -> 8.dp
        }
        val endPadding = when {
            focused -> 4.dp
            securityIndicator.visibility == View.VISIBLE -> 4.dp
            else -> 8.dp
        }
        addressBar.setPadding(startPadding, 0, endPadding, 0)
    }

    private fun setSecurityIndicatorGone() {
        if (!::securityIndicator.isInitialized) return
        securityIndicator.visibility = View.GONE
        updateAddressBarStartPadding()
    }

    private fun showCleanUrlInAddressBar(view: WebView, overrideUrl: String? = null) {
        if (!::addressBar.isInitialized || view !== browser || view in homeTabs) return
        val displayHost = BrowserUrlResolver.formatDisplayHost(overrideUrl ?: view.url)
        addressBar.setText(displayHost)
        addressBar.setSelection(0)
    }

    private fun captureTabScrollPosition(view: WebView) {
        val currentUrl = view.url.orEmpty()
        if (view in homeTabs || currentUrl.isBlank() || currentUrl == "about:blank") return
        view.evaluateJavascript(
            "(function(){return {x: window.scrollX || 0, y: window.scrollY || 0};})()"
        ) { result ->
            val obj = runCatching {
                when (val parsed = org.json.JSONTokener(result).nextValue()) {
                    is org.json.JSONObject -> parsed
                    is String -> org.json.JSONObject(parsed)
                    else -> null
                }
            }.getOrNull() ?: return@evaluateJavascript
            val sx = obj.optDouble("x", 0.0)
            val sy = obj.optDouble("y", 0.0)
            if (sx > 0.0 || sy > 0.0) {
                tabScrollPositions[view] = Triple(currentUrl, sx, sy)
            } else {
                tabScrollPositions.remove(view)
            }
        }
    }

    private fun restoreTabScrollIfNeeded(view: WebView, url: String) {
        val saved = tabScrollPositions[view] ?: return
        if (saved.first != url || (saved.second <= 0.0 && saved.third <= 0.0)) return
        val sx = saved.second
        val sy = saved.third
        view.postDelayed({
            if (view !in tabs || view in homeTabs || view.url != url || isFinishing || isDestroyed) {
                return@postDelayed
            }
            view.evaluateJavascript(
                "(function(){if((window.scrollX||0)===0&&(window.scrollY||0)===0){window.scrollTo($sx,$sy);}})()",
                null
            )
        }, 60L)
    }

    private fun isBottomAddressBar(overridePos: String? = null): Boolean {
        val pos = overridePos ?: getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getString("address_bar_position", "bottom")
        return pos != "top"
    }

    private fun applyAddressBarPosition(overridePos: String? = null) {
        if (!::rootContainer.isInitialized || !::toolbar.isInitialized ||
            !::pageProgress.isInitialized || !::contentFrame.isInitialized ||
            !::navigationBar.isInitialized
        ) return
        val bottom = isBottomAddressBar(overridePos)
        bottomNavRevealed = false
        setToolbarCompact(false)
        rootContainer.removeView(toolbar)
        rootContainer.removeView(pageProgress)
        rootContainer.removeView(contentFrame)
        rootContainer.removeView(navigationBar)
        contentFrame.removeView(toolbar)
        contentFrame.removeView(pageProgress)

        val bg = themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background)
        if (bottom) {
            rootContainer.addView(
                contentFrame,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            )
            rootContainer.addView(
                navigationBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 46.dp)
            )
            contentFrame.addView(
                pageProgress,
                FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2.dp).apply {
                    gravity = Gravity.BOTTOM
                }
            )
            contentFrame.addView(
                toolbar,
                FrameLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.BOTTOM
                }
            )
            toolbar.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            toolbar.gravity = Gravity.CENTER_VERTICAL
            addressBarContainer.elevation = 0f
            addressBarContainer.alpha = 1f
            searchBarShape.shadowCompatibilityMode =
                com.google.android.material.shape.MaterialShapeDrawable.SHADOW_COMPAT_MODE_NEVER
            syncBottomChromeStyle(animate = false)
        } else {
            rootContainer.addView(
                toolbar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            rootContainer.addView(
                pageProgress,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2.dp)
            )
            rootContainer.addView(
                contentFrame,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            )
            rootContainer.addView(
                navigationBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 46.dp)
            )
            toolbar.setBackgroundColor(bg)
            toolbar.gravity = Gravity.CENTER_VERTICAL
            toolbar.setPadding(12.dp, 8.dp, 12.dp, 8.dp)
            searchBarShape.shapeAppearanceModel = com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCornerSizes(22.dp.toFloat())
                .build()
            addressBarContainer.layoutParams = LinearLayout.LayoutParams(0, 44.dp, 1f)
            addressBarContainer.elevation = 0f
            addressBarContainer.alpha = 1f
            addressBar.textSize = 15f
        }
        if (::shortcutsContainer.isInitialized) {
            refreshHomeShortcuts()
        }
        if (::browser.isInitialized) {
            val onHome = browser in homeTabs
            setTopToolbarVisible(visible = bottom || !onHome, animate = false)
            if (::pageMenuButton.isInitialized && ::reloadButton.isInitialized) {
                pageMenuButton.visibility = if (onHome || addressBar.hasFocus()) View.GONE else View.VISIBLE
                reloadButton.visibility = if (onHome) View.GONE else View.VISIBLE
            }
        }
        syncBottomChromeStyle(animate = false)
    }

    private fun beginSmoothBarTransition() {
        if (!::rootContainer.isInitialized || !rootContainer.isLaidOut) return
        val transition = android.transition.TransitionSet().apply {
            ordering = android.transition.TransitionSet.ORDERING_TOGETHER
            addTransition(android.transition.ChangeBounds().setDuration(240L))
            addTransition(android.transition.Fade(android.transition.Fade.IN).setDuration(200L))
            addTransition(android.transition.Fade(android.transition.Fade.OUT).setDuration(150L))
            interpolator = android.view.animation.DecelerateInterpolator(2.0f)
        }
        android.transition.TransitionManager.beginDelayedTransition(rootContainer, transition)
    }

    private fun syncNavigationBarVisibility(animate: Boolean = false) {
        if (!::navigationBar.isInitialized) return
        val hideForFullscreen = fullscreenView != null
        val hideForKeyboard = keyboardVisible
        val hideForBottomUnrevealed = isBottomAddressBar() && !bottomNavRevealed
        val nextVisibility = if (hideForFullscreen || hideForKeyboard || hideForBottomUnrevealed || toolbarCompact) {
            View.GONE
        } else {
            View.VISIBLE
        }
        if (navigationBar.visibility == nextVisibility) return
        if (animate) beginSmoothBarTransition()
        navigationBar.visibility = nextVisibility
    }

    private fun syncBottomChromeStyle(animate: Boolean = false) {
        if (!::toolbar.isInitialized || !::addressBarContainer.isInitialized || !::navigationBar.isInitialized) return
        if (animate) beginSmoothBarTransition()
        syncNavigationBarVisibility(animate = false)
        if (!isBottomAddressBar()) {
            toolbar.gravity = Gravity.CENTER_VERTICAL
            toolbar.setPadding(12.dp, 8.dp, 12.dp, 8.dp)
            addressBarContainer.layoutParams = LinearLayout.LayoutParams(0, 44.dp, 1f)
            addressBarContainer.elevation = 0f
            addressBar.textSize = 15f
            searchBarShape.shapeAppearanceModel = com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCornerSizes(22.dp.toFloat())
                .build()
            return
        }
        addressBarContainer.elevation = 0f
        if (toolbarCompact) return
        val onHome = ::browser.isInitialized && browser in homeTabs
        val focused = ::addressBar.isInitialized && addressBar.hasFocus()
        val navVisible = navigationBar.visibility == View.VISIBLE
        toolbar.gravity = Gravity.CENTER_VERTICAL
        if (onHome && !focused) {
            val bottomPad = if (navVisible) 12.dp else 20.dp
            toolbar.setPadding(28.dp, 8.dp, 28.dp, bottomPad)
            addressBarContainer.layoutParams = LinearLayout.LayoutParams(0, 56.dp, 1f)
            addressBar.textSize = 15.5f
            searchBarShape.shapeAppearanceModel = com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCornerSizes(28.dp.toFloat())
                .build()
        } else {
            val bottomPad = if (navVisible && !keyboardVisible) 12.dp else 8.dp
            toolbar.setPadding(14.dp, 8.dp, 14.dp, bottomPad)
            addressBarContainer.layoutParams = LinearLayout.LayoutParams(0, 50.dp, 1f)
            addressBar.textSize = 15.5f
            searchBarShape.shapeAppearanceModel = com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCornerSizes(25.dp.toFloat())
                .build()
        }
    }

    private fun setToolbarCompact(compact: Boolean) {
        if (!::toolbar.isInitialized || !::addressBarContainer.isInitialized || !::navigationBar.isInitialized) return
        val allowCompact = compact && isBottomAddressBar() &&
            ::browser.isInitialized && browser !in homeTabs && !addressBar.hasFocus()
        if (toolbarCompact == allowCompact) return
        beginSmoothBarTransition()
        toolbarCompact = allowCompact

        if (allowCompact) {
            syncNavigationBarVisibility(animate = false)
            if (::pageMenuButton.isInitialized) pageMenuButton.visibility = View.GONE
            if (::reloadButton.isInitialized) reloadButton.visibility = View.GONE
            toolbar.gravity = Gravity.CENTER
            toolbar.setPadding(14.dp, 4.dp, 14.dp, 10.dp)
            addressBarContainer.layoutParams = LinearLayout.LayoutParams(236.dp, 38.dp)
            addressBarContainer.elevation = 0f
            addressBar.textSize = 13f
            searchBarShape.shapeAppearanceModel = com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCornerSizes(19.dp.toFloat())
                .build()
        } else {
            val onHome = ::browser.isInitialized && browser in homeTabs
            if (::pageMenuButton.isInitialized) {
                pageMenuButton.visibility = if (onHome || addressBar.hasFocus()) View.GONE else View.VISIBLE
            }
            if (::reloadButton.isInitialized) {
                reloadButton.visibility = if (onHome) View.GONE else View.VISIBLE
            }
            syncBottomChromeStyle(animate = false)
        }
    }

    private fun setTopToolbarVisible(visible: Boolean, animate: Boolean) {
        if (!::toolbar.isInitialized) return
        val shouldShow = visible && fullscreenView == null
        topToolbarTargetVisible = shouldShow
        toolbar.animate().cancel()

        if (shouldShow) {
            val alreadyVisible = toolbar.visibility == View.VISIBLE && toolbar.alpha >= 0.99f && toolbar.translationY == 0f
            if (alreadyVisible) return
            if (animate) {
                val offsetMag = (toolbar.height.takeIf { it > 0 } ?: 68.dp).toFloat()
                val startOffset = if (isBottomAddressBar()) offsetMag else -offsetMag
                if (toolbar.visibility != View.VISIBLE) {
                    toolbar.alpha = 0f
                    toolbar.translationY = startOffset
                    toolbar.visibility = View.VISIBLE
                }
                toolbar.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(260L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
                    .start()
            } else {
                toolbar.alpha = 1f
                toolbar.translationY = 0f
                toolbar.visibility = View.VISIBLE
            }
        } else {
            if (toolbar.visibility == View.GONE) {
                toolbar.alpha = 1f
                toolbar.translationY = 0f
                return
            }
            if (animate) {
                val endOffset = -(toolbar.height.takeIf { it > 0 } ?: 68.dp).toFloat()
                toolbar.animate()
                    .alpha(0f)
                    .translationY(endOffset)
                    .setDuration(180L)
                    .setInterpolator(android.view.animation.AccelerateInterpolator(1.4f))
                    .withEndAction {
                        if (!topToolbarTargetVisible) {
                            toolbar.visibility = View.GONE
                            toolbar.alpha = 1f
                            toolbar.translationY = 0f
                        }
                    }
                    .start()
            } else {
                toolbar.visibility = View.GONE
                toolbar.alpha = 1f
                toolbar.translationY = 0f
            }
        }
    }

    private fun hideKeyboardForView(target: View) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(target.windowToken, 0)
        WindowInsetsControllerCompat(window, target).hide(WindowInsetsCompat.Type.ime())
        target.post {
            imm?.hideSoftInputFromWindow(target.windowToken, 0)
        }
    }

    private fun hideAddressBarKeyboard() {
        if (!::addressBar.isInitialized) return
        hideKeyboardForView(addressBar)
    }

    private fun clearAddressBarFocus() {
        if (!::addressBar.isInitialized) return
        addressBar.clearFocus()
        if (::browser.isInitialized && browser.visibility == View.VISIBLE && browser !in homeTabs) {
            browser.requestFocus()
        } else if (::rootContainer.isInitialized) {
            rootContainer.requestFocus()
        }
    }

    private fun attachDoubleTapDismiss(
        target: View,
        isActive: () -> Boolean,
        onDismiss: () -> Unit
    ) {
        var doubleTapDismissed = false
        val detector = android.view.GestureDetector(
            this,
            object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                    if (isActive()) {
                        doubleTapDismissed = true
                        onDismiss()
                        return true
                    }
                    return false
                }
            }
        )
        target.setOnTouchListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                doubleTapDismissed = false
            }
            if (isActive() || doubleTapDismissed) {
                detector.onTouchEvent(event)
            }
            if (doubleTapDismissed) {
                if (event.actionMasked == android.view.MotionEvent.ACTION_UP ||
                    event.actionMasked == android.view.MotionEvent.ACTION_CANCEL
                ) {
                    doubleTapDismissed = false
                }
                true
            } else {
                false
            }
        }
    }

    private fun dismissSettingsIfOpen() {
        activeSettingsDialog?.let { dialog ->
            if (dialog.isShowing) {
                dialog.dismiss()
            }
        }
    }

    private fun openUrlInTab(tab: WebView, rawUrl: String) {
        val wasOnHome = homeTabs.remove(tab)
        if (::browser.isInitialized && tab === browser) {
            homeScreen.visibility = View.GONE
            browser.visibility = View.VISIBLE
            browser.bringToFront()
            setTopToolbarVisible(visible = true, animate = wasOnHome)
            updateLoadingUi()
            updateNavigationButtons()
        }
        loadUrlWithHttpsFirst(tab, rawUrl)
    }

    private fun updateSecurityIndicator(view: WebView, url: String) {
        if (!::securityIndicator.isInitialized || view !== browser) return

        if (view in homeTabs || url.isBlank() || url.equals("about:blank", ignoreCase = true) ||
            (::addressBar.isInitialized && addressBar.hasFocus())
        ) {
            setSecurityIndicatorGone()
            return
        }

        val neutralTint = android.content.res.ColorStateList.valueOf(
            themedColor(
                com.google.android.material.R.attr.colorOnSurfaceVariant,
                R.color.zero_hint
            )
        )
        val warningTint = android.content.res.ColorStateList.valueOf(
            themedColor(
                com.google.android.material.R.attr.colorError,
                android.R.color.holo_red_dark
            )
        )

        val tlsStatus = runCatching { view.getTLSStatus() }.getOrDefault(0)
        val tlsError = view in sslFailedTabs || (tlsStatus and 0x10000) != 0

        when {
            tlsError -> {
                securityIndicator.setImageResource(R.drawable.ic_security_unlock)
                securityIndicator.imageTintList = warningTint
                securityIndicator.contentDescription = "Connection failed: TLS handshake could not be verified"
                securityIndicator.visibility = View.VISIBLE
            }

            url.startsWith("https://", ignoreCase = true) -> {
                if (tlsStatus == 1) {
                    securityIndicator.setImageResource(R.drawable.ic_security_lock)
                    securityIndicator.imageTintList = neutralTint
                    securityIndicator.contentDescription = "HTTPS connection; certificate verified"
                } else {
                    securityIndicator.setImageResource(R.drawable.ic_security_unlock)
                    securityIndicator.imageTintList = warningTint
                    securityIndicator.contentDescription = "HTTPS connection; certificate status could not be verified"
                }
                securityIndicator.visibility = View.VISIBLE
            }

            url.startsWith("http://", ignoreCase = true) -> {
                securityIndicator.setImageResource(R.drawable.ic_security_unlock)
                securityIndicator.imageTintList = warningTint
                securityIndicator.contentDescription = "Not encrypted: this site uses HTTP"
                securityIndicator.visibility = View.VISIBLE
            }

            else -> {
                securityIndicator.visibility = View.GONE
            }
        }
        updateAddressBarStartPadding()
    }

    private fun showConnectionSecurityDetails() {
        if (!::browser.isInitialized) return
        val url = browser.url.orEmpty()
        val tlsStatus = runCatching { browser.getTLSStatus() }.getOrDefault(0)
        val message = when {
            browser in sslFailedTabs ->
                "The TLS handshake failed. Zero Browser could not establish a trusted secure connection."
            url.startsWith("https://", ignoreCase = true) && tlsStatus == 1 ->
                "This page is using HTTPS and WebKit reports that its TLS certificate is verified. The connection is encrypted."
            url.startsWith("https://", ignoreCase = true) ->
                "This page uses HTTPS, but the certificate status is unavailable or was not verified. Do not enter sensitive information until the connection can be verified."
            url.startsWith("http://", ignoreCase = true) ->
                "This page uses HTTP. The connection is not encrypted, so information sent to the site may be visible to others on the network."
            else ->
                "No website security information is available for this page."
        }
        val host = runCatching { android.net.Uri.parse(url).host }.getOrNull()
        val shieldHost = SiteShieldPolicy.normalizeHost(url)
        val cert = runCatching { browser.getCertificate() }.getOrNull()
        val builder = com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle(host ?: "Connection security")
            .setMessage(message)
            .setPositiveButton("OK", null)
        if (shieldHost != null) {
            builder.setNegativeButton("Site shields") { _, _ ->
                showSiteShieldDialog(browser, shieldHost)
            }
        }
        if (cert != null) {
            builder.setNeutralButton("View certificate") { _, _ ->
                showCertificateDetailsDialog(cert)
            }
        }
        builder.show()
    }

    private fun showSiteShieldDialog(targetTab: WebView, host: String) {
        val globalPrefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val shieldPrefs = getSharedPreferences(SiteShieldPolicy.PREFS_NAME, MODE_PRIVATE)
        var current = SiteShieldPolicy.loadOverride(shieldPrefs, "https://$host") ?: SiteShieldOverride()

        val globalAdblock = globalPrefs.getBoolean("adblock_enabled", true)
        val globalFp = globalPrefs.getBoolean("fingerprinting_reduction_enabled", true)
        val globalHttps = globalPrefs.getBoolean("https_first_enabled", true)
        val globalWebRtc = WebRtcPrivacyPolicy.normalizeMode(
            globalPrefs.getString("webrtc_policy", null),
            globalPrefs.getBoolean("block_webrtc_enabled", true)
        )

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp, 12.dp, 20.dp, 4.dp)
        }
        val shieldsUpSwitch = com.google.android.material.switchmaterial.SwitchMaterial(this).apply {
            text = "Shields up for $host"
            isChecked = current.shieldsUp
        }
        val adblockBox = android.widget.CheckBox(this).apply {
            text = "Block ads & trackers"
            isChecked = SiteShieldPolicy.effectiveAdblock(globalAdblock, current)
            isEnabled = current.shieldsUp
        }
        val fpBox = android.widget.CheckBox(this).apply {
            text = "Reduce fingerprinting"
            isChecked = SiteShieldPolicy.effectiveFingerprinting(globalFp, current)
            isEnabled = current.shieldsUp
        }
        val httpsBox = android.widget.CheckBox(this).apply {
            text = "HTTPS-first upgrade"
            isChecked = SiteShieldPolicy.effectiveHttpsFirst(globalHttps, current)
            isEnabled = current.shieldsUp
        }
        val webRtcBox = android.widget.CheckBox(this).apply {
            text = "Protect WebRTC IP"
            isChecked = SiteShieldPolicy.effectiveWebRtcMode(globalWebRtc, current) != WebRtcPrivacyPolicy.MODE_ALLOW
            isEnabled = current.shieldsUp
        }

        shieldsUpSwitch.setOnCheckedChangeListener { _, isChecked ->
            adblockBox.isEnabled = isChecked
            fpBox.isEnabled = isChecked
            httpsBox.isEnabled = isChecked
            webRtcBox.isEnabled = isChecked
        }

        container.addView(shieldsUpSwitch)
        container.addView(adblockBox)
        container.addView(fpBox)
        container.addView(httpsBox)
        container.addView(webRtcBox)

        com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Site shields · $host")
            .setView(container)
            .setNeutralButton("Reset to default") { _, _ ->
                SiteShieldPolicy.saveOverride(shieldPrefs, host, null)
                applyAdblockPolicyToTab(targetTab, targetTab.url)
                applyPrivacyScript(targetTab, targetTab.url)
                if (targetTab in tabs) targetTab.reload()
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Apply & reload") { _, _ ->
                val updated = if (!shieldsUpSwitch.isChecked) {
                    SiteShieldOverride(shieldsUp = false)
                } else {
                    SiteShieldOverride(
                        shieldsUp = true,
                        adblockEnabled = adblockBox.isChecked.takeIf { it != globalAdblock },
                        fingerprintingReductionEnabled = fpBox.isChecked.takeIf { it != globalFp },
                        httpsFirstEnabled = httpsBox.isChecked.takeIf { it != globalHttps },
                        webRtcMode = if (webRtcBox.isChecked) {
                            if (globalWebRtc == WebRtcPrivacyPolicy.MODE_ALLOW) WebRtcPrivacyPolicy.MODE_MASK_IP else null
                        } else {
                            WebRtcPrivacyPolicy.MODE_ALLOW.takeIf { globalWebRtc != WebRtcPrivacyPolicy.MODE_ALLOW }
                        }
                    )
                }
                SiteShieldPolicy.saveOverride(shieldPrefs, host, updated)
                applyAdblockPolicyToTab(targetTab, targetTab.url)
                applyPrivacyScript(targetTab, targetTab.url)
                if (targetTab in tabs) targetTab.reload()
            }
            .show()
    }

    private fun showCertificateDetailsDialog(cert: android.net.http.SslCertificate) {
        val dateFormat = java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.MEDIUM,
            java.text.DateFormat.SHORT
        )
        val fingerprint = runCatching {
            val x509 = cert.x509Certificate ?: return@runCatching null
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(x509.encoded)
            digest.joinToString(":") { "%02X".format(it) }
        }.getOrNull()

        val details = buildString {
            appendLine("Issued to:")
            appendLine("  CN: ${cert.issuedTo.cName.ifBlank { "—" }}")
            if (cert.issuedTo.oName.isNotBlank()) appendLine("  Org: ${cert.issuedTo.oName}")
            appendLine()
            appendLine("Issued by:")
            appendLine("  CN: ${cert.issuedBy.cName.ifBlank { "—" }}")
            if (cert.issuedBy.oName.isNotBlank()) appendLine("  Org: ${cert.issuedBy.oName}")
            appendLine()
            appendLine("Validity:")
            appendLine("  From: ${cert.validNotBeforeDate?.let(dateFormat::format) ?: "—"}")
            appendLine("  Until: ${cert.validNotAfterDate?.let(dateFormat::format) ?: "—"}")
            if (!fingerprint.isNullOrBlank()) {
                appendLine()
                appendLine("SHA-256 fingerprint:")
                append(fingerprint)
            }
        }

        com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("TLS Certificate")
            .setMessage(details)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun updateWindowSecureFlag() {
        val isPrivateActive = ::browser.isInitialized && browser in privateTabs
        if (isPrivateActive || isAppLocked) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun showSslErrorInterstitial(view: WebView, failingUrl: String) {
        if (view !in tabs || view !== browser || isFinishing || isDestroyed) return
        val host = BrowserUrlResolver.formatDisplayHost(failingUrl).ifBlank { "this site" }
        val tlsFlags = runCatching { view.getTLSStatus() }.getOrDefault(0) and 0xFFFF
        val reasons = buildList {
            if ((tlsFlags and 1) != 0) add("Certificate authority is not trusted")
            if ((tlsFlags and 2) != 0) add("Certificate hostname does not match $host")
            if ((tlsFlags and 4) != 0) add("Certificate is not yet valid")
            if ((tlsFlags and 8) != 0) add("Certificate has expired")
            if ((tlsFlags and 16) != 0) add("Certificate has been revoked")
            if ((tlsFlags and 32) != 0) add("Certificate uses an insecure algorithm")
        }
        val reasonText = if (reasons.isNotEmpty()) {
            "\n\nDetails:\n• " + reasons.joinToString("\n• ")
        } else {
            ""
        }

        activeSslErrorDialog?.dismiss()
        activeSslErrorDialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Your connection is not private")
            .setMessage(
                "Zero Browser blocked the connection to $host because its security certificate could not be verified.$reasonText"
            )
            .setCancelable(false)
            .setPositiveButton("Go back") { _, _ ->
                if (view in tabs) {
                    if (view.canGoBack()) view.goBack() else if (view === browser) showHome()
                }
            }
            .setNegativeButton("Retry") { _, _ ->
                if (view in tabs && failingUrl.isNotBlank()) {
                    view.loadUrl(failingUrl)
                }
            }
            .setOnDismissListener { activeSslErrorDialog = null }
            .show()
    }

    private fun showHttpAuthDialog(
        view: WebView,
        handler: WebViewClient.HttpAuthHandler,
        host: String,
        realm: String
    ) {
        val noLearn = view in privateTabs || getSharedPreferences(
            "zero_browser_settings", MODE_PRIVATE
        ).getBoolean("block_personalized_learning", true)
        val userInput = EditText(this).apply {
            hint = "Username"
            setSingleLine(true)
            if (noLearn) imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val passInput = EditText(this).apply {
            hint = "Password"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            if (noLearn) imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp, 8.dp, 20.dp, 4.dp)
            if (realm.isNotBlank()) {
                addView(TextView(this@MainActivity).apply {
                    text = "Realm: $realm"
                    textSize = 13f
                    setPadding(0, 0, 0, 8.dp)
                })
            }
            addView(userInput)
            addView(passInput)
        }
        val displayHost = BrowserUrlResolver.sanitizeDisplayHost(host).ifBlank { host }
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Sign in to $displayHost")
            .setView(container)
            .setPositiveButton("Sign in") { _, _ ->
                pendingHttpAuthDialogs.remove(handler)
                handler.proceed(userInput.text.toString(), passInput.text.toString())
            }
            .setNegativeButton("Cancel") { _, _ ->
                pendingHttpAuthDialogs.remove(handler)
                handler.cancel()
            }
            .setOnCancelListener {
                pendingHttpAuthDialogs.remove(handler)
                handler.cancel()
            }
            .create()
        pendingHttpAuthDialogs[handler] = dialog
        dialog.show()
    }

    private fun showSafeBrowsingWarning(view: WebView, unsafeUrl: String) {
        if (view !in tabs || isFinishing || isDestroyed) return
        val host = BrowserUrlResolver.formatDisplayHost(unsafeUrl).ifBlank { "this site" }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Dangerous site ahead")
            .setMessage(
                "Zero Browser flagged $host as a potential phishing or deceptive site. " +
                    "Attackers may try to trick you into revealing passwords or financial info."
            )
            .setPositiveButton("Go back") { _, _ ->
                if (view in tabs && view === browser) {
                    if (view.canGoBack()) view.goBack() else showHome()
                }
            }
            .setNegativeButton("Visit anyway") { _, _ ->
                val rawHost = runCatching { android.net.Uri.parse(unsafeUrl).host?.lowercase()?.trimEnd('.') }.getOrNull()
                if (!rawHost.isNullOrBlank()) {
                    safeBrowsingBypassedHosts.add(rawHost)
                }
                if (view in tabs) {
                    view.loadUrl(unsafeUrl)
                }
            }
            .show()
    }

    private fun getPrivateDnsStatusSummary(): String {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
            ?: return "Status unavailable · Tap to open Android Network settings"
        val linkProps = runCatching { cm.getLinkProperties(cm.activeNetwork) }.getOrNull()
        return when {
            linkProps == null -> "No active network · Tap to configure Android Private DNS"
            linkProps.isPrivateDnsActive && !linkProps.privateDnsServerName.isNullOrBlank() ->
                "Active (${linkProps.privateDnsServerName}) · Tap to configure"
            linkProps.isPrivateDnsActive ->
                "Active (Automatic DoT) · Tap to configure"
            else ->
                "Off · Tap to enable Private DNS (DNS-over-TLS) in Android Settings"
        }
    }


    private fun updateNavigationButtons() {
        if (!::navigationBar.isInitialized || !::browser.isInitialized) return
        val onWebPage = browser !in homeTabs
        navigationBar.menu.findItem(navHistoryId)?.isEnabled = true
        navigationBar.menu.findItem(navNewTabId)?.isEnabled = true
        navigationBar.menu.findItem(navHomeId)?.isChecked = !onWebPage
        navigationBar.menu.findItem(navHomeId)?.isEnabled = true
        updateTabButton()
    }

    private fun createTabCountIconDrawable(count: Int): android.graphics.drawable.Drawable {
        val density = resources.displayMetrics.density
        val sizePx = (22f * density).toInt().coerceAtLeast(1)
        val bitmap = android.graphics.Bitmap.createBitmap(sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)

        val strokeWidth = 1.8f * density
        val inset = strokeWidth * 1.4f
        val rect = android.graphics.RectF(inset, inset, sizePx - inset, sizePx - inset)
        val corner = 3.2f * density

        val iconInk = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val boxPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = iconInk
            style = android.graphics.Paint.Style.STROKE
            this.strokeWidth = strokeWidth
        }
        canvas.drawRoundRect(rect, corner, corner, boxPaint)

        val label = if (count > 99) "99+" else count.coerceAtLeast(1).toString()
        val textSizeDp = when {
            label.length >= 3 -> 8.5f
            label.length == 2 -> 10.5f
            else -> 11.5f
        }
        val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = iconInk
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            textSize = textSizeDp * density
        }
        val fm = textPaint.fontMetrics
        val baseline = sizePx / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, sizePx / 2f, baseline, textPaint)

        return android.graphics.drawable.BitmapDrawable(resources, bitmap)
    }

    private fun updateTabButton() {
        if (::navigationBar.isInitialized) {
            val count = tabs.size.coerceAtLeast(1)
            navigationBar.menu.findItem(navTabsId)?.let { item ->
                item.title = "Tabs $count"
                item.contentDescription = "Tabs: $count"
                if (lastTabIconCount != count) {
                    lastTabIconCount = count
                    item.icon = createTabCountIconDrawable(count)
                }
            }
        }
    }


    private fun animateNavigationItem(itemId: Int) {
        if (!::navigationBar.isInitialized) return
        val itemIndex = when (itemId) {
            navHistoryId -> 0
            navNewTabId -> 1
            navHomeId -> 2
            navTabsId -> 3
            navMenuId -> 4
            else -> return
        }
        navigationBar.post {
            val menuView = navigationBar.getChildAt(0) as? android.view.ViewGroup
                ?: return@post
            val itemView = menuView.getChildAt(itemIndex) ?: return@post
            itemView.animate().cancel()
            itemView.scaleX = 0.88f
            itemView.scaleY = 0.88f
            itemView.translationY = (-3.dp).toFloat()
            itemView.animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(220L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.6f))
                .start()
        }
    }

    private fun loadRecentlyClosed(): MutableList<Pair<String, String>> {
        val prefs = getSharedPreferences("zero_recent_tabs", MODE_PRIVATE)
        val entries = try {
            org.json.JSONArray(prefs.getString("entries", "[]"))
        } catch (_: Exception) {
            org.json.JSONArray()
        }

        val result = mutableListOf<Pair<String, String>>()
        val seen = mutableSetOf<String>()

        for (i in 0 until entries.length()) {
            val item = entries.opt(i)
            val url: String
            val title: String

            if (item is org.json.JSONObject) {
                url = item.optString("url").trim()
                title = item.optString("title").trim()
            } else {
                url = entries.optString(i).trim()
                title = ""
            }

            if (url.isBlank() || url == "about:blank" || !seen.add(url)) continue

            val fallbackTitle = android.net.Uri.parse(url).host ?: url
            result.add((title.ifBlank { fallbackTitle }) to url)

            if (result.size >= 20) break
        }

        return result
    }

    private fun persistRecentlyClosed(entries: List<Pair<String, String>>) {
        val array = org.json.JSONArray()

        entries.take(20).forEach { (title, url) ->
            array.put(
                org.json.JSONObject()
                    .put("title", title)
                    .put("url", url)
            )
        }

        getSharedPreferences("zero_recent_tabs", MODE_PRIVATE)
            .edit()
            .putString("entries", array.toString())
            .apply()
    }

    private fun saveRecentlyClosed(tab: WebView) {
        if (tab in privateTabs || tab in popupTabs || tab in homeTabs) return

        val url = tab.url?.trim().orEmpty()
        if (url.isBlank() || url == "about:blank") return
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) return

        val title = tab.title?.trim().orEmpty()
            .ifBlank { uri.host ?: url }

        val updated = mutableListOf(title to url)
        loadRecentlyClosed().forEach { entry ->
            if (entry.second != url && updated.size < 20) {
                updated.add(entry)
            }
        }

        persistRecentlyClosed(updated)
    }

    private fun showRecentlyClosed() {
        val entries = loadRecentlyClosed().toMutableList()
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val surface = themedColor(
            com.google.android.material.R.attr.colorSurface,
            R.color.zero_background
        )
        val container = themedColor(
            com.google.android.material.R.attr.colorSurfaceContainer,
            R.color.zero_surface
        )
        val onSurface = themedColor(
            com.google.android.material.R.attr.colorOnSurface,
            R.color.zero_text
        )
        val onVariant = themedColor(
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            R.color.zero_hint
        )
        val primary = themedColor(
            com.google.android.material.R.attr.colorPrimary,
            R.color.zero_accent
        )

        val dialog = android.app.Dialog(this)
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, systemBars.top, 0, systemBars.bottom)
            insets
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp, 12.dp, 16.dp, 12.dp)
        }
        val back = createTransparentIconButton(
            iconRes = R.drawable.ic_arrow_back,
            tint = onSurface,
            contentDescriptionText = "Back"
        ) { dialog.dismiss() }
        header.addView(back, LinearLayout.LayoutParams(48.dp, 48.dp))
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 0, 0, 0)
        }
        heading.addView(TextView(this).apply {
            text = "Recently closed"
            textSize = 21f
            typeface = android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL
            )
            setTextColor(onSurface)
        })
        val countText = TextView(this).apply {
            textSize = 12f
            setTextColor(onVariant)
            setPadding(0, 2.dp, 0, 0)
        }
        heading.addView(countText)
        header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))

        val clearButton = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.borderlessButtonStyle
        ).apply {
            text = "Clear all"
            isAllCaps = false
            setTextColor(primary)
            insetTop = 0
            insetBottom = 0
            setPadding(8.dp, 0, 8.dp, 0)
        }
        header.addView(clearButton)
        root.addView(header)

        val searchLayout = com.google.android.material.textfield.TextInputLayout(
            this, null, com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = "Search closed tabs"
            boxBackgroundMode =
                com.google.android.material.textfield.TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(16.dp.toFloat(), 16.dp.toFloat(), 16.dp.toFloat(), 16.dp.toFloat())
            setBoxStrokeColorStateList(android.content.res.ColorStateList.valueOf(
                themedColor(com.google.android.material.R.attr.colorOutline, R.color.zero_hint)
            ))
            setPadding(16.dp, 8.dp, 16.dp, 8.dp)
            startIconDrawable = getDrawable(android.R.drawable.ic_menu_search)
            setStartIconTintList(android.content.res.ColorStateList.valueOf(onVariant))
        }
        val searchInput = com.google.android.material.textfield.TextInputEditText(searchLayout.context).apply {
            setSingleLine(true)
            textSize = 15f
            setTextColor(onSurface)
            setHintTextColor(onVariant)
        }
        searchLayout.addView(searchInput)
        root.addView(searchLayout)

        val scroll = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
            setPadding(16.dp, 8.dp, 16.dp, 24.dp)
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val emptyState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28.dp, 48.dp, 28.dp, 48.dp)
        }
        emptyState.addView(TextView(this).apply {
            text = "↶"
            textSize = 48f
            gravity = Gravity.CENTER
            setTextColor(primary)
        })
        emptyState.addView(TextView(this).apply {
            text = "No recently closed tabs"
            textSize = 17f
            typeface = android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL
            )
            gravity = Gravity.CENTER
            setTextColor(onSurface)
            setPadding(0, 12.dp, 0, 4.dp)
        })
        emptyState.addView(TextView(this).apply {
            text = "Pages you close will appear here so you can reopen them."
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(onVariant)
        })

        fun renderEntries() {
            list.removeAllViews()
            countText.text = if (entries.isEmpty()) "No saved tabs" else
                "${entries.size} saved page" + if (entries.size == 1) "" else "s"
            clearButton.isEnabled = entries.isNotEmpty()
            val query = searchInput.text?.toString()?.trim()?.lowercase().orEmpty()
            val filtered = entries.filter {
                it.first.lowercase().contains(query) ||
                    it.second.lowercase().contains(query)
            }
            if (filtered.isEmpty()) {
                list.addView(emptyState, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, -2
                ))
                return
            }

            filtered.forEach { entry ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(14.dp, 12.dp, 10.dp, 12.dp)
                    background = com.google.android.material.shape.MaterialShapeDrawable(
                        com.google.android.material.shape.ShapeAppearanceModel.builder()
                            .setAllCorners(com.google.android.material.shape.RoundedCornerTreatment())
                            .setAllCornerSizes(18.dp.toFloat())
                            .build()
                    ).apply {
                        fillColor = android.content.res.ColorStateList.valueOf(container)
                    }
                    isClickable = true
                    isFocusable = true
                    foreground = android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(
                            (onSurface and 0x00FFFFFF) or 0x16000000
                        ), null, null
                    )
                }
                val icon = TextView(this).apply {
                    text = "↗"
                    textSize = 21f
                    gravity = Gravity.CENTER
                    setTextColor(primary)
                    background = com.google.android.material.shape.MaterialShapeDrawable(
                        com.google.android.material.shape.ShapeAppearanceModel.builder()
                            .setAllCorners(com.google.android.material.shape.RoundedCornerTreatment())
                            .setAllCornerSizes(14.dp.toFloat())
                            .build()
                    ).apply {
                        fillColor = android.content.res.ColorStateList.valueOf(
                            themedColor(
                                com.google.android.material.R.attr.colorPrimaryContainer,
                                R.color.zero_surface
                            )
                        )
                    }
                }
                card.addView(icon, LinearLayout.LayoutParams(44.dp, 44.dp))
                val details = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(12.dp, 0, 8.dp, 0)
                }
                details.addView(TextView(this).apply {
                    text = entry.first.ifBlank { "Untitled page" }
                    textSize = 14f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    typeface = android.graphics.Typeface.create(
                        "sans-serif-medium", android.graphics.Typeface.NORMAL
                    )
                    setTextColor(onSurface)
                })
                details.addView(TextView(this).apply {
                    text = entry.second
                    textSize = 12f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    setTextColor(onVariant)
                    setPadding(0, 4.dp, 0, 0)
                })
                card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                card.addView(ImageView(this).apply {
                    setImageResource(android.R.drawable.ic_menu_revert)
                    imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                    contentDescription = "Reopen tab"
                }, LinearLayout.LayoutParams(24.dp, 24.dp))
                card.setOnClickListener {
                    if (!createNewTab()) return@setOnClickListener
                    dialog.dismiss()
                    dismissSettingsIfOpen()
                    openUrlInTab(browser, entry.second)
                    entries.remove(entry)
                    persistRecentlyClosed(entries)
                    Toast.makeText(this, "Tab reopened", Toast.LENGTH_SHORT).show()
                }
                card.setOnLongClickListener {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                        .setTitle("Remove closed tab?")
                        .setMessage(entry.first)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove") { _, _ ->
                            entries.remove(entry)
                            persistRecentlyClosed(entries)
                            renderEntries()
                        }
                        .show()
                    true
                }
                list.addView(card, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, -2
                ).apply { bottomMargin = 10.dp })
            }
        }

        searchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderEntries()
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        clearButton.setOnClickListener {
            if (entries.isEmpty()) return@setOnClickListener
            com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                .setTitle("Clear recently closed tabs?")
                .setMessage("This will remove all saved closed tabs.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear all") { _, _ ->
                    entries.clear()
                    persistRecentlyClosed(entries)
                    renderEntries()
                }
                .show()
        }
        renderEntries()

        root.addView(android.view.View(this).apply {
            setBackgroundColor(themedColor(
                com.google.android.material.R.attr.colorOutlineVariant, R.color.zero_hint
            ))
        }, LinearLayout.LayoutParams(-1, 1.dp))
        dialog.setContentView(root)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return

        val requestedTab = tabs[index]
        if (requestedTab in popupTabs) {
            closePopupWindow(requestedTab)
            return
        }

        if (tabs.size == 1) {
            val onlyTab = tabs[0]
            if (fullscreenView === onlyTab) onlyTab.exitFullscreen()
            cancelPendingRequestsForTab(onlyTab)
            if (onlyTab !in privateTabs) {
                saveRecentlyClosed(onlyTab)
            }
            tabs.removeAt(0)
            sslFailedTabs.remove(onlyTab)
            loadingTabs.remove(onlyTab)
            terminatedTabs.remove(onlyTab)
            userStoppedTabs.remove(onlyTab)
            httpsFirstUpgrades.remove(onlyTab)
            tabScrollPositions.remove(onlyTab)
            removeTabPreview(onlyTab)
            tabIds.remove(onlyTab)
            val wasPrivate = privateTabs.remove(onlyTab)
            homeTabs.remove(onlyTab)
            audioPlayingTabs.remove(onlyTab)
            updateKeepScreenOn()
            pageContainer.removeView(onlyTab)
            if (findTarget === onlyTab) findDialog?.dismiss()
            cleanupUploadsForTab(onlyTab)
            onlyTab.stopLoading()
            onlyTab.destroy()
            cleanupFilterForTab(onlyTab)
            if (wasPrivate) {
                clearPrivateDownloads()
                disposePrivateBrowserContext()
            }

            val normalTab = createBrowserTab()
            tabs.add(normalTab)
            homeTabs.add(normalTab)
            pageContainer.addView(
                normalTab,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            activeTabIndex = 0
            browser = normalTab
            switchToTab(0)
            return
        }

        val removed = tabs[index]
        if (fullscreenView === removed) removed.exitFullscreen()
        cancelPendingRequestsForTab(removed)
        saveRecentlyClosed(removed)
        tabs.removeAt(index)
        sslFailedTabs.remove(removed)
        loadingTabs.remove(removed)
        terminatedTabs.remove(removed)
        userStoppedTabs.remove(removed)
        httpsFirstUpgrades.remove(removed)
        tabScrollPositions.remove(removed)
        removeTabPreview(removed)
        tabIds.remove(removed)
        homeTabs.remove(removed)
        val wasPrivate = privateTabs.remove(removed)
        audioPlayingTabs.remove(removed)
        updateKeepScreenOn()
        pageContainer.removeView(removed)
        if (findTarget === removed) findDialog?.dismiss()
        cleanupUploadsForTab(removed)
        removed.stopLoading()
        removed.destroy()
        cleanupFilterForTab(removed)

        if (wasPrivate && privateTabs.isEmpty()) {
            disposePrivateBrowserContext()
        }

        if (index < activeTabIndex) {
            activeTabIndex--
        } else if (index == activeTabIndex) {
            activeTabIndex = index.coerceAtMost(tabs.lastIndex)
        }

        switchToTab(activeTabIndex)
    }

    private fun clearAllTabs() {
        findDialog?.dismiss()
        fullscreenView?.exitFullscreen()
        val oldTabs = tabs.toList()
        tabs.clear()
        sslFailedTabs.clear()
        loadingTabs.clear()
        terminatedTabs.clear()
        userStoppedTabs.clear()
        httpsFirstUpgrades.clear()
        tabScrollPositions.clear()
        popupTabs.clear()
        clearAllTabPreviews()
        oldTabs.forEach { tab ->
            cancelPendingRequestsForTab(tab)
            pageContainer.removeView(tab)
            cleanupUploadsForTab(tab)
            tabIds.remove(tab)
            tab.stopLoading()
            tab.destroy()
            cleanupFilterForTab(tab)
        }
        homeTabs.clear()
        clearPrivateDownloads()
        privateTabs.clear()
        audioPlayingTabs.clear()
        disposePrivateBrowserContext()

        val freshTab = createBrowserTab()
        tabs.add(freshTab)
        homeTabs.add(freshTab)
        pageContainer.addView(
            freshTab,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        activeTabIndex = 0
        browser = freshTab
        updateKeepScreenOn()
        switchToTab(0)
    }

    private fun duplicateTab(source: WebView) {
        if (source !in tabs) return

        val url = source.url.orEmpty()
        val shouldLoadUrl = source !in homeTabs &&
            url.isNotBlank() &&
            url != "about:blank"

        val created = if (source in privateTabs) {
            createPrivateTab()
        } else {
            createNewTab()
        }

        if (!created) return

        if (shouldLoadUrl) {
            openUrlInTab(browser, url)
        }
    }

    private fun closeOtherTabs(keepTab: WebView) {
        if (keepTab !in tabs) return

        val others = tabs.filter { it !== keepTab }.asReversed()
        for (tab in others) {
            val index = tabs.indexOf(tab)
            if (index >= 0) closeTab(index)
        }

        val selectedIndex = tabs.indexOf(keepTab)
        if (selectedIndex >= 0) switchToTab(selectedIndex)
    }

    private fun closeTabsToRight(selectedTab: WebView) {
        val selectedIndex = tabs.indexOf(selectedTab)
        if (selectedIndex < 0) return

        val rightTabs = tabs.drop(selectedIndex + 1).asReversed()
        for (tab in rightTabs) {
            val index = tabs.indexOf(tab)
            if (index >= 0) closeTab(index)
        }

        val currentIndex = tabs.indexOf(selectedTab)
        if (currentIndex >= 0) switchToTab(currentIndex)
    }

    private fun reorderTab(source: WebView, target: WebView) {
        val fromIndex = tabs.indexOf(source)
        val toIndex = tabs.indexOf(target)

        if (fromIndex < 0 || toIndex < 0 || fromIndex == toIndex) return

        val activeTab = tabs.getOrNull(activeTabIndex)
        val movedTab = tabs.removeAt(fromIndex)
        tabs.add(toIndex, movedTab)

        activeTabIndex = tabs.indexOf(activeTab).coerceAtLeast(0)
    }

    private fun showTabSwitcher() {
        val currentActiveTab = tabs.getOrNull(activeTabIndex)
        if (currentActiveTab != null && currentActiveTab !in homeTabs && currentActiveTab !in privateTabs) {
            captureTabPreview(currentActiveTab)
        }

        val surfaceColor = themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background)
        val surfaceContainer = themedColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.zero_surface)
        val surfaceContainerHigh = themedColor(com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.zero_surface)
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val onVariant = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        val primary = themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent)
        val onPrimary = themedColor(com.google.android.material.R.attr.colorOnPrimary, R.color.zero_background)
        val secondaryContainer = themedColor(com.google.android.material.R.attr.colorSecondaryContainer, R.color.zero_surface)
        val onSecondaryContainer = themedColor(com.google.android.material.R.attr.colorOnSecondaryContainer, R.color.zero_text)
        val outlineColor = themedColor(com.google.android.material.R.attr.colorOutlineVariant, R.color.zero_hint)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 12.dp, 16.dp, 12.dp)
            setBackgroundColor(surfaceColor)
        }

        lateinit var dialog: android.app.Dialog

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4.dp, 4.dp, 4.dp, 10.dp)
        }

        val back = createTransparentIconButton(
            iconRes = R.drawable.ic_arrow_back,
            tint = onSurface,
            contentDescriptionText = "Back to web"
        ) { dialog.dismiss() }
        header.addView(back, LinearLayout.LayoutParams(48.dp, 48.dp))

        val headerTitle = TextView(this).apply {
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(onSurface)
            setPadding(12.dp, 0, 0, 0)
        }
        header.addView(headerTitle, LinearLayout.LayoutParams(0, -2, 1f))

        header.addView(TextView(this).apply {
            text = "Clear all"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(primary)
            setPadding(12.dp, 8.dp, 8.dp, 8.dp)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dialog.dismiss()
                com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                    .setTitle("Clear all tabs?")
                    .setMessage("Close all ${tabs.size} tabs and start with a fresh tab?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear All") { _, _ ->
                        clearAllTabs()
                    }
                    .show()
            }
        })

        panel.addView(header)

        var showingPrivateSection = currentActiveTab in privateTabs && tabs.any { it in privateTabs }

        val sectionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(4.dp, 4.dp, 4.dp, 4.dp)
            background = com.google.android.material.shape.MaterialShapeDrawable(
                com.google.android.material.shape.ShapeAppearanceModel.builder()
                    .setAllCornerSizes(16.dp.toFloat())
                    .build()
            ).apply {
                fillColor = android.content.res.ColorStateList.valueOf(surfaceContainer)
                strokeWidth = 1.dp.toFloat()
                strokeColor = android.content.res.ColorStateList.valueOf(outlineColor)
            }
        }

        val normalToggleBtn = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.borderlessButtonStyle
        ).apply {
            isAllCaps = false
            textSize = 13.5f
            cornerRadius = 12.dp
            insetTop = 0
            insetBottom = 0
            minimumHeight = 40.dp
        }
        val privateToggleBtn = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.borderlessButtonStyle
        ).apply {
            isAllCaps = false
            textSize = 13.5f
            cornerRadius = 12.dp
            insetTop = 0
            insetBottom = 0
            minimumHeight = 40.dp
        }
        sectionBar.addView(normalToggleBtn, LinearLayout.LayoutParams(0, 40.dp, 1f))
        sectionBar.addView(privateToggleBtn, LinearLayout.LayoutParams(0, 40.dp, 1f).apply {
            marginStart = 4.dp
        })
        panel.addView(sectionBar, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = 10.dp
        })

        val scroll = android.widget.ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
            setPadding(0, 4.dp, 0, 8.dp)
        }
        val tabList = android.widget.GridLayout(this).apply {
            columnCount = 2
            useDefaultMargins = false
            clipChildren = false
            clipToPadding = false
        }
        scroll.addView(
            tabList,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        lateinit var renderSwitcher: (Boolean) -> Unit
        renderSwitcher = { animateCards ->
            val normalCount = tabs.count { it !in privateTabs }
            val privateCount = tabs.count { it in privateTabs }
            val hasPrivateTabs = privateCount > 0
            if (!hasPrivateTabs) {
                showingPrivateSection = false
            }
            sectionBar.visibility = if (hasPrivateTabs) View.VISIBLE else View.GONE
            headerTitle.text = "Tabs (${tabs.size})"

            normalToggleBtn.text = "Normal ($normalCount)"
            privateToggleBtn.text = "Private ($privateCount)"
            normalToggleBtn.backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (!showingPrivateSection) primary else android.graphics.Color.TRANSPARENT
            )
            normalToggleBtn.setTextColor(if (!showingPrivateSection) onPrimary else onSurface)
            privateToggleBtn.backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (showingPrivateSection) primary else android.graphics.Color.TRANSPARENT
            )
            privateToggleBtn.setTextColor(if (showingPrivateSection) onPrimary else onSurface)

            tabList.removeAllViews()
            val sectionTabs = tabs.filter { (it in privateTabs) == showingPrivateSection }
            val activeTab = tabs.getOrNull(activeTabIndex)

            if (sectionTabs.isEmpty()) {
                val emptyView = TextView(this).apply {
                    text = if (showingPrivateSection) "No private tabs open" else "No normal tabs open"
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(onVariant)
                    setPadding(16.dp, 40.dp, 16.dp, 40.dp)
                }
                val emptyParams = android.widget.GridLayout.LayoutParams().apply {
                    width = 0
                    height = LinearLayout.LayoutParams.WRAP_CONTENT
                    columnSpec = android.widget.GridLayout.spec(0, 2, 1f)
                }
                tabList.addView(emptyView, emptyParams)
            }

            sectionTabs.forEachIndexed { cardPos, tab ->
                val isActive = tab === activeTab
                val isPrivate = tab in privateTabs

                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(10.dp, 10.dp, 10.dp, 10.dp)
                    background = com.google.android.material.shape.MaterialShapeDrawable(
                        com.google.android.material.shape.ShapeAppearanceModel.builder()
                            .setAllCornerSizes(20.dp.toFloat())
                            .build()
                    ).apply {
                        fillColor = android.content.res.ColorStateList.valueOf(
                            if (isActive) secondaryContainer
                            else themedColor(com.google.android.material.R.attr.colorSurfaceContainerLow, R.color.zero_surface)
                        )
                        strokeWidth = (if (isActive) 2.dp else 1.dp).toFloat()
                        strokeColor = android.content.res.ColorStateList.valueOf(
                            if (isActive) primary else outlineColor
                        )
                    }
                    foreground = android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(primary and 0x33FFFFFF),
                        null,
                        null
                    )
                    elevation = if (isActive) 3.dp.toFloat() else 1.dp.toFloat()
                    clipToOutline = true
                    isClickable = true
                    isFocusable = true
                }

                val cardHeader = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }

                val displayHost = if (tab !in homeTabs) {
                    BrowserUrlResolver.formatDisplayHost(tab.url)
                } else {
                    ""
                }
                val title = TextView(this).apply {
                    text = when {
                        isPrivate && tab in homeTabs -> "Private Tab"
                        tab in homeTabs -> "New Tab"
                        tab.title.isNotBlank() -> tab.title
                        displayHost.isNotBlank() -> displayHost
                        tab.url.isNullOrBlank() -> "Loading..."
                        else -> tab.url
                    }
                    setTextColor(onSurface)
                    textSize = 13f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }

                val dragHandle = TextView(this).apply {
                    text = "≡"
                    textSize = 18f
                    gravity = Gravity.CENTER
                    setTextColor(onVariant)
                    setPadding(5.dp, 0, 5.dp, 0)
                    contentDescription = "Drag to reorder tab"
                    setOnLongClickListener {
                        val clipData = android.content.ClipData.newPlainText("zero-tab", "reorder")
                        startDragAndDrop(clipData, View.DragShadowBuilder(this), tab, 0)
                    }
                }

                val close = TextView(this).apply {
                    text = "×"
                    textSize = 20f
                    gravity = Gravity.CENTER
                    setTextColor(onVariant)
                    setPadding(5.dp, 0, 2.dp, 0)
                    contentDescription = "Close tab"
                    setOnClickListener {
                        val idx = tabs.indexOf(tab)
                        if (idx >= 0) {
                            closeTab(idx)
                            renderSwitcher(false)
                        }
                    }
                }

                cardHeader.addView(title, LinearLayout.LayoutParams(0, 36.dp, 1f))
                cardHeader.addView(dragHandle)
                cardHeader.addView(close)
                card.addView(cardHeader)

                if (tab !in homeTabs && !tab.url.isNullOrBlank()) {
                    card.addView(TextView(this).apply {
                        text = displayHost.ifBlank { tab.url.orEmpty() }
                        setTextColor(onVariant)
                        textSize = 11f
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(2.dp, 0, 2.dp, 6.dp)
                    })
                }

                val previewBox = FrameLayout(this).apply {
                    background = com.google.android.material.shape.MaterialShapeDrawable(
                        com.google.android.material.shape.ShapeAppearanceModel.builder()
                            .setAllCornerSizes(12.dp.toFloat())
                            .build()
                    ).apply {
                        fillColor = android.content.res.ColorStateList.valueOf(surfaceContainer)
                    }
                    clipToOutline = true
                    outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                }

                if (isPrivate) {
                    val privateOverlay = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setPadding(16.dp, 16.dp, 16.dp, 16.dp)
                        setBackgroundColor(
                            themedColor(com.google.android.material.R.attr.colorSurfaceContainerHighest, R.color.zero_surface)
                        )
                    }
                    privateOverlay.addView(ImageView(this).apply {
                        setImageResource(R.drawable.ic_security_lock)
                        imageTintList = android.content.res.ColorStateList.valueOf(primary)
                    }, LinearLayout.LayoutParams(32.dp, 32.dp).apply { bottomMargin = 8.dp })
                    privateOverlay.addView(TextView(this).apply {
                        text = "Private Tab"
                        textSize = 14f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        setTextColor(onSurface)
                    }, LinearLayout.LayoutParams(-2, -2))
                    privateOverlay.addView(TextView(this).apply {
                        text = "Preview hidden for privacy"
                        textSize = 12f
                        setTextColor(onVariant)
                        setPadding(0, 3.dp, 0, 0)
                    }, LinearLayout.LayoutParams(-2, -2))
                    previewBox.addView(privateOverlay, FrameLayout.LayoutParams(-1, -1))
                } else if (tab in homeTabs) {
                    val homeFallback = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setPadding(16.dp, 16.dp, 16.dp, 16.dp)
                    }
                    homeFallback.addView(ImageView(this).apply {
                        setImageResource(R.drawable.ic_nav_home)
                        imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                    }, LinearLayout.LayoutParams(32.dp, 32.dp).apply { bottomMargin = 8.dp })
                    homeFallback.addView(TextView(this).apply {
                        text = "Home · Start page"
                        textSize = 13f
                        setTextColor(onVariant)
                    }, LinearLayout.LayoutParams(-2, -2))
                    previewBox.addView(homeFallback, FrameLayout.LayoutParams(-1, -1))
                } else {
                    val fallbackLayer = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setPadding(16.dp, 16.dp, 16.dp, 16.dp)
                    }
                    val tabHost = runCatching { android.net.Uri.parse(tab.url.orEmpty()).host.orEmpty() }.getOrDefault("")
                    val cachedFavicon = runCatching { tab.getFavicon(64) }.getOrNull() ?: run {
                        val iconFile = if (tabHost.isNotBlank()) {
                            java.io.File(java.io.File(filesDir, "home-shortcut-favicons"), "${tabHost.hashCode()}.png")
                        } else null
                        if (iconFile != null && iconFile.isFile) {
                            runCatching { android.graphics.BitmapFactory.decodeFile(iconFile.absolutePath) }.getOrNull()
                        } else null
                    }
                    fallbackLayer.addView(ImageView(this).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        if (cachedFavicon != null) {
                            setImageBitmap(cachedFavicon)
                        } else {
                            setImageResource(android.R.drawable.ic_menu_view)
                            imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                        }
                    }, LinearLayout.LayoutParams(36.dp, 36.dp).apply { bottomMargin = 8.dp })
                    fallbackLayer.addView(TextView(this).apply {
                        text = tab.title.takeIf { it.isNotBlank() } ?: displayHost.ifBlank { "Web page" }
                        textSize = 13f
                        maxLines = 2
                        gravity = Gravity.CENTER
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setTextColor(onVariant)
                    }, LinearLayout.LayoutParams(-2, -2))
                    previewBox.addView(fallbackLayer, FrameLayout.LayoutParams(-1, -1))

                    val previewImage = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        visibility = View.GONE
                    }
                    previewBox.addView(previewImage, FrameLayout.LayoutParams(-1, -1))

                    loadTabPreviewFromDisk(tab) { cached ->
                        if (cached != null && previewImage.isAttachedToWindow && tab in tabs) {
                            previewImage.setImageBitmap(cached)
                            previewImage.visibility = View.VISIBLE
                            fallbackLayer.visibility = View.GONE
                        } else if (tab === activeTab || cached == null) {
                            captureTabPreview(tab) { fresh ->
                                if (fresh != null && previewImage.isAttachedToWindow && tab in tabs) {
                                    previewImage.setImageBitmap(fresh)
                                    previewImage.visibility = View.VISIBLE
                                    fallbackLayer.visibility = View.GONE
                                }
                            }
                        }
                    }
                }

                card.addView(
                    previewBox,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 132.dp)
                )

                val status = TextView(this).apply {
                    text = when {
                        isPrivate && isActive -> "● Private · Active"
                        isPrivate -> "Private"
                        isActive -> "● Active"
                        else -> "Tap to switch"
                    }
                    textSize = 11f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(2.dp, 6.dp, 2.dp, 0)
                    setTextColor(if (isActive) primary else onVariant)
                }
                card.addView(status)

                card.setOnClickListener {
                    dialog.dismiss()
                    val currentIndex = tabs.indexOf(tab)
                    if (currentIndex >= 0) switchToTab(currentIndex)
                }

                card.setOnLongClickListener {
                    val options = arrayOf(
                        "Duplicate Tab",
                        "Close Other Tabs",
                        "Close Tabs to the Right",
                        "Cancel"
                    )
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                        .setTitle(
                            tab.title.takeIf { it.isNotBlank() }
                                ?: if (isPrivate) "Private Tab" else "Tab"
                        )
                        .setItems(options) { actionDialog, which ->
                            actionDialog.dismiss()
                            dialog.dismiss()
                            when (which) {
                                0 -> duplicateTab(tab)
                                1 -> closeOtherTabs(tab)
                                2 -> closeTabsToRight(tab)
                            }
                        }
                        .show()
                    true
                }

                card.setOnDragListener { _, event ->
                    when (event.action) {
                        android.view.DragEvent.ACTION_DRAG_STARTED -> event.localState is WebView
                        android.view.DragEvent.ACTION_DRAG_ENTERED -> {
                            card.alpha = 0.7f
                            true
                        }
                        android.view.DragEvent.ACTION_DRAG_EXITED -> {
                            card.alpha = 1f
                            true
                        }
                        android.view.DragEvent.ACTION_DROP -> {
                            card.alpha = 1f
                            val source = event.localState as? WebView
                            if (source != null && source !== tab && (source in privateTabs) == isPrivate) {
                                reorderTab(source, tab)
                                renderSwitcher(false)
                            }
                            true
                        }
                        android.view.DragEvent.ACTION_DRAG_ENDED -> {
                            card.alpha = 1f
                            true
                        }
                        else -> true
                    }
                }

                val cardParams = android.widget.GridLayout.LayoutParams().apply {
                    width = 0
                    height = LinearLayout.LayoutParams.WRAP_CONTENT
                    columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
                    setMargins(5.dp, 5.dp, 5.dp, 7.dp)
                }
                tabList.addView(card, cardParams)
                if (animateCards) {
                    card.alpha = 0f
                    card.scaleX = 0.96f
                    card.scaleY = 0.96f
                    card.translationY = 14.dp.toFloat()
                    card.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationY(0f)
                        .setStartDelay((cardPos.coerceAtMost(8) * 24L))
                        .setDuration(220L)
                        .setInterpolator(android.view.animation.DecelerateInterpolator())
                        .start()
                }
            }
        }

        normalToggleBtn.setOnClickListener {
            if (showingPrivateSection) {
                showingPrivateSection = false
                renderSwitcher(true)
            }
        }
        privateToggleBtn.setOnClickListener {
            if (!showingPrivateSection && tabs.any { it in privateTabs }) {
                showingPrivateSection = true
                renderSwitcher(true)
            }
        }

        renderSwitcher(true)

        panel.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        val bottomActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 8.dp, 0, 2.dp)
        }

        val newTabButton = com.google.android.material.button.MaterialButton(this).apply {
            text = "+ New Tab"
            isAllCaps = false
            textSize = 14f
            cornerRadius = 24.dp
            insetTop = 0
            insetBottom = 0
            backgroundTintList = android.content.res.ColorStateList.valueOf(primary)
            setTextColor(onPrimary)
            setOnClickListener {
                dialog.dismiss()
                createNewTab()
            }
        }
        bottomActions.addView(
            newTabButton,
            LinearLayout.LayoutParams(0, 48.dp, 1f).apply { marginEnd = 6.dp }
        )

        val newPrivateTabButton = com.google.android.material.button.MaterialButton(this).apply {
            text = "Private"
            setIconResource(R.drawable.ic_menu_private_tab)
            iconSize = 18.dp
            iconTint = android.content.res.ColorStateList.valueOf(onSecondaryContainer)
            isAllCaps = false
            textSize = 14f
            cornerRadius = 24.dp
            insetTop = 0
            insetBottom = 0
            backgroundTintList = android.content.res.ColorStateList.valueOf(secondaryContainer)
            setTextColor(onSecondaryContainer)
            setOnClickListener {
                dialog.dismiss()
                createPrivateTab()
            }
        }
        bottomActions.addView(
            newPrivateTabButton,
            LinearLayout.LayoutParams(0, 48.dp, 1f).apply { marginStart = 6.dp }
        )

        panel.addView(
            bottomActions,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(panel) { v, insets ->
            val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(16.dp, systemBars.top + 8.dp, 16.dp, systemBars.bottom + 8.dp)
            insets
        }

        dialog = android.app.Dialog(this)
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else false
        }
        panel.layoutParams = android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        )
        dialog.setContentView(panel)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.apply {
            setLayout(
                android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.MATCH_PARENT
            )
            setDimAmount(0.18f)
        }
    }

    private fun showSearchEngineSettingsPicker(onSelected: () -> Unit) {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val engines = listOf(
            Triple("google", "Google", "Search the web with Google"),
            Triple("brave", "Brave Search", "Independent search index"),
            Triple("duckduckgo", "DuckDuckGo", "Private search with tracker blocking"),
            Triple("bing", "Microsoft Bing", "Microsoft web search"),
            Triple("wikipedia", "Wikipedia", "Search the free encyclopedia"),
            Triple("yahoo", "Yahoo", "Yahoo web search")
        )
        val background = themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background)
        val surface = themedColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.zero_surface)
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val onVariant = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        val outline = themedColor(com.google.android.material.R.attr.colorOutlineVariant, R.color.zero_hint)
        val primary = themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent)
        val dialog = android.app.Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(background)
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, systemBars.top, 0, systemBars.bottom)
            insets
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else false
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp, 12.dp, 16.dp, 12.dp)
        }
        val back = createTransparentIconButton(
            iconRes = R.drawable.ic_arrow_back,
            tint = onSurface,
            contentDescriptionText = "Back to settings"
        ) { dialog.dismiss() }
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14.dp, 0, 0, 0)
        }
        titleBlock.addView(TextView(this).apply {
            text = "Search engine"
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(onSurface)
        })
        titleBlock.addView(TextView(this).apply {
            text = "Choose your default search provider"
            textSize = 12f
            setTextColor(onVariant)
        })
        header.addView(back, LinearLayout.LayoutParams(48.dp, 48.dp))
        header.addView(titleBlock, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)

        val scroll = android.widget.ScrollView(this).apply { isFillViewport = true }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 12.dp, 16.dp, 24.dp)
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val selectedEngine = prefs.getString("search_engine", "brave") ?: "brave"
        engines.forEach { (key, name, description) ->
            val selected = key == selectedEngine
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(14.dp, 12.dp, 14.dp, 12.dp)
                isClickable = true
                isFocusable = true
                setBackground(android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 18.dp.toFloat()
                    setColor(if (selected) themedColor(com.google.android.material.R.attr.colorSecondaryContainer, R.color.zero_surface) else surface)
                })
            }
            val icon = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                val resource = when (key) {
                    "google" -> R.drawable.engine_google_vector
                    "duckduckgo" -> R.drawable.engine_duckduckgo_vector
                    "brave" -> R.drawable.engine_brave_vector
                    "bing" -> R.drawable.engine_bing_vector
                    "yahoo" -> R.drawable.engine_yahoo_vector
                    "wikipedia" -> R.drawable.engine_wikipedia_vector
                    else -> 0
                }
                if (resource != 0) {
                    setImageResource(resource)
                } else {
                    val bitmap = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(bitmap)
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = primary
                    }
                    canvas.drawCircle(48f, 48f, 46f, paint)
                    paint.color = background
                    paint.textAlign = android.graphics.Paint.Align.CENTER
                    paint.typeface = android.graphics.Typeface.create("sans-serif-bold", android.graphics.Typeface.BOLD)
                    paint.textSize = if (key == "yahoo") 38f else 48f
                    canvas.drawText(if (key == "yahoo") "Y!" else name.take(1), 48f, 64f, paint)
                    setImageBitmap(bitmap)
                }
                contentDescription = name + " icon"
            }
            item.addView(icon, LinearLayout.LayoutParams(44.dp, 44.dp).apply {
                marginEnd = 14.dp
            })
            val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            labels.addView(TextView(this).apply {
                text = name
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(onSurface)
            })
            labels.addView(TextView(this).apply {
                text = description
                textSize = 12f
                setTextColor(onVariant)
                setPadding(0, 3.dp, 0, 0)
            })
            item.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
            val radio = android.widget.RadioButton(this).apply {
                isClickable = false
                isFocusable = false
                isChecked = selected
                buttonTintList = android.content.res.ColorStateList.valueOf(if (selected) primary else onVariant)
                contentDescription = if (selected) "Selected" else "Not selected"
            }
            item.addView(radio)
            item.setOnClickListener {
                prefs.edit().putString("search_engine", key).apply()
                dialog.dismiss()
                onSelected()
                Toast.makeText(this, name + " selected", Toast.LENGTH_SHORT).show()
            }
            list.addView(item, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = 9.dp
            })
        }

        dialog.setContentView(root)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout(-1, -1)
    }

    private inner class SettingsPageUi(
        private val dialog: android.app.Dialog,
        title: String,
        subtitle: String
    ) {
        private val screenBackground = themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background)
        private val surface = themedColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.zero_surface)
        private val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        private val onVariant = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        private val outline = themedColor(com.google.android.material.R.attr.colorOutlineVariant, R.color.zero_hint)

        val screen = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(screenBackground)
        }
        val content = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 10.dp, 16.dp, 28.dp)
        }

        init {
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(screen) { v, insets ->
                val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                v.setPadding(0, systemBars.top, 0, systemBars.bottom)
                insets
            }
            val header = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(16.dp, 12.dp, 16.dp, 12.dp)
                setBackgroundColor(surface)
            }
            val back = createTransparentIconButton(
                iconRes = R.drawable.ic_arrow_back,
                tint = onSurface,
                contentDescriptionText = "Back"
            ) { dialog.dismiss() }
            val heading = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(14.dp, 0, 0, 0)
            }
            heading.addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 22f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(onSurface)
            })
            heading.addView(TextView(this@MainActivity).apply {
                text = subtitle
                textSize = 12f
                setTextColor(onVariant)
            })
            header.addView(back, LinearLayout.LayoutParams(48.dp, 48.dp))
            header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
            screen.addView(header)

            val scroll = android.widget.ScrollView(this@MainActivity)
            scroll.addView(content)
            screen.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        private fun card(): LinearLayout = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 14.dp, 16.dp, 14.dp)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 18.dp.toFloat()
                setColor(surface)
            }
        }

        fun addSection(title: String, subtitle: String) {
            val block = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(4.dp, 20.dp, 4.dp, 9.dp)
            }
            block.addView(TextView(this@MainActivity).apply {
                text = title.uppercase()
                textSize = 12f
                letterSpacing = 0.08f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent))
            })
            block.addView(TextView(this@MainActivity).apply {
                text = subtitle
                textSize = 12f
                setTextColor(onVariant)
                setPadding(0, 3.dp, 0, 0)
            })
            content.addView(block)
        }

        fun addRow(iconRes: Int, title: String, description: String, action: () -> Unit): TextView {
            val row = card().apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = 48.dp
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
            }
            val iconView = ImageView(this@MainActivity).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(onSurface)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(iconView, LinearLayout.LayoutParams(24.dp, 24.dp).apply {
                marginEnd = 14.dp
            })
            val textCol = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
            }
            textCol.addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(onSurface)
            })
            val descriptionView = TextView(this@MainActivity).apply {
                text = description
                textSize = 12f
                setTextColor(onVariant)
                setPadding(0, 4.dp, 0, 0)
            }
            textCol.addView(descriptionView)
            row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
            val chevron = ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_chevron_right)
                imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(chevron, LinearLayout.LayoutParams(20.dp, 20.dp))
            content.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = 8.dp
            })
            return descriptionView
        }

        fun addSwitchRow(
            iconRes: Int,
            title: String,
            description: String,
            checked: Boolean,
            onChanged: (Boolean) -> Unit
        ): androidx.appcompat.widget.SwitchCompat {
            val row = card().apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = 48.dp
            }
            val iconView = ImageView(this@MainActivity).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(onSurface)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(iconView, LinearLayout.LayoutParams(24.dp, 24.dp).apply {
                marginEnd = 14.dp
            })
            val labels = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
            }
            labels.addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(onSurface)
            })
            labels.addView(TextView(this@MainActivity).apply {
                text = description
                textSize = 12f
                setTextColor(onVariant)
                setPadding(0, 4.dp, 0, 0)
            })
            val toggle = androidx.appcompat.widget.SwitchCompat(themedContext()).apply {
                isChecked = checked
                contentDescription = title
                setOnCheckedChangeListener { _, value -> onChanged(value) }
            }
            row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(toggle, LinearLayout.LayoutParams(-2, -2).apply {
                marginStart = 12.dp
            })
            content.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = 8.dp
            })
            return toggle
        }

        fun show(onDismiss: () -> Unit) {
            dialog.setContentView(screen)
            dialog.setCancelable(true)
            dialog.setCanceledOnTouchOutside(false)
            dialog.setOnKeyListener { _, keyCode, event ->
                if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                    dialog.dismiss()
                    true
                } else false
            }
            dialog.setOnDismissListener { onDismiss() }
            dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
            dialog.show()
            dialog.window?.setLayout(-1, -1)
        }
    }

    private fun showSettings() {
        if (activeSettingsDialog?.isShowing == true) return
        settingsDialogOpen = true
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val dialog = android.app.Dialog(themedContext())
        activeSettingsDialog = dialog
        val ui = SettingsPageUi(dialog, "Settings", "Browser preferences and protection")
        fun addSection(title: String, subtitle: String) = ui.addSection(title, subtitle)
        fun addRow(iconRes: Int, title: String, description: String, action: () -> Unit): TextView =
            ui.addRow(iconRes, title, description, action)
        fun addSwitchRow(
            iconRes: Int,
            title: String,
            description: String,
            checked: Boolean,
            onChanged: (Boolean) -> Unit
        ) = ui.addSwitchRow(iconRes, title, description, checked, onChanged)

        addSection("General & appearance", "Set how Zero Browser looks and searches.")
        fun searchEngineLabel(key: String?): String = when (key) {
            "google" -> "Google"
            "wikipedia" -> "Wikipedia"
            "bing" -> "Microsoft Bing"
            "duckduckgo" -> "DuckDuckGo"
            "yahoo" -> "Yahoo"
            else -> "Brave Search"
        }
        lateinit var searchEngineDesc: TextView
        searchEngineDesc = addRow(
            R.drawable.ic_settings_search,
            "Search engine",
            "Selected: " + searchEngineLabel(prefs.getString("search_engine", "brave")) + " · Tap to change"
        ) {
            showSearchEngineSettingsPicker {
                searchEngineDesc.text =
                    "Selected: " + searchEngineLabel(prefs.getString("search_engine", "brave")) + " · Tap to change"
            }
        }
        lateinit var themeDesc: TextView
        fun themeLabel(key: String?): String = when (key) {
            "light" -> "Light"
            "dark" -> "Dark"
            else -> "System default"
        }
        themeDesc = addRow(R.drawable.ic_settings_theme, "Theme", "Current: ${themeLabel(prefs.getString("theme_mode", "system"))}") {
            val labels = arrayOf("System default", "Light", "Dark")
            val keys = arrayOf("system", "light", "dark")
            val selected = keys.indexOf(prefs.getString("theme_mode", "system")).coerceAtLeast(0)
            com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                .setTitle("Theme")
                .setSingleChoiceItems(labels, selected) { choiceDialog, index ->
                    prefs.edit().putString("theme_mode", keys[index]).commit()
                    themeDesc.text = "Current: ${themeLabel(keys[index])}"
                    choiceDialog.dismiss()
                    applyThemeToLiveUi(keys[index])
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        lateinit var addressPosDesc: TextView
        fun addressPosLabel(key: String?): String =
            if (key == "top") "Top (Classic)" else "Bottom (Floating Safari · Experimental)"
        addressPosDesc = addRow(
            R.drawable.ic_settings_search,
            "Address bar position",
            "Current: ${addressPosLabel(prefs.getString("address_bar_position", "bottom"))}"
        ) {
            val labels = arrayOf("Bottom (Floating Safari · Experimental)", "Top (Classic)")
            val keys = arrayOf("bottom", "top")
            val selected = if (prefs.getString("address_bar_position", "bottom") == "top") 1 else 0
            com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                .setTitle("Address bar position")
                .setSingleChoiceItems(labels, selected) { choiceDialog, index ->
                    prefs.edit().putString("address_bar_position", keys[index]).apply()
                    addressPosDesc.text = "Current: ${addressPosLabel(keys[index])}"
                    choiceDialog.dismiss()
                    applyAddressBarPosition(keys[index])
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        addSection("Privacy & security", "Protection, ad & tracker shield, permissions and privacy signals.")
        addRow(
            R.drawable.ic_settings_shield,
            "Privacy & security",
            "HTTPS-first, Safe Browsing, App Lock, Ad & tracker shield, and Privacy signals"
        ) {
            showPrivacyAndSecuritySettings()
        }

        addSection("Website controls", "Control scripts and how pages are displayed.")
        addSwitchRow(
            R.drawable.ic_settings_javascript,
            "JavaScript",
            "Global master switch; saved per-site rules remain in place",
            prefs.getBoolean("javascript_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("javascript_enabled", enabled).apply()
            applyJavaScriptSettingToAllTabs()
            Toast.makeText(this, "JavaScript ${if (enabled) "enabled" else "disabled"}", Toast.LENGTH_SHORT).show()
        }
        addRow(R.drawable.ic_settings_javascript, "Website JavaScript rules", "Allow or block JavaScript for individual websites") {
            showJavaScriptControls()
        }
        addSwitchRow(
            R.drawable.ic_menu_desktop,
            "Desktop site",
            "Use desktop user-agent for the current browser session",
            prefs.getBoolean("desktop_site", false)
        ) { enabled ->
            prefs.edit().putBoolean("desktop_site", enabled).apply()
            tabs.forEach { tab -> applyDesktopSite(tab, enabled) }
            tabs.getOrNull(activeTabIndex)?.reload()
        }

        addSection("Media", "Choose how websites play audio and video.")
        addSwitchRow(
            R.drawable.ic_settings_media,
            "Block autoplay",
            "Require a user gesture before media can start",
            prefs.getBoolean("media_autoplay_requires_gesture", true)
        ) { requireGesture ->
            prefs.edit().putBoolean("media_autoplay_requires_gesture", requireGesture).apply()
            tabs.forEach { tab ->
                runCatching { tab.settings.setMediaPlaybackRequiresUserGesture(requireGesture) }
            }
            Toast.makeText(this, if (requireGesture) "Media autoplay blocked" else "Media autoplay allowed", Toast.LENGTH_SHORT).show()
        }
        addSwitchRow(
            R.drawable.ic_settings_media,
            "Background audio",
            "Allow newly created media to continue when its tab is hidden",
            prefs.getBoolean("background_audio_allowed", true)
        ) { allow ->
            prefs.edit().putBoolean("background_audio_allowed", allow).apply()
            tabs.forEach { tab ->
                runCatching { tab.settings.setAudiblePlaybackRequiresPageVisibility(!allow) }
            }
            applyPrivacyScriptToTabs()
            Toast.makeText(
                this,
                "Background audio preference updated. Reload pages to apply it to existing players.",
                Toast.LENGTH_LONG
            ).show()
        }

        addSection("Automatic cleanup", "Choose which browser data is removed when you tap Exit browser.")
        val exitCleanupKeys = arrayOf(
            "clear_history_on_exit",
            "clear_site_data_on_exit",
            "clear_cache_on_exit",
            "clear_download_list_on_exit",
            "clear_tracking_records_on_exit"
        )
        val exitCleanupShortLabels = arrayOf(
            "History",
            "Cookies & storage",
            "Cache",
            "Downloads list",
            "Tracker records"
        )
        val exitCleanupDialogLabels = arrayOf(
            "Browsing history & open tabs",
            "Cookies & site storage",
            "Cached files",
            "Downloads list",
            "Tracker records (ITP)"
        )
        fun exitCleanupSummary(): String {
            val active = exitCleanupKeys.indices
                .filter { prefs.getBoolean(exitCleanupKeys[it], false) }
                .map { exitCleanupShortLabels[it] }
            return if (active.isEmpty()) {
                "Off · Tap to choose what to clear on exit"
            } else {
                "On: ${active.joinToString(", ")}"
            }
        }
        lateinit var exitCleanupDesc: TextView
        exitCleanupDesc = addRow(
            R.drawable.ic_settings_clear_data,
            "Clear data on exit",
            exitCleanupSummary()
        ) {
            val checked = BooleanArray(exitCleanupKeys.size) { idx ->
                prefs.getBoolean(exitCleanupKeys[idx], false)
            }
            com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                .setTitle("Clear data on exit")
                .setMultiChoiceItems(exitCleanupDialogLabels, checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ ->
                    val editor = prefs.edit()
                    exitCleanupKeys.forEachIndexed { idx, key ->
                        editor.putBoolean(key, checked[idx])
                    }
                    editor.apply()
                    exitCleanupDesc.text = exitCleanupSummary()
                }
                .show()
        }

        addSection("About", "App information, developer and open-source licenses.")
        addRow(
            R.drawable.ic_settings_about,
            "About Zero Browser",
            "Version ${BuildConfig.VERSION_NAME} · Developed by Deepak"
        ) {
            showAboutPage()
        }

        ui.show {
            if (activeSettingsDialog === dialog) {
                activeSettingsDialog = null
                settingsDialogOpen = false
            }
        }
    }

    private fun showPrivacyAndSecuritySettings() {
        if (activePrivacySettingsDialog?.isShowing == true) return
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val dialog = android.app.Dialog(themedContext())
        activePrivacySettingsDialog = dialog
        val ui = SettingsPageUi(
            dialog,
            "Privacy & security",
            "Protection controls, ad & tracker shield, and privacy signals"
        )

        ui.addSection("Privacy & security", "Protection controls, site access and privacy data.")
        ui.addSwitchRow(
            R.drawable.ic_settings_https,
            "HTTPS-first navigation",
            "Try HTTPS first; ask before falling back to an unencrypted HTTP connection",
            prefs.getBoolean("https_first_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("https_first_enabled", enabled).apply()
            Toast.makeText(
                this,
                if (enabled) "HTTPS-first navigation enabled" else "HTTPS-first navigation disabled",
                Toast.LENGTH_SHORT
            ).show()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_shield,
            "Safe browsing protection",
            "Warn locally before opening known phishing or lookalike credential-harvesting domains",
            prefs.getBoolean("safe_browsing_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("safe_browsing_enabled", enabled).apply()
        }
        lateinit var appLockSwitch: androidx.appcompat.widget.SwitchCompat
        appLockSwitch = ui.addSwitchRow(
            R.drawable.ic_settings_shield,
            "Lock browser with Biometric / PIN",
            "Require device biometric or screen-lock PIN when opening or returning to Zero Browser",
            prefs.getBoolean("app_lock_enabled", false)
        ) { enabled ->
            if (enabled) {
                val bm = getSystemService(android.hardware.biometrics.BiometricManager::class.java)
                val authenticators = android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                val canAuth = bm?.canAuthenticate(authenticators) ==
                    android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
                if (!canAuth) {
                    Toast.makeText(
                        this,
                        "Set up a device PIN, pattern, or biometric first in Android Settings",
                        Toast.LENGTH_LONG
                    ).show()
                    prefs.edit().putBoolean("app_lock_enabled", false).apply()
                    appLockSwitch.isChecked = false
                    return@addSwitchRow
                }
            }
            prefs.edit().putBoolean("app_lock_enabled", enabled).apply()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_clear_data,
            "Auto-close private tabs after 5 min",
            "Close all private tabs and clear private session data after 5 minutes in the background",
            prefs.getBoolean("private_tabs_auto_wipe", false)
        ) { enabled ->
            prefs.edit().putBoolean("private_tabs_auto_wipe", enabled).apply()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_keyboard,
            "Block personalized keyboard learning",
            "Prevent keyboard personalization in website fields; an already-focused field may need refocusing",
            prefs.getBoolean("block_personalized_learning", true)
        ) { enabled ->
            prefs.edit().putBoolean("block_personalized_learning", enabled).apply()
            tabs.filter { it !in privateTabs }.forEach { tab ->
                runCatching {
                    tab.settings.setPersonalizedLearningEnabled(!enabled)
                }
            }
            Toast.makeText(
                this,
                if (enabled) "Keyboard personalization blocked" else "Keyboard personalization allowed",
                Toast.LENGTH_SHORT
            ).show()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_tracking,
            "Remove tracking parameters",
            "Strip common ad and analytics IDs from top-level website links",
            prefs.getBoolean("tracking_parameter_cleanup_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("tracking_parameter_cleanup_enabled", enabled).apply()
            Toast.makeText(
                this,
                if (enabled) "Tracking parameter cleanup enabled" else "Tracking parameter cleanup disabled",
                Toast.LENGTH_SHORT
            ).show()
        }

        ui.addSection("Ad & tracker shield", "uBlock-compatible network, script, scriptlet, cosmetic and cookie blocking.")
        ui.addSwitchRow(
            R.drawable.ic_settings_adblock,
            "Ad & tracker blocking",
            "Block ads, trackers, popups and unwanted third-party subresources",
            prefs.getBoolean("adblock_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("adblock_enabled", enabled).apply()
            applyAdblockPolicyToAllTabs()
            Toast.makeText(
                this,
                if (enabled) "Ad & tracker shield enabled" else "Ad & tracker shield disabled",
                Toast.LENGTH_SHORT
            ).show()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_javascript,
            "Script & anti-adblock protection",
            "Block ad/tracker scripts, apply \$redirect surrogates and run ##+js() scriptlets",
            prefs.getBoolean("adblock_script_blocking_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("adblock_script_blocking_enabled", enabled).apply()
            applyAdblockPolicyToAllTabs()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_shield,
            "Cosmetic & cookie-banner hiding",
            "Hide ad slots, sponsored cards, procedural :has() elements and cookie consent overlays",
            prefs.getBoolean("adblock_cosmetic_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("adblock_cosmetic_enabled", enabled).apply()
            applyAdblockPolicyToAllTabs()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_cookies,
            "Strip tracker cookies",
            "Remove Cookie headers on matched ad/tracker requests alongside third-party cookie policy",
            prefs.getBoolean("adblock_cookie_blocking_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("adblock_cookie_blocking_enabled", enabled).apply()
            applyAdblockPolicyToAllTabs()
        }
        fun adblockModeSummary(mode: String?): String = if (mode == "aggressive") {
            "Aggressive — Block first-party and third-party ads, scripts & trackers"
        } else {
            "Standard — Block third-party ads & trackers (Recommended)"
        }
        lateinit var adblockModeDesc: TextView
        adblockModeDesc = ui.addRow(
            R.drawable.ic_settings_adblock,
            "Adblock protection mode",
            adblockModeSummary(prefs.getString("adblock_mode", "standard"))
        ) {
            val labels = arrayOf(
                "Standard — Block third-party ads & trackers (Recommended)",
                "Aggressive — Also block first-party ads, scripts & trackers"
            )
            val values = arrayOf("standard", "aggressive")
            val checked = values.indexOf(prefs.getString("adblock_mode", "standard")).coerceAtLeast(0)
            com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                .setTitle("Adblock protection mode")
                .setSingleChoiceItems(labels, checked) { picker, which ->
                    val chosen = values[which]
                    prefs.edit().putString("adblock_mode", chosen).apply()
                    adblockModeDesc.text = adblockModeSummary(chosen)
                    applyAdblockPolicyToAllTabs()
                    picker.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        val regionalPair = FilterListUpdater.regionalSourceForLocale()
        val regionalSubtitle = if (regionalPair != null) {
            "Auto-include ${regionalPair.first} filter list for ${java.util.Locale.getDefault().displayLanguage}"
        } else {
            "Auto-include regional filter list when available for your device language"
        }
        ui.addSwitchRow(
            R.drawable.ic_globe,
            "Regional language filters",
            regionalSubtitle,
            prefs.getBoolean("adblock_regional_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("adblock_regional_enabled", enabled).apply()
        }
        val lastRules = prefs.getInt("adblock_last_rule_count", 0)
        val lastSources = prefs.getInt("adblock_last_source_count", 0)
        val filterStatus = if (lastRules > 0) {
            "Active: $lastRules rules from $lastSources lists · Tap to update EasyList, EasyPrivacy & uBlock lists"
        } else {
            "Using bundled rules · Tap to download EasyList, EasyPrivacy, uBlock & cookie lists"
        }
        ui.addRow(R.drawable.ic_download_retry, "Update adblock filter lists", filterStatus) {
            Toast.makeText(this, "Updating uBlock & EasyList filters...", Toast.LENGTH_SHORT).show()
            adblockExecutor.execute {
                runCatching { FilterListUpdater.update(this) }
                    .onSuccess { result ->
                        adblockHandler.post {
                            if (!isFinishing && !isDestroyed) {
                                refreshAdblockRulesForOpenTabs()
                                Toast.makeText(
                                    this,
                                    "Updated ${result.ruleCount} rules from ${result.sourceCount} lists",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                    .onFailure {
                        adblockHandler.post {
                            if (!isFinishing && !isDestroyed) {
                                Toast.makeText(
                                    this,
                                    "Filter list update failed; keeping active rules",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
            }
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_shield,
            "Tracking Prevention",
            "Reduce known tracking across websites",
            prefs.getBoolean("tracking_prevention_enabled", true)
        ) { enabled ->
            (application as ZeroBrowserApplication).browserContext.setTrackingPreventionEnabled(enabled)
            privateBrowserContext?.setTrackingPreventionEnabled(enabled)
            prefs.edit().putBoolean("tracking_prevention_enabled", enabled).apply()
            Toast.makeText(this, "Tracking Prevention ${if (enabled) "enabled" else "disabled"}", Toast.LENGTH_SHORT).show()
        }
        ui.addRow(R.drawable.ic_globe, "Third-party activity", "Review third-party domains WebKit observed in loaded pages") {
            showTrackingPreventionSummary()
        }
        ui.addRow(R.drawable.ic_settings_permissions, "Website permissions", "Manage location and notification permissions") {
            showWebsitePermissionManager()
        }
        ui.addRow(R.drawable.ic_settings_cookies, "Cookie controls", "Choose how websites can use cookies") {
            showCookieControls()
        }
        ui.addRow(R.drawable.ic_settings_clear_data, "Clear browsing data", "Clear history, cookies, cache and website data") {
            showClearBrowsingDataDialog()
        }

        ui.addSection("Advanced privacy signals", "Enforced natively on HTTP requests, settings, and document start.")
        ui.addSwitchRow(
            R.drawable.ic_settings_shield,
            "Global Privacy Control",
            "Send HTTP Sec-GPC: 1 header and expose navigator.globalPrivacyControl=true",
            prefs.getBoolean("gpc_signal_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("gpc_signal_enabled", enabled).apply()
            applyPrivacyScriptToTabs()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_shield,
            "Do Not Track",
            "Send HTTP DNT: 1 header and expose navigator.doNotTrack='1'",
            prefs.getBoolean("dnt_signal_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("dnt_signal_enabled", enabled).apply()
            applyPrivacyScriptToTabs()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_shield,
            "Referrer protection",
            "Strip Referer headers across cross-origin/redirect requests and set no-referrer policy",
            prefs.getBoolean("referrer_protection_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("referrer_protection_enabled", enabled).apply()
            applyPrivacyScriptToTabs()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_webrtc,
            "Disable DNS prefetching",
            "Prevent speculative WebKit and link[rel=dns-prefetch] hostname lookups",
            prefs.getBoolean("dns_prefetch_protection_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("dns_prefetch_protection_enabled", enabled).apply()
            applyPrivacyScriptToTabs()
        }
        ui.addRow(
            R.drawable.ic_settings_shield,
            "Private DNS (Encrypted DNS)",
            getPrivateDnsStatusSummary()
        ) {
            runCatching {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS))
            }.onFailure {
                runCatching {
                    startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS))
                }
            }
        }
        val currentWebRtcMode = WebRtcPrivacyPolicy.normalizeMode(
            prefs.getString("webrtc_policy", null),
            prefs.getBoolean("block_webrtc_enabled", true)
        )
        val webRtcLabels = arrayOf(
            "Strict — Block WebRTC completely (Recommended)",
            "Mask IPs — Relay only / strip local & STUN IPs",
            "Allow — Standard WebRTC behavior"
        )
        val webRtcValues = arrayOf(
            WebRtcPrivacyPolicy.MODE_BLOCK,
            WebRtcPrivacyPolicy.MODE_MASK_IP,
            WebRtcPrivacyPolicy.MODE_ALLOW
        )
        fun webRtcSummaryFor(mode: String): String = when (mode) {
            WebRtcPrivacyPolicy.MODE_MASK_IP -> "WebRTC allowed with relay-only / ICE candidate IP masking"
            WebRtcPrivacyPolicy.MODE_ALLOW -> "Standard WebRTC enabled without IP masking"
            else -> "WebRTC PeerConnection & MediaStream APIs disabled"
        }
        lateinit var webRtcDesc: TextView
        webRtcDesc = ui.addRow(R.drawable.ic_settings_webrtc, "WebRTC IP leak protection", webRtcSummaryFor(currentWebRtcMode)) {
            val latestMode = WebRtcPrivacyPolicy.normalizeMode(
                prefs.getString("webrtc_policy", null),
                prefs.getBoolean("block_webrtc_enabled", true)
            )
            val checked = webRtcValues.indexOf(latestMode).coerceAtLeast(0)
            com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                .setTitle("WebRTC IP leak protection")
                .setSingleChoiceItems(webRtcLabels, checked) { picker, which ->
                    val chosen = webRtcValues[which]
                    prefs.edit()
                        .putString("webrtc_policy", chosen)
                        .putBoolean("block_webrtc_enabled", chosen == WebRtcPrivacyPolicy.MODE_BLOCK)
                        .apply()
                    applyPrivacyScriptToTabs()
                    webRtcDesc.text = webRtcSummaryFor(chosen)
                    picker.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        ui.addSwitchRow(
            R.drawable.ic_settings_shield,
            "Reduce fingerprinting surface",
            "Protect Canvas, OffscreenCanvas + Workers, WebGL readPixels, AudioAnalyser, Fonts, and Screen",
            prefs.getBoolean("fingerprinting_reduction_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("fingerprinting_reduction_enabled", enabled).apply()
            applyPrivacyScriptToTabs()
        }
        ui.addSwitchRow(
            R.drawable.ic_menu_history,
            "Mask timezone as UTC",
            "Report UTC in Date and Intl.DateTimeFormat to reduce timezone fingerprinting",
            prefs.getBoolean("mask_timezone_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("mask_timezone_enabled", enabled).apply()
            applyPrivacyScriptToTabs()
        }
        ui.addSwitchRow(
            R.drawable.ic_globe,
            "Standardize browser language",
            "Align Accept-Language header and navigator.languages to en-US consistently",
            prefs.getBoolean("standardize_language_enabled", true)
        ) { enabled ->
            prefs.edit().putBoolean("standardize_language_enabled", enabled).apply()
            applyPrivacyScriptToTabs()
        }

        ui.show {
            if (activePrivacySettingsDialog === dialog) {
                activePrivacySettingsDialog = null
            }
        }
    }

    private fun showAboutPage() {
        if (activeAboutDialog?.isShowing == true) return
        val ctx = themedContext()
        val dialog = android.app.Dialog(ctx)
        activeAboutDialog = dialog
        val ui = SettingsPageUi(
            dialog,
            "About Zero Browser",
            "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        )

        val surface = themedColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.zero_surface)
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val onVariant = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        val primary = themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent)

        val heroCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(20.dp, 24.dp, 20.dp, 22.dp)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 22.dp.toFloat()
                setColor(surface)
            }
        }
        heroCard.addView(ImageView(ctx).apply {
            setImageResource(R.mipmap.ic_launcher)
            contentDescription = "Zero Browser logo"
        }, LinearLayout.LayoutParams(68.dp, 68.dp))
        heroCard.addView(TextView(ctx).apply {
            text = "Zero Browser"
            textSize = 22f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(onSurface)
            setPadding(0, 14.dp, 0, 2.dp)
        })
        heroCard.addView(TextView(ctx).apply {
            text = "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · Developed by Deepak"
            textSize = 13f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(primary)
            gravity = Gravity.CENTER
        })
        heroCard.addView(TextView(ctx).apply {
            text = "A fast, privacy-first Android browser powered by WPE WebKit and Rust adblocking — " +
                "engineered for zero tracking, strong security defaults, and distraction-free browsing."
            textSize = 13f
            setTextColor(onVariant)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.25f)
            setPadding(0, 12.dp, 0, 0)
        })
        ui.content.addView(heroCard, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = 8.dp
            bottomMargin = 8.dp
        })

        ui.addSection("Credits", "Project authorship and core architecture.")
        ui.addRow(
            R.drawable.ic_settings_about,
            "Developer",
            "Deepak"
        ) {
            Toast.makeText(this, "Zero Browser · Built by Deepak", Toast.LENGTH_SHORT).show()
        }
        ui.addRow(
            R.drawable.ic_settings_shield,
            "Browser & Shield Engine",
            "WPE WebKit 2.55 + Brave adblock-rust (v0.13.6)"
        ) { }

        ui.addSection("Open-source licenses", "Third-party software and filter lists used in Zero Browser.")
        fun showLicenseDialog(title: String, body: String) {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                .setTitle(title)
                .setMessage(body)
                .setPositiveButton("Close", null)
                .show()
        }
        ui.addRow(
            R.drawable.ic_globe,
            "WPE WebKit & WPE Android",
            "LGPL-2.1 · Igalia S.L. & WebKit Contributors"
        ) {
            showLicenseDialog(
                "WPE WebKit & WPE Android",
                "Licensed under the GNU Lesser General Public License v2.1 (LGPL-2.1) and WebKit BSD/LGPL components.\n\n" +
                    "Provides the core web rendering engine, networking, media playback, and Android wpeview wrapper."
            )
        }
        ui.addRow(
            R.drawable.ic_settings_adblock,
            "Brave adblock-rust",
            "MPL-2.0 · Brave Software (v0.13.6)"
        ) {
            showLicenseDialog(
                "Brave adblock-rust",
                "Licensed under the Mozilla Public License 2.0 (MPL-2.0).\n\n" +
                    "Powers Zero Browser's Rust network, scriptlet, `\$redirect` surrogate, and cosmetic filtering engine, " +
                    "along with serde, serde_json, base64, psl, idna, regex, and aho-corasick (MIT / Apache-2.0 / Unicode-3.0)."
            )
        }
        ui.addRow(
            R.drawable.ic_settings_theme,
            "AndroidX, Material 3 & Kotlin",
            "Apache-2.0 · JetBrains & Google"
        ) {
            showLicenseDialog(
                "AndroidX, Material 3 & Kotlin",
                "Licensed under the Apache License 2.0:\n\n" +
                    "• Kotlin Standard Library\n" +
                    "• AndroidX AppCompat, Core KTX, WorkManager\n" +
                    "• Material Components for Android (Material 3)\n" +
                    "• Khronos OpenXR Loader"
            )
        }
        ui.addRow(
            R.drawable.ic_settings_tracking,
            "Filter Lists & Threat Feeds",
            "EasyList, EasyPrivacy, uAssets, Peter Lowe (GPLv3 / CC-BY-SA)"
        ) {
            showLicenseDialog(
                "Filter Lists & Threat Feeds",
                "• EasyList & EasyPrivacy (GPLv3 / CC-BY-SA 3.0)\n" +
                    "• uBlock Origin uAssets: filters, privacy, quick-fixes, annoyances-cookies, unbreak, badware (GPLv3)\n" +
                    "• Peter Lowe's Ad and Tracking Server List\n" +
                    "• Regional EasyList / Adblock Plus filter lists"
            )
        }
        ui.addRow(
            R.drawable.ic_settings_media,
            "Bundled Native Libraries",
            "GStreamer, FFmpeg, OpenSSL, Cairo, HarfBuzz, ICU, SQLite"
        ) {
            showLicenseDialog(
                "Bundled Native Libraries",
                "• Networking & TLS: OpenSSL (Apache-2.0), libcurl (MIT/curl), nghttp2 (MIT), libsoup-3.0 (LGPL-2.0+), GLib/GIO (LGPL-2.1+), libpsl (MIT)\n" +
                    "• Media & Codecs: GStreamer (LGPL-2.1+), FFmpeg (LGPL-2.1+), OpenH264 & dav1d (BSD-2-Clause), Opus/Vorbis/Ogg/FLAC/WebP/libjpeg-turbo/libpng\n" +
                    "• Graphics & Text: Cairo (LGPL-2.1/MPL-1.1), Pango (LGPL-2.0+), HarfBuzz (MIT), FreeType (FTL/GPLv2), ICU (Unicode-3.0), SQLite (Public Domain), zlib (Zlib)"
            )
        }

        ui.show {
            if (activeAboutDialog === dialog) {
                activeAboutDialog = null
            }
        }
    }

    private fun applyNativePrivacyRequestPolicy(view: WebView) {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        view.setPrivacyRequestPolicy(
            prefs.getBoolean("gpc_signal_enabled", true),
            prefs.getBoolean("dnt_signal_enabled", true),
            prefs.getBoolean("referrer_protection_enabled", true)
        )
    }

    private fun applyPrivacyScriptToTabs() {
        val app = application as ZeroBrowserApplication
        app.applyLanguagePolicy(app.browserContext)
        privateBrowserContext?.let(app::applyLanguagePolicy)
        tabs.forEach { tab ->
            runCatching {
                applyWebRtcAndDnsSettings(tab)
                applyPrivacyScript(tab)
                applyNativePrivacyRequestPolicy(tab)
            }
        }
        Toast.makeText(
            this,
            "Privacy settings updated. Reload open pages to apply changes.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun applyPrivacyScript(view: WebView, overrideUrl: String? = null) {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val shieldOverride = SiteShieldPolicy.loadOverride(
            getSharedPreferences(SiteShieldPolicy.PREFS_NAME, MODE_PRIVATE),
            overrideUrl ?: view.url
        )
        val globalWebRtc = WebRtcPrivacyPolicy.normalizeMode(
            prefs.getString("webrtc_policy", null),
            prefs.getBoolean("block_webrtc_enabled", true)
        )
        val policy = PrivacyProtectionPolicy(
            gpcEnabled = prefs.getBoolean("gpc_signal_enabled", true),
            dntEnabled = prefs.getBoolean("dnt_signal_enabled", true),
            referrerProtectionEnabled = prefs.getBoolean("referrer_protection_enabled", true),
            fingerprintingReductionEnabled = SiteShieldPolicy.effectiveFingerprinting(
                prefs.getBoolean("fingerprinting_reduction_enabled", true),
                shieldOverride
            ),
            maskTimezoneEnabled = prefs.getBoolean("mask_timezone_enabled", true),
            standardizeLanguageEnabled = prefs.getBoolean("standardize_language_enabled", true),
            webRtcMode = SiteShieldPolicy.effectiveWebRtcMode(globalWebRtc, shieldOverride),
            blockDnsPrefetchInDom = prefs.getBoolean("dns_prefetch_protection_enabled", true),
            allowBackgroundAudio = prefs.getBoolean("background_audio_allowed", true),
            blockClickHijackOverlays = SiteShieldPolicy.effectiveAdblock(
                prefs.getBoolean("adblock_enabled", true),
                shieldOverride
            ),
            sessionSeed = privacySessionSeed
        )
        view.setDocumentStartScript(PrivacyScriptBuilder.build(policy))
    }

    private fun cleanTrackingParameters(rawUrl: String): String {
        val enabled = getSharedPreferences(
            "zero_browser_settings", MODE_PRIVATE
        ).getBoolean("tracking_parameter_cleanup_enabled", true)
        if (!enabled) return rawUrl

        return runCatching {
            val uri = android.net.Uri.parse(rawUrl)
            if (!uri.scheme.equals("http", true) &&
                !uri.scheme.equals("https", true) || uri.host.isNullOrBlank()
            ) return@runCatching rawUrl

            val trackingNames = setOf(
                "gclid", "dclid", "gbraid", "wbraid", "fbclid", "igshid",
                "msclkid", "ttclid", "twclid", "yclid", "mc_cid", "mc_eid",
                "_ga", "_gl", "_hsenc", "_hsmi", "mkt_tok", "vero_id",
                "oly_anon_id", "oly_enc_id", "s_cid", "wickedid"
            )
            val query = uri.encodedQuery ?: return@runCatching rawUrl
            val parts = query.split('&')
            val kept = parts.filter { part ->
                if (part.isEmpty()) return@filter true
                val encodedName = part.substringBefore('=')
                val name = android.net.Uri.decode(encodedName.replace("+", " "))
                !name.startsWith("utm_", ignoreCase = true) &&
                    name.lowercase() !in trackingNames
            }
            if (kept.size == parts.size) rawUrl
            else {
                val removed = parts.size - kept.size
                PrivacyDashboardStats.queueIncrement(
                    ShieldStatCategory.TRACKING_PARAMS,
                    removed.toLong()
                )
                scheduleStatsFlush()
                uri.buildUpon()
                    .encodedQuery(kept.takeIf { it.isNotEmpty() }?.joinToString("&"))
                    .build()
                    .toString()
            }
        }.getOrDefault(rawUrl)
    }

    private fun loadUrlWithHttpsFirst(view: WebView, rawUrl: String) {
        val cleanedUrl = cleanTrackingParameters(rawUrl)
        val httpsFirst = SiteShieldPolicy.effectiveHttpsFirst(
            getSharedPreferences(
                "zero_browser_settings", MODE_PRIVATE
            ).getBoolean("https_first_enabled", true),
            SiteShieldPolicy.loadOverride(
                getSharedPreferences(SiteShieldPolicy.PREFS_NAME, MODE_PRIVATE),
                cleanedUrl
            )
        )
        val targetUrl = if (httpsFirst) {
            runCatching {
                val uri = android.net.Uri.parse(cleanedUrl)
                if (uri.scheme.equals("http", ignoreCase = true) &&
                    !uri.host.isNullOrBlank()
                ) {
                    PrivacyDashboardStats.queueIncrement(ShieldStatCategory.HTTPS_UPGRADES)
                    scheduleStatsFlush()
                    uri.buildUpon().scheme("https").build().toString()
                } else {
                    cleanedUrl
                }
            }.getOrDefault(cleanedUrl)
        } else {
            cleanedUrl
        }
        val originalUri = runCatching { android.net.Uri.parse(cleanedUrl) }.getOrNull()
        if (httpsFirst &&
            originalUri?.scheme.equals("http", ignoreCase = true) &&
            targetUrl.startsWith("https://", ignoreCase = true)
        ) {
            httpsFirstUpgrades[view] = HttpsFirstUpgrade(cleanedUrl)
        } else {
            httpsFirstUpgrades.remove(view)
        }
        val desktopEnabled = getSharedPreferences(
            "zero_browser_settings", MODE_PRIVATE
        ).getBoolean("desktop_site", false)
        applyDesktopSite(view, desktopEnabled, targetUrl)
        view.loadUrl(targetUrl)
    }

    private fun showHttpsFallbackWarning(view: WebView, failedHttpsUrl: String) {
        val failedUri = runCatching { android.net.Uri.parse(failedHttpsUrl) }.getOrNull()
            ?: return
        if (failedUri.host.isNullOrBlank()) return
        val httpUrl = failedUri.buildUpon().scheme("http").build().toString()

        if (view !in tabs || isFinishing || isDestroyed) return
        com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Secure connection unavailable")
            .setMessage(
                "This site could not be reached over HTTPS. Continuing over HTTP is unencrypted " +
                    "and may expose your activity to others on the network. Continue anyway?"
            )
            .setNegativeButton("Stay secure", null)
            .setPositiveButton("Continue over HTTP") { _, _ ->
                if (view in tabs && !isFinishing && !isDestroyed) {
                    android.util.Log.w(
                        "ZeroBrowser",
                        "User accepted HTTPS-first HTTP fallback: $httpUrl"
                    )
                    view.loadUrl(httpUrl)
                }
            }
            .show()
    }

    private val prefetchedDnsHosts = hashSetOf<String>()

    private fun prefetchDnsHost(host: String) {
        val cleanHost = host.trim().lowercase(java.util.Locale.ROOT)
        if (cleanHost.isEmpty() || !::browser.isInitialized || browser in privateTabs) return
        if (prefetchedDnsHosts.add(cleanHost)) {
            runCatching { browser.prefetchDns(cleanHost) }
        }
    }

    private fun prefetchConfiguredSearchEngineHost() {
        val engine = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getString("search_engine", "brave")
            .orEmpty()
        val searchUrl = BrowserUrlResolver.resolve("search", engine) ?: return
        val host = runCatching { android.net.Uri.parse(searchUrl).host }.getOrNull() ?: return
        prefetchDnsHost(host)
    }

    private fun navigate(): Boolean = navigateWithInput(addressBar.text.toString())

    private fun navigateWithInput(rawInput: String): Boolean {
        val engine = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getString("search_engine", "brave")
            .orEmpty()
        val url = BrowserUrlResolver.resolve(rawInput, engine)
        if (url == null) {
            Toast.makeText(
                this,
                if (rawInput.isBlank()) "Enter a website or search" else "Enter a valid website or search",
                Toast.LENGTH_SHORT
            ).show()
            return false
        }

        openUrlInTab(browser, url)
        return true
    }

    private fun createRoundedPillDrawable(
        fillColor: Int,
        @Suppress("UNUSED_PARAMETER") strokeColor: Int,
        radiusDp: Float,
        @Suppress("UNUSED_PARAMETER") strokeWidthDp: Int = 0
    ): android.graphics.drawable.GradientDrawable = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * resources.displayMetrics.density
        setColor(fillColor)
    }

    private fun applyRoundedRipple(view: View, rippleColorBase: Int) {
        view.clipToOutline = true
        view.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        view.foreground = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(
                androidx.core.graphics.ColorUtils.setAlphaComponent(rippleColorBase, 34)
            ),
            null,
            null
        )
    }

    private fun refreshHomeShortcuts() {
        val preservedQuery = if (::homeScreen.isInitialized && homeScreen.visibility == View.VISIBLE) {
            homeSearchInput?.text?.toString().orEmpty()
        } else {
            ""
        }
        shortcutsContainer.removeAllViews()
        val isPrivateHome = ::browser.isInitialized && browser in privateTabs

        val primaryColor = themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_primary)
        val onSurfaceColor = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val onSurfaceVariant = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        val surfaceVariant = themedColor(com.google.android.material.R.attr.colorSurfaceVariant, R.color.zero_surface)
        val outlineColor = androidx.core.graphics.ColorUtils.setAlphaComponent(onSurfaceVariant, 38)
        val cardFill = androidx.core.graphics.ColorUtils.setAlphaComponent(surfaceVariant, 150)
        val accentFill = androidx.core.graphics.ColorUtils.setAlphaComponent(primaryColor, 26)

        if (!isBottomAddressBar()) {
            // Quick Search Pill (real input on homepage in Top toolbar mode)
            val searchPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(18.dp, 0, 14.dp, 0)
            background = createRoundedPillDrawable(cardFill, outlineColor, 26f)
        }
        val searchIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
        }
        searchPill.addView(
            searchIcon,
            LinearLayout.LayoutParams(18.dp, 18.dp).apply { marginEnd = 12.dp }
        )
        val noLearning = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val pillInput = EditText(this).apply {
            hint = if (isPrivateHome) "Search privately or enter URL" else "Search or enter website"
            setSingleLine(true)
            imeOptions = if (isPrivateHome) {
                EditorInfo.IME_ACTION_GO or noLearning
            } else {
                EditorInfo.IME_ACTION_GO
            }
            textSize = 14f
            setTextColor(onSurfaceColor)
            setHintTextColor(onSurfaceVariant)
            background = null
            setPadding(0, 0, 8.dp, 0)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                importantForAutofill = if (isPrivateHome) {
                    View.IMPORTANT_FOR_AUTOFILL_NO
                } else {
                    View.IMPORTANT_FOR_AUTOFILL_AUTO
                }
            }
            if (preservedQuery.isNotEmpty()) {
                setText(preservedQuery)
                setSelection(preservedQuery.length)
            }
            setOnFocusChangeListener { _, focused ->
                if (focused) {
                    prefetchConfiguredSearchEngineHost()
                }
            }
            setOnEditorActionListener { _, actionId, event ->
                val isSubmitAction = actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_SEND ||
                    actionId == EditorInfo.IME_ACTION_NEXT
                val isEnterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER ||
                    event?.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (isSubmitAction || isEnterKey) {
                    if (!isSubmitAction && event?.action != KeyEvent.ACTION_DOWN) {
                        return@setOnEditorActionListener true
                    }
                    val navigated = navigateWithInput(text.toString())
                    if (navigated) {
                        text.clear()
                        clearFocus()
                        hideKeyboardForView(this)
                        if (::browser.isInitialized && browser !in homeTabs) {
                            browser.requestFocus()
                            showCleanUrlInAddressBar(browser)
                        }
                    }
                    true
                } else {
                    false
                }
            }
        }
        homeSearchInput = pillInput
        attachDoubleTapDismiss(pillInput, isActive = { pillInput.hasFocus() }) {
            hideKeyboardForView(pillInput)
            pillInput.clearFocus()
            if (::rootContainer.isInitialized) {
                rootContainer.requestFocus()
            }
        }
        searchPill.setOnClickListener {
            pillInput.requestFocus()
            pillInput.post {
                val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                imm?.showSoftInput(pillInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
        searchPill.addView(
            pillInput,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        )
            shortcutsContainer.addView(
                searchPill,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 48.dp).apply {
                    bottomMargin = 14.dp
                }
            )
        } else {
            homeSearchInput = null
        }

        if (isPrivateHome) {
            val privateBadge = TextView(this).apply {
                text = "Autofill saving & history recording are disabled"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(primaryColor)
                setPadding(16.dp, 10.dp, 16.dp, 10.dp)
                background = createRoundedPillDrawable(
                    accentFill,
                    androidx.core.graphics.ColorUtils.setAlphaComponent(primaryColor, 50),
                    16f
                )
            }
            shortcutsContainer.addView(
                privateBadge,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = 6.dp
                }
            )
            return
        }

        // 3. Live Privacy Shield Stats Pill (tapping opens Protection Dashboard)
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val snapshot = PrivacyDashboardStats.readSnapshot(prefs)
        val shieldPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(14.dp, 10.dp, 14.dp, 10.dp)
            background = createRoundedPillDrawable(
                accentFill,
                androidx.core.graphics.ColorUtils.setAlphaComponent(primaryColor, 55),
                18f
            )
            applyRoundedRipple(this, primaryColor)
            isClickable = true
            isFocusable = true
            setOnClickListener { showPrivacyDashboard() }
        }
        val shieldIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_menu_shield)
            imageTintList = android.content.res.ColorStateList.valueOf(primaryColor)
        }
        shieldPill.addView(
            shieldIcon,
            LinearLayout.LayoutParams(16.dp, 16.dp).apply { marginEnd = 8.dp }
        )
        val shieldText = TextView(this).apply {
            text = if (snapshot.totalBlocked > 0L) {
                "Zero Shield · ${snapshot.totalBlocked} trackers & ads blocked"
            } else {
                "Zero Shield Active · Tap for Protection Dashboard"
            }
            textSize = 12f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(onSurfaceColor)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        shieldPill.addView(
            shieldText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        shortcutsContainer.addView(
            shieldPill,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = 26.dp
            }
        )

        // 4. Frequent Sites Grid
        val sites = linkedMapOf<String, BrowserHistoryEntry>()
        loadHistory().forEach { entry ->
            val uri = runCatching { android.net.Uri.parse(entry.url) }.getOrNull()
                ?: return@forEach
            val host = uri.host ?: return@forEach
            if (uri.scheme == "http" || uri.scheme == "https") {
                sites.putIfAbsent(host, entry)
            }
        }

        if (sites.isEmpty()) {
            val emptyHint = TextView(this).apply {
                text = "Your frequent sites will appear here"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(onSurfaceVariant)
                setPadding(0, 6.dp, 0, 0)
            }
            shortcutsContainer.addView(emptyHint)
            return
        }
        sites.keys.take(4).forEach(::prefetchDnsHost)

        val heading = TextView(this).apply {
            text = "FREQUENT SITES"
            textSize = 11f
            letterSpacing = 0.08f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(onSurfaceVariant)
            setPadding(0, 0, 0, 14.dp)
        }
        shortcutsContainer.addView(heading)

        val shownSites = sites.values.take(6)
        val grid = android.widget.GridLayout(this).apply {
            columnCount = 3
            rowCount = (shownSites.size + 2) / 3
            useDefaultMargins = false
        }

        val iconCircleFill = androidx.core.graphics.ColorUtils.setAlphaComponent(onSurfaceColor, 18)
        shownSites.forEach { entry ->
            val host = android.net.Uri.parse(entry.url).host.orEmpty()
            val iconFile = java.io.File(
                java.io.File(filesDir, "home-shortcut-favicons"),
                "${host.hashCode()}.png"
            )

            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(8.dp, 14.dp, 8.dp, 12.dp)
                background = createRoundedPillDrawable(cardFill, outlineColor, 16f)
                applyRoundedRipple(this, primaryColor)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    addressBar.setText(entry.url)
                    navigate()
                }
            }

            val iconHolder = FrameLayout(this).apply {
                background = createRoundedPillDrawable(iconCircleFill, 0, 12f, strokeWidthDp = 0)
            }
            val icon = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                val bitmap = if (iconFile.isFile) {
                    runCatching {
                        android.graphics.BitmapFactory.decodeFile(iconFile.absolutePath)
                    }.getOrNull()
                } else null

                if (bitmap != null) {
                    setImageBitmap(bitmap)
                } else {
                    setImageResource(android.R.drawable.ic_menu_view)
                    imageTintList = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
                }
            }
            iconHolder.addView(
                icon,
                FrameLayout.LayoutParams(26.dp, 26.dp).apply { gravity = Gravity.CENTER }
            )

            tile.addView(iconHolder, LinearLayout.LayoutParams(42.dp, 42.dp))

            val title = TextView(this).apply {
                text = entry.title.ifBlank { BrowserUrlResolver.formatDisplayHost(entry.url) }
                textSize = 11f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(onSurfaceColor)
                setPadding(0, 8.dp, 0, 0)
            }
            tile.addView(
                title,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            val params = android.widget.GridLayout.LayoutParams().apply {
                width = 0
                height = LinearLayout.LayoutParams.WRAP_CONTENT
                columnSpec = android.widget.GridLayout.spec(
                    android.widget.GridLayout.UNDEFINED, 1f
                )
                setMargins(5.dp, 0, 5.dp, 10.dp)
            }
            grid.addView(tile, params)
        }

        shortcutsContainer.addView(
            grid,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun cacheHomeShortcutFavicon(view: WebView) {
        if (view in privateTabs) return

        val url = view.getUrl().orEmpty()
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return
        val host = uri.host ?: return
        if (uri.scheme != "http" && uri.scheme != "https") return
        val bitmap = runCatching { view.getFavicon(48) }.getOrNull() ?: return
        val directory = java.io.File(filesDir, "home-shortcut-favicons")
        if (!directory.exists() && !directory.mkdirs()) return

        val target = java.io.File(directory, "${host.hashCode()}.png")
        runCatching {
            java.io.FileOutputStream(target).use { output ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
            }        }
    }


    private fun loadHistory(): MutableList<BrowserHistoryEntry> = synchronized(historyLock) {
        val array = runCatching {
            val raw = getSharedPreferences("zero_browser_history", MODE_PRIVATE)
                .getString("items", "[]")
            org.json.JSONArray(SecureStorage.decrypt(raw) ?: "[]")
        }.getOrNull() ?: return mutableListOf()

        val result = mutableListOf<BrowserHistoryEntry>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val url = item.optString("url").trim()
            val uri = runCatching { android.net.Uri.parse(url) }.getOrNull()
            if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) continue
            result.add(
                BrowserHistoryEntry(
                    url,
                    item.optString("title", uri.host.orEmpty()),
                    item.optLong("visitedAt", 0L)
                )
            )
        }
        result
    }

    private fun saveHistory(url: String, title: String) {
        if (clearSessionOnExit || isFinishing || isDestroyed) return
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) return
        val resolvedTitle = title.ifBlank { uri.host.orEmpty() }
        val visitedAt = System.currentTimeMillis()
        runPreviewIo {
            if (clearSessionOnExit || isDestroyed) return@runPreviewIo
            synchronized(historyLock) {
                val entries = loadHistory()
                entries.removeAll { it.url == url }
                entries.add(0, BrowserHistoryEntry(url, resolvedTitle, visitedAt))
                saveHistoryEntries(entries.take(500))
            }
        }
    }

    private fun saveHistoryEntries(entries: List<BrowserHistoryEntry>) = synchronized(historyLock) {
        val array = org.json.JSONArray()
        entries.take(500).forEach { entry ->
            array.put(
                org.json.JSONObject()
                    .put("url", entry.url)
                    .put("title", entry.title)
                    .put("visitedAt", entry.visitedAt)
            )
        }
        getSharedPreferences("zero_browser_history", MODE_PRIVATE)
            .edit().putString("items", SecureStorage.encrypt(array.toString())).apply()
    }

    private fun loadBookmarks(): MutableList<BrowserBookmark> {
        val array = runCatching {
            org.json.JSONArray(
                getSharedPreferences("zero_browser_bookmarks", MODE_PRIVATE)
                    .getString("items", "[]")
            )
        }.getOrNull() ?: return mutableListOf()
        val result = mutableListOf<BrowserBookmark>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val url = item.optString("url").trim()
            val uri = runCatching { android.net.Uri.parse(url) }.getOrNull()
            if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) continue
            result.add(BrowserBookmark(url, item.optString("title", uri.host.orEmpty()), item.optLong("createdAt", 0L)))
        }
        return result
    }

    private fun saveBookmarks(entries: List<BrowserBookmark>) {
        val array = org.json.JSONArray()
        entries.forEach { entry ->
            array.put(
                org.json.JSONObject()
                    .put("url", entry.url)
                    .put("title", entry.title)
                    .put("createdAt", entry.createdAt)
            )
        }
        getSharedPreferences("zero_browser_bookmarks", MODE_PRIVATE)
            .edit().putString("items", array.toString()).apply()
    }

    private fun showManagerList(
        title: String,
        subtitle: String,
        entries: List<Pair<String, String>>,
        emptyMessage: String,
        onSelect: (Int) -> Unit,
        onLongPress: (Int) -> Unit = {}
    ) {
        val dialog = android.app.Dialog(this)
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val onSurfaceVariant = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        val surfaceContainer = themedColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.zero_surface)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background))
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, systemBars.top, 0, systemBars.bottom)
            insets
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else false
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp, 12.dp, 16.dp, 12.dp)
            setBackgroundColor(surfaceContainer)
        }
        val back = createTransparentIconButton(
            iconRes = R.drawable.ic_arrow_back,
            tint = onSurface,
            contentDescriptionText = "Back"
        ) { dialog.dismiss() }
        header.addView(back, LinearLayout.LayoutParams(48.dp, 48.dp))
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14.dp, 0, 0, 0)
        }
        labels.addView(TextView(this).apply {
            text = title
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(onSurface)
        })
        labels.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(onSurfaceVariant)
            setPadding(0, 3.dp, 0, 0)
        })
        header.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)
        val scroll = android.widget.ScrollView(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 12.dp, 16.dp, 24.dp)
        }
        if (entries.isEmpty()) {
            list.addView(TextView(this).apply {
                text = emptyMessage
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(onSurfaceVariant)
                setPadding(18.dp, 36.dp, 18.dp, 36.dp)
            })
        } else {
            val defaultIconRes = when {
                title.contains("Bookmark", ignoreCase = true) -> R.drawable.ic_menu_bookmarks
                title.contains("Permission", ignoreCase = true) -> R.drawable.ic_settings_permissions
                title.contains("JavaScript", ignoreCase = true) -> R.drawable.ic_settings_javascript
                else -> R.drawable.ic_globe
            }
            entries.forEachIndexed { index, entry ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = 48.dp
                    setPadding(16.dp, 12.dp, 16.dp, 12.dp)
                    isClickable = true
                    isFocusable = true
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 16.dp.toFloat()
                        setColor(surfaceContainer)
                    }
                    setOnClickListener {
                        dialog.dismiss()
                        onSelect(index)
                    }
                    setOnLongClickListener {
                        dialog.dismiss()
                        onLongPress(index)
                        true
                    }
                }
                val icon = ImageView(this).apply {
                    setImageResource(defaultIconRes)
                    imageTintList = android.content.res.ColorStateList.valueOf(onSurface)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                row.addView(icon, LinearLayout.LayoutParams(24.dp, 24.dp).apply {
                    marginEnd = 14.dp
                })
                val rowLabels = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                }
                rowLabels.addView(TextView(this).apply {
                    text = entry.first
                    textSize = 15f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(onSurface)
                })
                rowLabels.addView(TextView(this).apply {
                    text = entry.second
                    textSize = 12f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(onSurfaceVariant)
                    setPadding(0, 4.dp, 0, 0)
                })
                row.addView(rowLabels, LinearLayout.LayoutParams(0, -2, 1f))
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 9.dp })
            }
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        dialog.setContentView(root)
        dialog.setCancelable(true)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout(-1, -1)
    }

    private fun addBookmark() {
        val url = if (browser in homeTabs) "" else browser.url.orEmpty()
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            Toast.makeText(this, "Open a website before bookmarking", Toast.LENGTH_SHORT).show()
            return
        }
        val titleInput = EditText(this).apply {
            setText(browser.title?.takeIf { it.isNotBlank() } ?: uri.host.orEmpty())
            setSingleLine(true)
            setSelection(text.length)
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Add bookmark")
            .setView(titleInput)
            .setPositiveButton("Save") { _, _ ->
                val title = titleInput.text.toString().trim().ifBlank { uri.host.orEmpty() }
                val bookmarks = loadBookmarks()
                bookmarks.removeAll { it.url == url }
                bookmarks.add(0, BrowserBookmark(url, title, System.currentTimeMillis()))
                saveBookmarks(bookmarks)
                Toast.makeText(this, "Bookmark saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showBookmarks() {
        val entries = loadBookmarks()
        showManagerList(
            "Bookmarks", "${entries.size} saved pages",
            entries.map { it.title to it.url },
            "No bookmarks yet. Open a page and choose Add bookmark.",
            onSelect = { index ->
                val item = entries.getOrNull(index) ?: return@showManagerList
                dismissSettingsIfOpen()
                openUrlInTab(browser, item.url)
                if (!addressBar.hasFocus()) showCleanUrlInAddressBar(browser, item.url)
            },
            onLongPress = { index ->
                val item = entries.getOrNull(index) ?: return@showManagerList
                com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                    .setTitle("Remove bookmark?")
                    .setMessage(item.title)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove") { _, _ ->
                        val updated = loadBookmarks().filterNot { it.url == item.url }
                        saveBookmarks(updated)
                        showBookmarks()
                    }
                    .show()
            }
        )
    }

    private var historySearchQuery: String = ""

    private fun showHistoryItemMenu(anchor: View, entry: BrowserHistoryEntry, onUpdated: () -> Unit) {
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(6.dp, 6.dp, 6.dp, 6.dp)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 18.dp.toFloat()
                setColor(themedColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.zero_surface))
            }
        }
        val popup = PopupWindow(menu, 240.dp, -2, true).apply {
            elevation = 12.dp.toFloat()
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            isOutsideTouchable = true
        }
        val items = listOf(
            Triple(R.drawable.ic_menu_new_tab, "Open in new tab") {
                if (createNewTab(isPrivate = false)) {
                    openUrlInTab(browser, entry.url)
                }
            },
            Triple(R.drawable.ic_menu_private_tab, "Open in private tab") {
                if (createNewTab(isPrivate = true)) {
                    openUrlInTab(browser, entry.url)
                }
            },
            Triple(R.drawable.ic_context_copy_link, "Copy link") {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Link", entry.url))
                Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
            },
            Triple(R.drawable.ic_download_share, "Share link") {
                val share = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, entry.url)
                }
                startActivity(android.content.Intent.createChooser(share, "Share link"))
            },
            Triple(R.drawable.ic_delete, "Delete") {
                val current = loadHistory()
                current.removeAll { it.url == entry.url }
                saveHistoryEntries(current)
                onUpdated()
            }
        )
        items.forEach { (iconRes, label, action) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = 48.dp
                setPadding(14.dp, 8.dp, 14.dp, 8.dp)
                isClickable = true
                isFocusable = true
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener {
                    popup.dismiss()
                    action()
                }
            }
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(onSurface)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(icon, LinearLayout.LayoutParams(24.dp, 24.dp).apply {
                marginEnd = 14.dp
            })
            val text = TextView(this).apply {
                this.text = label
                textSize = 14f
                setTextColor(onSurface)
            }
            row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            menu.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        popup.showAsDropDown(anchor, 0, 0)
    }

    private fun showClearHistoryOptionsDialog(onCleared: () -> Unit) {
        val timeRanges = arrayOf("Last hour", "Last 24 hours", "Last 7 days", "All time")
        val hours = arrayOf(1, 24, 168, 0)
        var selectedRangeIndex = 3 // All time by default
        val dataOptions = arrayOf("Browsing history", "Cookies and site data", "Cached files")
        val checkedData = booleanArrayOf(true, true, true)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp, 16.dp, 24.dp, 8.dp)
        }
        container.addView(TextView(this).apply {
            text = "Time range"
            textSize = 13f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent))
            setPadding(0, 0, 0, 8.dp)
        })
        val spinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                timeRanges
            )
            setSelection(selectedRangeIndex)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    selectedRangeIndex = pos
                }
                override fun onNothingSelected(p: android.widget.AdapterView<*>?) = Unit
            }
        }
        container.addView(spinner, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 16.dp })

        container.addView(TextView(this).apply {
            text = "Data types"
            textSize = 13f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent))
            setPadding(0, 0, 0, 8.dp)
        })
        dataOptions.forEachIndexed { i, label ->
            val cb = com.google.android.material.checkbox.MaterialCheckBox(this).apply {
                text = label
                isChecked = checkedData[i]
                setOnCheckedChangeListener { _, isChecked -> checkedData[i] = isChecked }
            }
            container.addView(cb)
        }

        com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Clear browsing data")
            .setView(container)
            .setPositiveButton("Clear data") { _, _ ->
                val h = hours[selectedRangeIndex]
                val cutoff = if (h > 0) System.currentTimeMillis() - (h * 3600000L) else 0L

                if (checkedData[0]) {
                    // History
                    val current = loadHistory()
                    val toKeep = if (cutoff > 0) current.filter { it.visitedAt < cutoff } else emptyList()
                    saveHistoryEntries(toKeep)
                }
                val types = java.util.EnumSet.noneOf(org.wpewebkit.wpeview.WebsiteDataType::class.java)
                if (checkedData[1]) types.add(org.wpewebkit.wpeview.WebsiteDataType.Cookies)
                if (checkedData[2]) {
                    types.add(org.wpewebkit.wpeview.WebsiteDataType.Cache)
                    clearAllTabPreviews()
                }
                if (types.isNotEmpty()) {
                    val app = application as ZeroBrowserApplication
                    val contexts = listOfNotNull(app.browserContext, privateBrowserContext)
                    contexts.forEach { ctx ->
                        ctx.clearWebsiteData(types, object : org.wpewebkit.wpeview.WPECallback<Boolean> {
                            override fun onResult(value: Boolean) = Unit
                        })
                    }
                }
                Toast.makeText(this, "Browsing data cleared", Toast.LENGTH_SHORT).show()
                onCleared()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showHistory() {
        val surface = themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background)
        val surfaceContainer = themedColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.zero_surface)
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val onSurfaceVariant = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        val outline = themedColor(com.google.android.material.R.attr.colorOutlineVariant, R.color.zero_hint)
        val primary = themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent)

        val dialog = android.app.Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, systemBars.top, 0, systemBars.bottom)
            insets
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else false
        }

        // Top App Bar
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp, 12.dp, 16.dp, 12.dp)
            setBackgroundColor(surfaceContainer)
        }
        val back = createTransparentIconButton(
            iconRes = R.drawable.ic_arrow_back,
            tint = onSurface,
            contentDescriptionText = "Back"
        ) { dialog.dismiss() }
        header.addView(back, LinearLayout.LayoutParams(48.dp, 48.dp))

        header.addView(TextView(this).apply {
            text = "History"
            textSize = 22f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(onSurface)
            setPadding(14.dp, 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))

        val clearHistoryBtn = createTransparentIconButton(
            iconRes = R.drawable.ic_delete,
            tint = onSurface,
            contentDescriptionText = "Clear browsing history"
        ) {
            showClearHistoryOptionsDialog {
                dialog.dismiss()
                showHistory()
            }
        }
        header.addView(clearHistoryBtn, LinearLayout.LayoutParams(48.dp, 48.dp))
        root.addView(header)

        // Search Bar row
        val searchCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12.dp, 2.dp, 12.dp, 2.dp)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 22.dp.toFloat()
                setColor(surfaceContainer)
            }
        }
        val searchIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
        }
        searchCard.addView(searchIcon, LinearLayout.LayoutParams(20.dp, 20.dp).apply { marginEnd = 8.dp })
        val searchInput = EditText(this).apply {
            hint = "Search history"
            setHintTextColor(onSurfaceVariant)
            setTextColor(onSurface)
            textSize = 14f
            background = null
            setSingleLine(true)
            setText(historySearchQuery)
        }
        searchCard.addView(searchInput, LinearLayout.LayoutParams(0, -2, 1f))
        val clearSearchBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
            setPadding(4.dp, 4.dp, 4.dp, 4.dp)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                searchInput.setText("")
                historySearchQuery = ""
            }
        }
        searchCard.addView(clearSearchBtn, LinearLayout.LayoutParams(28.dp, 28.dp))
        root.addView(searchCard, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(16.dp, 10.dp, 16.dp, 8.dp)
        })

        val content = android.widget.ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 4.dp, 16.dp, 24.dp)
        }
        content.addView(list)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        fun renderHistoryList() {
            list.removeAllViews()
            val allEntries = loadHistory()
            val filtered = if (historySearchQuery.isBlank()) allEntries else {
                allEntries.filter {
                    it.title.contains(historySearchQuery, ignoreCase = true) ||
                        it.url.contains(historySearchQuery, ignoreCase = true)
                }
            }

            if (filtered.isEmpty()) {
                val empty = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(24.dp, 56.dp, 24.dp, 56.dp)
                }
                empty.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_history_empty)
                    imageTintList = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
                }, LinearLayout.LayoutParams(64.dp, 64.dp))
                empty.addView(TextView(this).apply {
                    text = if (historySearchQuery.isNotBlank()) "No matching history" else "Your browsing history is empty"
                    textSize = 17f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(onSurface)
                    gravity = Gravity.CENTER
                    setPadding(0, 16.dp, 0, 4.dp)
                })
                empty.addView(TextView(this).apply {
                    text = "Websites you visit will appear here."
                    textSize = 13f
                    setTextColor(onSurfaceVariant)
                    gravity = Gravity.CENTER
                })
                list.addView(empty)
                return
            }

            val cal = java.util.Calendar.getInstance()
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
            cal.set(java.util.Calendar.MINUTE, 0)
            cal.set(java.util.Calendar.SECOND, 0)
            cal.set(java.util.Calendar.MILLISECOND, 0)
            val startOfToday = cal.timeInMillis
            val startOfYesterday = startOfToday - 86400000L

            val todayItems = mutableListOf<BrowserHistoryEntry>()
            val yesterdayItems = mutableListOf<BrowserHistoryEntry>()
            val earlierItems = mutableListOf<BrowserHistoryEntry>()

            filtered.forEach { entry ->
                when {
                    entry.visitedAt >= startOfToday -> todayItems.add(entry)
                    entry.visitedAt >= startOfYesterday -> yesterdayItems.add(entry)
                    else -> earlierItems.add(entry)
                }
            }

            fun addSectionHeader(sectionTitle: String) {
                val headerView = TextView(this).apply {
                    text = sectionTitle.uppercase()
                    textSize = 12f
                    letterSpacing = 0.08f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(primary)
                    setPadding(4.dp, 16.dp, 4.dp, 8.dp)
                }
                list.addView(headerView)
            }

            val timeFormat = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
            val dateFormat = java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault())

            fun renderEntryRow(entry: BrowserHistoryEntry, isEarlier: Boolean) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = 56.dp
                    setPadding(14.dp, 10.dp, 8.dp, 10.dp)
                    isClickable = true
                    isFocusable = true
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 16.dp.toFloat()
                        setColor(surfaceContainer)
                    }
                    setOnClickListener {
                        dialog.dismiss()
                        dismissSettingsIfOpen()
                        openUrlInTab(browser, entry.url)
                        if (!addressBar.hasFocus()) showCleanUrlInAddressBar(browser, entry.url)
                    }
                }
                val favicon = ImageView(this).apply {
                    setImageResource(R.drawable.ic_globe)
                    imageTintList = android.content.res.ColorStateList.valueOf(onSurface)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                row.addView(favicon, LinearLayout.LayoutParams(24.dp, 24.dp).apply {
                    marginEnd = 12.dp
                })
                val infoCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                }
                infoCol.addView(TextView(this).apply {
                    text = entry.title
                    textSize = 15f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(onSurface)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                val timeStr = if (isEarlier) {
                    "${dateFormat.format(java.util.Date(entry.visitedAt))} · "
                } else if (entry.visitedAt > 0) {
                    "${timeFormat.format(java.util.Date(entry.visitedAt))} · "
                } else ""
                infoCol.addView(TextView(this).apply {
                    text = timeStr + entry.url
                    textSize = 12f
                    setTextColor(onSurfaceVariant)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, 2.dp, 0, 0)
                })
                row.addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f))

                val deleteBtn = com.google.android.material.button.MaterialButton(
                    this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = ""
                    setIconResource(R.drawable.ic_close)
                    iconTint = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
                    iconSize = 18.dp
                    minWidth = 48.dp
                    minimumWidth = 48.dp
                    minHeight = 48.dp
                    minimumHeight = 48.dp
                    insetTop = 0
                    insetBottom = 0
                    setPadding(0, 0, 0, 0)
                    cornerRadius = 24.dp
                    strokeColor = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
                    backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
                    contentDescription = "Remove entry"
                    setOnClickListener {
                        val current = loadHistory()
                        val removedIndex = current.indexOfFirst { it.url == entry.url }
                        if (removedIndex >= 0) {
                            val removed = current.removeAt(removedIndex)
                            saveHistoryEntries(current)
                            renderHistoryList()
                            com.google.android.material.snackbar.Snackbar.make(
                                root,
                                "History entry removed",
                                com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                            ).setAction("Undo") {
                                val restored = loadHistory()
                                restored.add(removedIndex.coerceAtMost(restored.size), removed)
                                saveHistoryEntries(restored)
                                renderHistoryList()
                            }.show()
                        }
                    }
                }
                row.addView(deleteBtn, LinearLayout.LayoutParams(48.dp, 48.dp))

                val moreBtn = com.google.android.material.button.MaterialButton(
                    this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = ""
                    setIconResource(R.drawable.ic_more_vert)
                    iconTint = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
                    iconSize = 18.dp
                    minWidth = 48.dp
                    minimumWidth = 48.dp
                    minHeight = 48.dp
                    minimumHeight = 48.dp
                    insetTop = 0
                    insetBottom = 0
                    setPadding(0, 0, 0, 0)
                    cornerRadius = 24.dp
                    strokeColor = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
                    backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
                    contentDescription = "More actions"
                    setOnClickListener {
                        showHistoryItemMenu(this, entry) {
                            renderHistoryList()
                        }
                    }
                }
                row.addView(moreBtn, LinearLayout.LayoutParams(48.dp, 48.dp))

                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = 8.dp
                })
            }

            if (todayItems.isNotEmpty()) {
                addSectionHeader("Today")
                todayItems.forEach { renderEntryRow(it, false) }
            }
            if (yesterdayItems.isNotEmpty()) {
                addSectionHeader("Yesterday")
                yesterdayItems.forEach { renderEntryRow(it, false) }
            }
            if (earlierItems.isNotEmpty()) {
                addSectionHeader("Earlier")
                earlierItems.forEach { renderEntryRow(it, true) }
            }
        }

        searchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                historySearchQuery = s?.toString().orEmpty()
                renderHistoryList()
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })

        renderHistoryList()
        dialog.setContentView(root)
        dialog.setCancelable(true)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout(-1, -1)
    }

    private fun showCookieControls() {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val keys = arrayOf("no_third_party", "always", "never")
        val labels = arrayOf("Block third-party cookies", "Allow all cookies", "Block all cookies")
        val selected = keys.indexOf(prefs.getString("cookie_policy", "no_third_party")).coerceAtLeast(0)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Cookie controls")
            .setSingleChoiceItems(labels, selected) { dialog, index ->
                prefs.edit().putString("cookie_policy", keys[index]).apply()
                val app = application as ZeroBrowserApplication
                app.applyCookiePolicy(app.browserContext)
                privateBrowserContext?.let(app::applyCookiePolicy)
                dialog.dismiss()
                Toast.makeText(this, labels[index], Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showPrivacyDashboard() {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        PrivacyDashboardStats.flushPending(prefs)
        val context = (application as ZeroBrowserApplication).browserContext
        val fetchThirdPartySummary: ((String) -> Unit) -> Unit = { callback ->
            if (!context.isTrackingPreventionEnabled()) {
                callback("WebKit Tracking Prevention: off")
            } else {
                context.getTrackingPreventionSummary(
                    object : org.wpewebkit.wpeview.WPECallback<List<org.wpewebkit.wpeview.TrackingPrevention.ThirdParty>> {
                        override fun onResult(value: List<org.wpewebkit.wpeview.TrackingPrevention.ThirdParty>) {
                            callback("${value.size} third-party domains observed by WebKit")
                        }
                    }
                )
            }
        }
        fetchThirdPartySummary { thirdPartySummary ->
            if (!isFinishing && !isDestroyed) {
                PrivacyDashboardDialog.show(
                    context = themedContext(),
                    prefs = prefs,
                    thirdPartySummaryText = thirdPartySummary,
                    onShieldToggled = { enabled ->
                        prefs.edit().putBoolean("adblock_enabled", enabled).apply()
                        applyAdblockPolicyToAllTabs()
                    },
                    onResetCompleted = { },
                    onRefreshThirdPartySummary = fetchThirdPartySummary
                )
            }
        }
    }

    private fun showTrackingPreventionSummary() {
        val context = (application as ZeroBrowserApplication).browserContext
        if (!context.isTrackingPreventionEnabled()) {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                .setTitle("Tracker summary")
                .setMessage("Tracking Prevention is turned off. Turn it on to let WebKit record third-party domains it encounters.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        context.getTrackingPreventionSummary(
            object : org.wpewebkit.wpeview.WPECallback<List<org.wpewebkit.wpeview.TrackingPrevention.ThirdParty>> {
                override fun onResult(value: List<org.wpewebkit.wpeview.TrackingPrevention.ThirdParty>) {
                    if (isFinishing || isDestroyed) return
                    val message = if (value.isEmpty()) {
                        "No third-party domains have been recorded yet."
                    } else {
                        "WebKit-observed third-party domains. Not every domain listed is necessarily a tracker.\n\n" +
                            value.take(100).joinToString("\n\n") { tracker ->
                                tracker.getDomain() + "\nSeen on: " +
                                    tracker.getFirstParties().joinToString(", ") { it.getDomain() }
                            }
                    }
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                        .setTitle("Third-party activity · ${value.size}")
                        .setMessage(message)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        )
    }

    private fun showWebsitePermissionManager() {
        val prefs = getSharedPreferences("zero_website_permissions", MODE_PRIVATE)
        val saved = prefs.all.entries
            .filter { it.key.startsWith("location:") || it.key.startsWith("notifications:") }
            .sortedBy { it.key }
        val entries = saved.map { entry ->
            val type = if (entry.key.startsWith("location:")) "Location" else "Notifications"
            val origin = entry.key.substringAfter(':')
            "$origin · $type" to if (entry.value == true) "Allowed" else "Blocked"
        }
        showManagerList(
            "Website permissions", "${saved.size} saved decisions",
            entries + ("Clear all saved decisions" to "Reset every site to Ask"),
            "No website permissions have been saved.",
            onSelect = { index ->
                if (index == saved.size) {
                    prefs.edit().clear().apply()
                    (application as ZeroBrowserApplication).refreshNotificationPermissions()
                    showWebsitePermissionManager()
                    return@showManagerList
                }
                val entry = saved.getOrNull(index) ?: return@showManagerList
                val key = entry.key
                val origin = key.substringAfter(':')
                val notification = key.startsWith("notifications:")
                val current = entry.value as? Boolean
                val options = arrayOf("Ask every time", "Allow", "Block")
                val checked = when (current) { true -> 1; false -> 2; else -> 0 }
                com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                    .setTitle(origin + if (notification) " · Notifications" else " · Location")
                    .setSingleChoiceItems(options, checked) { choiceDialog, which ->
                        if (which == 0) {
                            prefs.edit().remove(key).apply()
                            if (notification) (application as ZeroBrowserApplication).refreshNotificationPermissions()
                        } else if (notification) {
                            setWebsiteNotificationPermission(origin, which == 1)
                        } else {
                            setWebsiteLocationPermission(origin, which == 1)
                        }
                        choiceDialog.dismiss()
                        showWebsitePermissionManager()
                    }
                    .setNegativeButton("Close", null)
                    .show()
            },
            onLongPress = { index ->
                if (index >= saved.size) return@showManagerList
                val entry = saved[index]
                prefs.edit().remove(entry.key).apply()
                if (entry.key.startsWith("notifications:")) {
                    (application as ZeroBrowserApplication).refreshNotificationPermissions()
                }
                showWebsitePermissionManager()
            }
        )
    }

    private fun showClearBrowsingDataDialog() {
        val labels = arrayOf(
            "Browsing history",
            "Cookies",
            "Cached files",
            "Website storage",
            "Tracking prevention records",
            "Website icons",
            "Download history",
            "Site permissions & JS rules",
            "HSTS security cache"
        )
        val checked = booleanArrayOf(true, true, true, true, true, false, false, false, false)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
            .setTitle("Clear browsing data")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear selected") { _, _ ->
                if (checked.none { it }) {
                    Toast.makeText(this, "Select at least one data type", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (checked[0]) {
                    getSharedPreferences("zero_browser_history", MODE_PRIVATE).edit().clear().apply()
                    persistRecentlyClosed(emptyList())
                    refreshHomeShortcuts()
                }
                val app = application as ZeroBrowserApplication
                val contexts = listOfNotNull(app.browserContext, privateBrowserContext)
                val types = java.util.EnumSet.noneOf(WebsiteDataType::class.java)
                if (checked[1]) types.add(WebsiteDataType.Cookies)
                if (checked[2]) {
                    types.add(WebsiteDataType.Cache)
                    clearAllTabPreviews()
                }
                if (checked[3]) {
                    types.addAll(
                        java.util.EnumSet.of(
                            WebsiteDataType.LocalStorage,
                            WebsiteDataType.SessionStorage,
                            WebsiteDataType.IndexedDB,
                            WebsiteDataType.CacheStorage,
                            WebsiteDataType.ServiceWorkers,
                            WebsiteDataType.FileSystem
                        )
                    )
                }
                if (checked[4]) {
                    runCatching {
                        val context = app.browserContext
                        val wasEnabled = context.isTrackingPreventionEnabled()
                        if (!wasEnabled) context.setTrackingPreventionEnabled(true)
                        context.clearTrackingPreventionData(
                            object : org.wpewebkit.wpeview.WPECallback<Boolean> {
                                override fun onResult(value: Boolean) {
                                    if (!wasEnabled && !context.isEphemeralSession()) {
                                        context.setTrackingPreventionEnabled(false)
                                    }
                                }
                            }
                        )
                    }
                }
                if (checked[5]) {
                    contexts.forEach { runCatching { it.clearFavicons() } }
                    java.io.File(filesDir, "home-shortcut-favicons").deleteRecursively()
                    refreshHomeShortcuts()
                }
                if (checked[6]) {
                    downloadItems.clear()
                    getSharedPreferences("zero_download_history", MODE_PRIVATE).edit().clear().apply()
                    renderDownloadManager()
                }
                if (checked[7]) {
                    getSharedPreferences("zero_website_permissions", MODE_PRIVATE).edit().clear().apply()
                    getSharedPreferences("zero_javascript_rules", MODE_PRIVATE).edit().clear().apply()
                    getSharedPreferences(SiteShieldPolicy.PREFS_NAME, MODE_PRIVATE).edit().clear().apply()
                    (application as ZeroBrowserApplication).refreshNotificationPermissions()
                }
                if (checked[8]) {
                    types.add(WebsiteDataType.HSTS)
                }

                if (types.isEmpty()) {
                    Toast.makeText(this, "Selected browsing data cleared", Toast.LENGTH_SHORT).show()
                } else {
                    var completed = 0
                    var allSucceeded = true
                    contexts.forEach { context ->
                        context.clearWebsiteData(
                            types,
                            object : org.wpewebkit.wpeview.WPECallback<Boolean> {
                                override fun onResult(value: Boolean) {
                                    completed++
                                    allSucceeded = allSucceeded && value
                                    if (completed == contexts.size) {
                                        Toast.makeText(
                                            this@MainActivity,
                                            if (allSucceeded) "Selected browsing data cleared" else "Some browsing data could not be cleared",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            }
                        )
                    }
                }
            }
            .show()
    }

    private fun updateAddressBarInputPrivacy() {
        if (!::addressBar.isInitialized || !::browser.isInitialized) return
        val isPrivate = browser in privateTabs
        val noLearning = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        addressBar.imeOptions = if (isPrivate) {
            addressBar.imeOptions or noLearning
        } else {
            addressBar.imeOptions and noLearning.inv()
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            addressBar.importantForAutofill = if (isPrivate) {
                View.IMPORTANT_FOR_AUTOFILL_NO
            } else {
                View.IMPORTANT_FOR_AUTOFILL_AUTO
            }
        }
        if (addressBar.hasFocus()) {
            val inputMethodManager =
                getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            inputMethodManager?.restartInput(addressBar)
        }
    }

    private fun applyJavaScriptSetting(view: WebView, url: String?) {
        val globalEnabled = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getBoolean("javascript_enabled", true)
        val host = runCatching { android.net.Uri.parse(url.orEmpty()).host?.lowercase() }.getOrNull()
        val siteAllowed = if (host.isNullOrBlank()) {
            true
        } else {
            val siteRules = getSharedPreferences("zero_javascript_rules", MODE_PRIVATE)
            if (siteRules.contains(host)) siteRules.getBoolean(host, true) else true
        }
        // The global switch is a master kill switch; per-site allows never override it.
        view.settings.setJavaScriptEnabled(globalEnabled && siteAllowed)
    }

    private fun applyJavaScriptSettingToAllTabs() {
        tabs.toList().forEach { tab ->
            runCatching { applyJavaScriptSetting(tab, tab.url) }
        }
    }

    private fun showJavaScriptControls() {
        val prefs = getSharedPreferences("zero_javascript_rules", MODE_PRIVATE)
        val rules = prefs.all.entries
            .filter { it.value is Boolean }
            .sortedBy { it.key }
        val entries = rules.map { it.key to if (it.value == true) "JavaScript allowed" else "JavaScript blocked" } +
            ("Add website rule" to "Set a per-site JavaScript preference")
        showManagerList(
            "Website JavaScript rules", "${rules.size} saved site rules",
            entries,
            "No site-specific rules. The global JavaScript setting is used.",
            onSelect = { index ->
                if (index == rules.size) {
                    val input = EditText(this).apply {
                        hint = "example.com"
                        setSingleLine(true)
                    }
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                        .setTitle("Add website rule")
                        .setMessage("Enter a hostname without a path.")
                        .setView(input)
                        .setPositiveButton("Allow") { _, _ ->
                            val host = input.text.toString().trim().lowercase()
                                .removePrefix("https://").removePrefix("http://").substringBefore('/')
                            if (host.matches(Regex("[a-z0-9.-]+")) && !host.startsWith(".") && !host.endsWith(".")) {
                                prefs.edit().putBoolean(host, true).apply()
                                applyJavaScriptSettingToAllTabs()
                                showJavaScriptControls()
                            } else Toast.makeText(this, "Enter a valid hostname", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Block") { _, _ ->
                            val host = input.text.toString().trim().lowercase()
                                .removePrefix("https://").removePrefix("http://").substringBefore('/')
                            if (host.matches(Regex("[a-z0-9.-]+")) && !host.startsWith(".") && !host.endsWith(".")) {
                                prefs.edit().putBoolean(host, false).apply()
                                applyJavaScriptSettingToAllTabs()
                                showJavaScriptControls()
                            } else Toast.makeText(this, "Enter a valid hostname", Toast.LENGTH_SHORT).show()
                        }
                        .setNeutralButton("Cancel", null)
                        .show()
                    return@showManagerList
                }
                val rule = rules.getOrNull(index) ?: return@showManagerList
                val options = arrayOf("Use global default", "Allow JavaScript", "Block JavaScript")
                val current = when (rule.value as? Boolean) { true -> 1; false -> 2; null -> 0 }
                com.google.android.material.dialog.MaterialAlertDialogBuilder(themedContext())
                    .setTitle(rule.key)
                    .setSingleChoiceItems(options, current) { choiceDialog, which ->
                        if (which == 0) prefs.edit().remove(rule.key).apply()
                        else prefs.edit().putBoolean(rule.key, which == 1).apply()
                        applyJavaScriptSettingToAllTabs()
                        choiceDialog.dismiss()
                        showJavaScriptControls()
                    }
                    .setNegativeButton("Close", null)
                    .show()
            },
            onLongPress = { index ->
                if (index < rules.size) {
                    prefs.edit().remove(rules[index].key).apply()
                    applyJavaScriptSettingToAllTabs()
                    showJavaScriptControls()
                }
            }
        )
    }


    private fun showFindInPage() {
        if (browser !in tabs || browser in homeTabs) {
            Toast.makeText(this, "Open a webpage to search its text", Toast.LENGTH_SHORT).show()
            return
        }
        findDialog?.dismiss()
        val target = browser
        val dialog = android.app.Dialog(this)
        val surface = themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background)
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val onVariant = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18.dp, 16.dp, 18.dp, 18.dp)
            setBackgroundColor(surface)
        }
        root.addView(TextView(this).apply {
            text = "Find in page"
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(onSurface)
            setPadding(2.dp, 0, 0, 12.dp)
        })
        val input = EditText(this).apply {
            hint = "Search text"
            setSingleLine(true)
            textSize = 16f
            setTextColor(onSurface)
            setHintTextColor(onVariant)
            imeOptions = EditorInfo.IME_ACTION_SEARCH or
                if (target in privateTabs) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0
        }
        root.addView(input, LinearLayout.LayoutParams(-1, 52.dp))
        val options = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val caseSwitch = androidx.appcompat.widget.SwitchCompat(this).apply {
            text = "Match case"
            setTextColor(onVariant)
            textSize = 13f
        }
        options.addView(caseSwitch, LinearLayout.LayoutParams(0, 48.dp, 1f))
        val count = TextView(this).apply {
            text = "Enter text to search"
            textSize = 12f
            setTextColor(onVariant)
            gravity = Gravity.CENTER_VERTICAL
        }
        options.addView(count)
        root.addView(options)
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val previous = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "Previous"
            isAllCaps = false
            isEnabled = false
            setOnClickListener { if (input.text.isNotBlank()) target.findNext(false) }
        }
        val next = com.google.android.material.button.MaterialButton(this).apply {
            text = "Next"
            isAllCaps = false
            isEnabled = false
            setOnClickListener { if (input.text.isNotBlank()) target.findNext(true) }
        }
        val close = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.borderlessButtonStyle
        ).apply {
            text = "Done"
            isAllCaps = false
            setOnClickListener { dialog.dismiss() }
        }
        buttons.addView(previous)
        buttons.addView(next, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 6.dp })
        buttons.addView(close, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 6.dp })
        root.addView(buttons)

        fun search() {
            val query = input.text?.toString().orEmpty()
            val active = query.isNotBlank() && target in tabs && findDialog === dialog
            previous.isEnabled = active
            next.isEnabled = active
            if (!active) {
                target.clearMatches()
                count.text = "Enter text to search"
                return
            }
            val flags = if (caseSwitch.isChecked) {
                org.wpewebkit.wpeview.WebPage.FIND_CASE_SENSITIVE
            } else {
                0
            }
            target.findAllAsync(
                query,
                flags,
                object : org.wpewebkit.wpeview.WebPage.FindListener {
                    override fun onFindResultReceived(
                        activeMatchOrdinal: Int,
                        numberOfMatches: Int,
                        hasMoreMatches: Boolean
                    ) {
                        if (findDialog !== dialog || !dialog.isShowing) return
                        count.text = when {
                            numberOfMatches == 0 -> "No matches"
                            hasMoreMatches -> "$numberOfMatches+ matches"
                            else -> "$numberOfMatches matches"
                        }
                    }
                }
            )
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = search()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        caseSwitch.setOnCheckedChangeListener { _, _ -> search() }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                if (input.text.isNotBlank()) target.findNext(true)
                true
            } else {
                false
            }
        }
        dialog.setContentView(root)
        dialog.setCancelable(true)
        dialog.setOnDismissListener {
            target.clearMatches()
            if (findDialog === dialog) {
                findDialog = null
                findTarget = null
            }
        }
        findDialog = dialog
        findTarget = target
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout(-1, -2)
        input.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    private fun showBrowserMenu() {
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(6.dp, 6.dp, 6.dp, 6.dp)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 20.dp.toFloat()
                setColor(themedColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.zero_surface))
            }
        }
        val popup = PopupWindow(menu, 270.dp, -2, true).apply {
            elevation = 12.dp.toFloat()
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            isOutsideTouchable = true
        }
        val actions: List<Triple<Int, String, () -> Unit>> = listOf(
            Triple(R.drawable.ic_menu_new_tab, "New tab") { createNewTab(isPrivate = false) },
            Triple(R.drawable.ic_menu_bookmarks, "Bookmarks") { showBookmarks() },
            Triple(R.drawable.ic_menu_history, "History") { showHistory() },
            Triple(R.drawable.ic_menu_history, "Recently closed tabs") { showRecentlyClosed() },
            Triple(R.drawable.ic_menu_find, "Find in page") { showFindInPage() },
            Triple(R.drawable.ic_menu_downloads, "Downloads") { showDownloadManager() },
            Triple(R.drawable.ic_settings_zoom, "Page zoom") { showPageZoom() },
            Triple(R.drawable.ic_menu_shield, "Protection dashboard") { showPrivacyDashboard() },
            Triple(R.drawable.ic_context_copy_link, "Copy address") {
                val url = if (browser in homeTabs) "" else browser.url.orEmpty()
                if (url.isNotBlank() && url != "about:blank") {
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Page address", url))
                    Toast.makeText(this, "Address copied", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Open a website to copy its address", Toast.LENGTH_SHORT).show()
                }
            },
            Triple(R.drawable.ic_download_share, "Share page") {
                val url = if (browser in homeTabs) "" else browser.url.orEmpty()
                if (url.isNotBlank() && url != "about:blank") {
                    val share = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_TEXT, url)
                    }
                    startActivity(android.content.Intent.createChooser(share, "Share page"))
                } else {
                    Toast.makeText(this, "Open a website to share", Toast.LENGTH_SHORT).show()
                }
            },
            Triple(R.drawable.ic_menu_settings, "Settings") { showSettings() },
            Triple(R.drawable.ic_menu_close, "Exit browser") { exitBrowser() }
        )
        actions.forEach { (iconRes, label, action) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = 48.dp
                setPadding(14.dp, 8.dp, 14.dp, 8.dp)
                isClickable = true
                isFocusable = true
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener {
                    popup.dismiss()
                    action()
                }
            }
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(onSurface)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(icon, LinearLayout.LayoutParams(24.dp, 24.dp).apply {
                marginEnd = 14.dp
            })
            val text = TextView(this).apply {
                this.text = label
                textSize = 15f
                setTextColor(onSurface)
            }
            row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            menu.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        popup.showAtLocation(pageContainer, Gravity.BOTTOM or Gravity.END, 12.dp, 76.dp)
    }

    private fun showHome() {
        val wasOnWebPage = ::browser.isInitialized && browser !in homeTabs
        updateAddressBarInputPrivacy()
        fullscreenView?.exitFullscreen()
        homeSearchInput?.text?.clear()
        refreshHomeShortcuts()
        homeTabs.add(browser)
        offlineErrorByTab.remove(browser)
        syncOfflineErrorOverlay()
        userStoppedTabs.add(browser)
        tabScrollPositions.remove(browser)
        removeTabPreview(browser)
        browser.stopLoading()
        loadingTabs.remove(browser)
        browser.evaluateJavascript(
            "(() => { document.querySelectorAll('video,audio').forEach(m => { try { m.pause(); } catch (_) {} }); })()",
            null
        )
        audioPlayingTabs.remove(browser)
        bottomNavRevealed = false
        setToolbarCompact(false)
        browser.visibility = View.GONE
        homeScreen.visibility = View.VISIBLE
        setTopToolbarVisible(visible = isBottomAddressBar(), animate = !isBottomAddressBar() && wasOnWebPage)
        pageMenuButton.visibility = View.GONE
        reloadButton.visibility = View.GONE
        addressBar.hint = if (browser in privateTabs) "Search privately or enter URL" else "Search or enter website"
        updateLoadingUi()
        addressBar.text.clear()
        clearAddressBarFocus()
        hideAddressBarKeyboard()
        updateSecurityIndicator(browser, "")
        updateNavigationButtons()
        syncBottomChromeStyle(animate = false)
        updateKeepScreenOn()
    }

    private fun handleBackNavigation() {
        fullscreenView?.let {
            it.exitFullscreen()
            return
        }

        if (findDialog?.isShowing == true) {
            findDialog?.dismiss()
            return
        }

        if (::browser.isInitialized && browser !in homeTabs && browser.visibility == View.VISIBLE) {
            if (browser.canGoBack()) {
                browser.goBack()
            } else if (browser in popupTabs) {
                closePopupWindow(browser)
            } else {
                showHome()
            }
        } else {
            exitBrowser()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_FORWARD &&
            ::browser.isInitialized &&
            browser !in homeTabs &&
            browser.visibility == View.VISIBLE &&
            browser.canGoForward()
        ) {
            browser.goForward()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun exitBrowser() {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val clearHistoryOnExit = prefs.getBoolean("clear_history_on_exit", false)
        if (clearHistoryOnExit) {
            clearSessionOnExit = true
            getSharedPreferences("zero_browser_history", MODE_PRIVATE)
                .edit().clear().apply()
            persistRecentlyClosed(emptyList())
            getSharedPreferences("zero_browser_session", MODE_PRIVATE)
                .edit().clear().apply()
            java.io.File(filesDir, "home-shortcut-favicons").deleteRecursively()
        }

        if (prefs.getBoolean("clear_download_list_on_exit", false)) {
            downloadItems.clear()
            getSharedPreferences("zero_download_history", MODE_PRIVATE)
                .edit().clear().apply()
        } else {
            saveDownloadHistory()
        }

        val dataTypes = mutableSetOf<org.wpewebkit.wpeview.WebsiteDataType>()
        if (prefs.getBoolean("clear_site_data_on_exit", false)) {
            dataTypes.addAll(
                setOf(
                    org.wpewebkit.wpeview.WebsiteDataType.Cookies,
                    org.wpewebkit.wpeview.WebsiteDataType.LocalStorage,
                    org.wpewebkit.wpeview.WebsiteDataType.SessionStorage,
                    org.wpewebkit.wpeview.WebsiteDataType.IndexedDB,
                    org.wpewebkit.wpeview.WebsiteDataType.CacheStorage,
                    org.wpewebkit.wpeview.WebsiteDataType.ServiceWorkers,
                    org.wpewebkit.wpeview.WebsiteDataType.FileSystem
                )
            )
        }
        if (prefs.getBoolean("clear_cache_on_exit", false)) {
            dataTypes.add(org.wpewebkit.wpeview.WebsiteDataType.Cache)
            clearAllTabPreviews()
        }

        val clearTrackingRecords = prefs.getBoolean("clear_tracking_records_on_exit", false)
        if (dataTypes.isEmpty() && !clearTrackingRecords && !clearHistoryOnExit) {
            finish()
            return
        }

        // Stop every page before clearing storage so an open document cannot repopulate it.
        if (!clearHistoryOnExit) saveBrowserSession()
        clearSessionOnExit = true
        tabs.toList().forEach { tab ->
            runCatching { cleanupUploadsForTab(tab) }
            runCatching { tab.stopLoading() }
            runCatching { tab.destroy() }
            runCatching { cleanupFilterForTab(tab) }
        }
        tabs.clear()
        sslFailedTabs.clear()
        loadingTabs.clear()
        terminatedTabs.clear()
        userStoppedTabs.clear()
        privateTabs.clear()
        homeTabs.clear()
        audioPlayingTabs.clear()
        activeTabIndex = 0

        val contexts = listOfNotNull(
            (application as ZeroBrowserApplication).browserContext,
            privateBrowserContext
        ).distinct()
        if (contexts.isEmpty()) {
            finish()
            return
        }
        if (clearHistoryOnExit) {
            contexts.forEach { context -> runCatching { context.clearFavicons() } }
        }

        var remaining = contexts.size *
            ((if (dataTypes.isNotEmpty()) 1 else 0) + (if (clearTrackingRecords) 1 else 0))
        if (remaining == 0) {
            finish()
            return
        }
        val onCleanupFinished = {
            remaining--
            if (remaining == 0 && !isFinishing) finish()
        }
        contexts.forEach { context ->
            if (dataTypes.isNotEmpty()) {
                context.clearWebsiteData(dataTypes) { onCleanupFinished() }
            }
            if (clearTrackingRecords) {
                // WebKit only clears persistent ITP records while Tracking Prevention is enabled.
                // Temporarily enable it for cleanup, then restore the user's previous setting.
                val wasTrackingPreventionEnabled = context.isTrackingPreventionEnabled()
                val temporarilyEnabled = !wasTrackingPreventionEnabled &&
                    !context.isEphemeralSession()
                if (temporarilyEnabled) {
                    context.setTrackingPreventionEnabled(true)
                }
                context.clearTrackingPreventionData {
                    if (temporarilyEnabled) {
                        runCatching { context.setTrackingPreventionEnabled(false) }
                    }
                    onCleanupFinished()
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWebsiteNotificationIntent(intent)
    }

    private fun saveBrowserSession() {
        val normalTabs = tabs.filter { tab ->
            tab !in privateTabs && tab !in popupTabs
        }
        if (normalTabs.isEmpty()) {
            getSharedPreferences("zero_browser_session", MODE_PRIVATE)
                .edit()
                .putString("tabs", "[]")
                .putInt("active_index", 0)
                .apply()
            return
        }

        val sessionTabs = tabs.map { tab ->
            val rawState = if (tab !in privateTabs && tab !in popupTabs && tab !in homeTabs) {
                runCatching {
                    tab.saveState()
                        ?.takeIf { it.size <= BrowserSessionPolicy.MAX_TAB_STATE_BYTES }
                        ?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
                }.getOrNull()
            } else {
                null
            }
            BrowserSessionTab(
                url = tab.url,
                isPrivate = tab in privateTabs,
                isPopup = tab in popupTabs,
                isHome = tab in homeTabs,
                savedStateBase64 = rawState
            )
        }
        val restorableNormalTabs = normalTabs
        val entries = org.json.JSONArray()
        BrowserSessionPolicy.restorableEntries(sessionTabs).forEachIndexed { idx, entry ->
            val obj = org.json.JSONObject().put("url", entry.url)
            if (entry.savedStateBase64 != null) {
                obj.put("state", entry.savedStateBase64)
            }
            restorableNormalTabs.getOrNull(idx)?.let { tab ->
                if (tab !in homeTabs) {
                    obj.put("id", tabPreviewKey(tab))
                }
            }
            entries.put(obj)
        }

        val activeTab = tabs.getOrNull(activeTabIndex)
        val activeNormalIndex = normalTabs.indexOf(activeTab)
        val savedActiveIndex = if (activeNormalIndex >= 0) {
            activeNormalIndex
        } else {
            tabs.take(activeTabIndex.coerceAtLeast(0))
                .count { it !in privateTabs && it !in popupTabs }
                .coerceIn(0, normalTabs.lastIndex)
        }

        getSharedPreferences("zero_browser_session", MODE_PRIVATE)
            .edit()
            .putString("tabs", SecureStorage.encrypt(entries.toString()))
            .putInt("active_index", savedActiveIndex)
            .apply()
    }

    private fun restoreBrowserSession() {
        val prefs = getSharedPreferences("zero_browser_session", MODE_PRIVATE)
        val savedEntries = try {
            org.json.JSONArray(SecureStorage.decrypt(prefs.getString("tabs", "[]")) ?: "[]")
        } catch (_: Exception) {
            return
        }

        val entriesToRestore = mutableListOf<Pair<RestorableSessionEntry, String?>>()
        for (index in 0 until savedEntries.length()) {
            val rawObj = savedEntries.optJSONObject(index)
            val rawUrl = rawObj?.optString("url", "")?.trim()
                ?: savedEntries.optString(index, "").trim()
            val validatedUrl = BrowserSessionPolicy.restorableUrl(rawUrl, rawUrl == "about:blank")
            if (rawUrl == "about:blank" || validatedUrl != "about:blank") {
                val safeState = BrowserSessionPolicy.sanitizeSavedState(rawObj?.optString("state", ""))
                val tabId = rawObj?.optString("id", "")?.trim()?.takeIf { it.isNotEmpty() }
                entriesToRestore.add(RestorableSessionEntry(validatedUrl, safeState) to tabId)
            }

            if (entriesToRestore.size >= 50) break
        }

        if (entriesToRestore.isEmpty()) return

        for (tab in tabs.toList()) {
            cancelPendingRequestsForTab(tab)
            pageContainer.removeView(tab)
            cleanupUploadsForTab(tab)
            tabIds.remove(tab)
            tab.stopLoading()
            tab.destroy()
            cleanupFilterForTab(tab)
        }

        tabs.clear()
        sslFailedTabs.clear()
        loadingTabs.clear()
        terminatedTabs.clear()
        userStoppedTabs.clear()
        httpsFirstUpgrades.clear()
        tabScrollPositions.clear()
        homeTabs.clear()

        val keptPreviewKeys = mutableSetOf<String>()
        for ((entry, savedId) in entriesToRestore) {
            val tab = createBrowserTab()
            if (savedId != null) {
                tabIds[tab] = savedId
                keptPreviewKeys.add(savedId)
            }
            tabs.add(tab)

            pageContainer.addView(
                tab,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

            if (entry.url == "about:blank") {
                homeTabs.add(tab)
            } else {
                val stateBytes = entry.savedStateBase64?.let {
                    runCatching { android.util.Base64.decode(it, android.util.Base64.DEFAULT) }.getOrNull()
                }
                val restored = stateBytes != null && runCatching { tab.restoreState(stateBytes) }.getOrDefault(false)
                if (!restored) {
                    loadUrlWithHttpsFirst(tab, entry.url)
                }
            }
        }
        runPreviewIo {
            runCatching {
                tabPreviewDir().listFiles()?.forEach { file ->
                    val name = file.nameWithoutExtension
                    if (name !in keptPreviewKeys) file.delete()
                }
            }
        }

        activeTabIndex = prefs.getInt("active_index", 0)
            .coerceIn(0, tabs.lastIndex)

        switchToTab(activeTabIndex)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val savedTheme = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getString("theme_mode", "system")
        if (savedTheme == "system") {
            applyThemeToLiveUi("system")
        }
    }

    private fun applyThemeToLiveUi(themeKey: String? = null) {
        val key = themeKey ?: getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getString("theme_mode", "system")
        AppCompatDelegate.setDefaultNightMode(resolveNightMode(key))
        refreshThemeContext(key)

        val isDark = isDarkModeActive(key)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }

        val bg = themedColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background)
        val onSurface = themedColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text)
        val onVariant = themedColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint)
        val primary = themedColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent)
        val surfaceVariant = themedColor(com.google.android.material.R.attr.colorSurfaceVariant, R.color.zero_surface)
        val surfaceHigh = themedColor(
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            R.color.zero_surface_container_high
        )
        val outlineVariant = themedColor(com.google.android.material.R.attr.colorOutlineVariant, R.color.zero_outline_variant)

        if (::rootContainer.isInitialized) rootContainer.setBackgroundColor(bg)
        if (::toolbar.isInitialized) {
            toolbar.setBackgroundColor(if (isBottomAddressBar()) android.graphics.Color.TRANSPARENT else bg)
        }
        if (::searchBarShape.isInitialized) {
            searchBarShape.fillColor = android.content.res.ColorStateList.valueOf(surfaceHigh)
            searchBarShape.strokeWidth = 0f
        }
        if (::addressBar.isInitialized) {
            addressBar.setTextColor(onSurface)
            addressBar.setHintTextColor(onVariant)
        }
        if (::reloadButton.isInitialized) {
            reloadButton.imageTintList = android.content.res.ColorStateList.valueOf(onSurface)
        }
        if (::pageMenuButton.isInitialized) {
            pageMenuButton.setTextColor(onSurface)
        }
        if (::pageProgress.isInitialized) {
            pageProgress.progressTintList = android.content.res.ColorStateList.valueOf(primary)
            pageProgress.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(surfaceVariant)
        }
        if (::navigationBar.isInitialized) {
            navigationBar.background = android.graphics.drawable.ColorDrawable(bg)
            navigationBar.itemIconTintList = android.content.res.ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_checked),
                    intArrayOf()
                ),
                intArrayOf(primary, onVariant)
            )
            navigationBar.setItemRippleColor(
                android.content.res.ColorStateList.valueOf(
                    androidx.core.graphics.ColorUtils.setAlphaComponent(primary, 20)
                )
            )
            updateTabButton()
        }
        if (::browser.isInitialized) {
            updateSecurityIndicator(browser, browser.url.orEmpty())
        }
        if (::shortcutsContainer.isInitialized) {
            refreshHomeShortcuts()
        }
        updateOfflineOverlayTheme()

        val reopenPrivacy = activePrivacySettingsDialog?.isShowing == true
        val reopenAbout = activeAboutDialog?.isShowing == true
        val reopenSettings = activeSettingsDialog?.isShowing == true
        if (reopenPrivacy) {
            activePrivacySettingsDialog?.setOnDismissListener(null)
            activePrivacySettingsDialog?.dismiss()
            activePrivacySettingsDialog = null
        }
        if (reopenAbout) {
            activeAboutDialog?.setOnDismissListener(null)
            activeAboutDialog?.dismiss()
            activeAboutDialog = null
        }
        if (reopenSettings) {
            activeSettingsDialog?.setOnDismissListener(null)
            activeSettingsDialog?.dismiss()
            activeSettingsDialog = null
            settingsDialogOpen = false
            showSettings()
        }
        if (reopenPrivacy) {
            showPrivacyAndSecuritySettings()
        }
        if (reopenAbout) {
            showAboutPage()
        }
    }

    override fun onResume() {
        super.onResume()
        configurePreferred120HzDisplayMode()
        wipeExpiredPrivateTabsIfNeeded()
        updateWindowSecureFlag()
        enforceAppLockIfNeeded()
        val shouldCheckRules = synchronized(adblockRulesLock) { adblockRulesFuture == null }
        if (shouldCheckRules) {
            refreshAdblockRulesForOpenTabs()
        }
    }

    override fun onStop() {
        adblockHandler.removeCallbacks(statsFlushRunnable)
        PrivacyDashboardStats.flushPending(
            getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        )
        saveDownloadHistory()
        if (!clearSessionOnExit) {
            saveBrowserSession()
        }
        if (!isChangingConfigurations) {
            lastBackgroundedAtMs = System.currentTimeMillis()
            if (isPowerSaveMode() || isLowRamOrSmallHeapDevice()) {
                for (tab in tabs.toList()) {
                    if (tab !== browser && tab !in audioPlayingTabs && tab in loadingTabs) {
                        tab.stopLoading()
                        loadingTabs.remove(tab)
                    }
                }
            }
            if (getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
                    .getBoolean("app_lock_enabled", false)
            ) {
                isAppLocked = true
            }
        }
        super.onStop()
    }

    private fun wipeExpiredPrivateTabsIfNeeded() {
        val bgAt = lastBackgroundedAtMs
        lastBackgroundedAtMs = 0L
        if (bgAt <= 0L) return
        val autoWipe = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getBoolean("private_tabs_auto_wipe", false)
        if (!autoWipe || privateTabs.isEmpty()) return
        if (System.currentTimeMillis() - bgAt < 5L * 60L * 1000L) return

        for (i in tabs.indices.reversed()) {
            if (tabs[i] in privateTabs) {
                closeTab(i)
            }
        }
        clearPrivateDownloads()
        Toast.makeText(
            this,
            "Private tabs closed after inactivity",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun enforceAppLockIfNeeded() {
        val lockEnabled = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            .getBoolean("app_lock_enabled", false)
        if (!lockEnabled) {
            isAppLocked = false
            updateWindowSecureFlag()
            return
        }
        if (!isAppLocked || isBiometricPromptShowing) return

        if (::pageContainer.isInitialized) pageContainer.visibility = View.INVISIBLE
        if (::homeScreen.isInitialized) homeScreen.visibility = View.INVISIBLE
        updateWindowSecureFlag()

        isBiometricPromptShowing = true
        val authenticators = android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
            android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val prompt = android.hardware.biometrics.BiometricPrompt.Builder(this)
            .setTitle("Unlock Zero Browser")
            .setSubtitle("Verify your identity to access your browser")
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(
            android.os.CancellationSignal(),
            mainExecutor,
            object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult
                ) {
                    isBiometricPromptShowing = false
                    isAppLocked = false
                    updateWindowSecureFlag()
                    if (::pageContainer.isInitialized) pageContainer.visibility = View.VISIBLE
                    if (::homeScreen.isInitialized && ::browser.isInitialized) {
                        homeScreen.visibility = if (browser in homeTabs) View.VISIBLE else View.GONE
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    isBiometricPromptShowing = false
                    finish()
                }
            }
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            tabPreviewCache.evictAll()
            tabScrollPositions.clear()
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            tabPreviewCache.trimToSize((tabPreviewCache.maxSize() / 2).coerceAtLeast(1))
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            for (tab in tabs.toList()) {
                if (tab !== browser && tab !in audioPlayingTabs && tab in loadingTabs) {
                    tab.stopLoading()
                    loadingTabs.remove(tab)
                }
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        tabPreviewCache.evictAll()
        tabScrollPositions.clear()
    }

    override fun onDestroy() {
        if (powerSaveReceiverRegistered) {
            runCatching { unregisterReceiver(powerSaveReceiver) }
            powerSaveReceiverRegistered = false
        }
        if (networkCallbackRegistered) {
            runCatching {
                getSystemService(android.net.ConnectivityManager::class.java)
                    ?.unregisterNetworkCallback(connectivityNetworkCallback)
            }
            networkCallbackRegistered = false
        }
        offlineErrorByTab.clear()
        adblockHandler.removeCallbacksAndMessages(null)
        PrivacyDashboardStats.flushPending(
            getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        )
        activeSettingsDialog?.setOnDismissListener(null)
        activeSettingsDialog?.dismiss()
        activeSettingsDialog = null
        activePrivacySettingsDialog?.setOnDismissListener(null)
        activePrivacySettingsDialog?.dismiss()
        activePrivacySettingsDialog = null
        activeAboutDialog?.setOnDismissListener(null)
        activeAboutDialog?.dismiss()
        activeAboutDialog = null
        activeSslErrorDialog?.dismiss()
        activeSslErrorDialog = null
        pendingHttpAuthDialogs.forEach { (handler, dialog) ->
            dialog.dismiss()
            handler.cancel()
        }
        pendingHttpAuthDialogs.clear()
        jsDialogCountsByTab.clear()
        jsDialogSuppressedTabs.clear()
        findDialog?.dismiss()
        clearPrivateDownloads()
        adblockRulesFuture?.cancel(true)
        adblockExecutor.shutdownNow()
        previewIoExecutor.shutdownNow()
        tabPreviewCache.evictAll()
        tabIds.clear()
        tabScrollPositions.clear()
        httpsFirstUpgrades.clear()

        fullscreenView?.exitFullscreen()
        fullscreenView = null
        popupTabs.clear()

        pendingNotificationPermissionRequest?.deny()
        if (launchedNotificationPermissionRequest !== pendingNotificationPermissionRequest) {
            launchedNotificationPermissionRequest?.deny()
        }
        launchedNotificationPermissionRequest = null
        launchedNotificationPermissionView = null
        pendingNotificationPermissionRequest = null
        pendingNotificationPermissionView = null
        pendingNotificationPermissionDialog?.dismiss()
        pendingNotificationPermissionDialog = null

        pendingWebsitePermissionRequest?.deny()
        if (launchedLocationPermissionRequest !== pendingWebsitePermissionRequest) {
            launchedLocationPermissionRequest?.deny()
        }
        launchedLocationPermissionRequest = null
        launchedLocationPermissionView = null
        pendingWebsitePermissionRequest = null
        pendingWebsitePermissionView = null
        pendingWebsitePermissionDialog?.dismiss()
        pendingWebsitePermissionDialog = null

        pendingMediaPermissionRequest?.deny()
        if (launchedMediaPermissionRequest !== pendingMediaPermissionRequest) {
            launchedMediaPermissionRequest?.deny()
        }
        launchedMediaPermissionRequest = null
        launchedMediaPermissionView = null
        pendingMediaPermissionRequest = null
        pendingMediaPermissionView = null
        pendingMediaPermissionDialog?.dismiss()
        pendingMediaPermissionDialog = null

        pendingFileChooserCallback?.onResult(null)
        pendingFileChooserCallback = null
        pendingFileChooserView = null

        for (tab in tabs.toList()) {
            cleanupUploadsForTab(tab)
            tab.stopLoading()
            tab.destroy()
            cleanupFilterForTab(tab)
        }
        tabs.clear()
        sslFailedTabs.clear()
        loadingTabs.clear()
        terminatedTabs.clear()
        userStoppedTabs.clear()
        privateTabs.clear()
        disposePrivateBrowserContext()
        uploadFilesByTab.clear()
        val uploadsDir = java.io.File(cacheDir, "uploads")
        Thread({ uploadsDir.deleteRecursively() }, "ZeroUploadCleanup").start()
        homeTabs.clear()
        audioPlayingTabs.clear()
        updateKeepScreenOn()
        super.onDestroy()
    }
    private fun configurePreferred120HzDisplayMode() {
        val currentDisplay = display ?: return
        val currentMode = currentDisplay.mode ?: return
        val sameResModes = currentDisplay.supportedModes
            .filter { it.physicalWidth == currentMode.physicalWidth && it.physicalHeight == currentMode.physicalHeight }
        val targetMode = if (isPowerSaveMode()) {
            sameResModes.minByOrNull { kotlin.math.abs(it.refreshRate - 60f) }
        } else {
            sameResModes.maxByOrNull { it.refreshRate }
        } ?: return
        if (targetMode.modeId != currentMode.modeId) {
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = targetMode.modeId
            }
        }
    }

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()
}
