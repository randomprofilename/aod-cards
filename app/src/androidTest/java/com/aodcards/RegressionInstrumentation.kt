package com.aodcards

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import java.io.File

/** Dependency-free Android regression suite; never changes the user's preferences. */
class RegressionInstrumentation : Instrumentation() {
    private lateinit var isolated: Context
    private lateinit var settings: SettingsRepository
    private var pickerOnly = false
    private var privacyOnly = false
    private var liveSnapshotOnly = false
    private var customSettingsOnly = false
    private var wakeTestWindow = false
    private var hostProbeOnly = false
    private var hostProbeKind = "layout"

    override fun onCreate(arguments: Bundle?) {
        privacyOnly = arguments?.getString("privacy_only") == "true"
        liveSnapshotOnly = arguments?.getString("live_snapshot_only") == "true"
        customSettingsOnly = arguments?.getString("custom_settings_only") == "true"
        pickerOnly = arguments?.getString("picker_only") == "true"
        wakeTestWindow = arguments?.getString("wake_test_window") == "true"
        hostProbeOnly = arguments?.getString("host_probe_only") == "true"
        hostProbeKind = arguments?.getString("host_probe_kind") ?: "layout"
        super.onCreate(arguments)
        start()
    }
    override fun callActivityOnCreate(activity: Activity, state: Bundle?) {
        if (wakeTestWindow) {
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
            activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        super.callActivityOnCreate(activity, state)
    }
    override fun newActivity(loader: ClassLoader, className: String, intent: Intent): Activity {
        val activity = super.newActivity(loader, className, intent)
        if (intent.getBooleanExtra("regression_light_theme", false)) {
            activity.applyOverrideConfiguration(android.content.res.Configuration().apply {
                uiMode = android.content.res.Configuration.UI_MODE_NIGHT_NO
            })
        }
        return activity
    }
    override fun onStart() {
        val result = Bundle()
        try {
            if (hostProbeOnly) {
                result.putString("stream", SamsungHostProbe.run(this, targetContext, hostProbeKind))
                finish(Activity.RESULT_OK, result)
                return
            }
            isolated = object : ContextWrapper(targetContext) {
                override fun getSharedPreferences(name: String, mode: Int) =
                    super.getSharedPreferences("regression_$name", mode)
            }
            isolated.getSharedPreferences("settings", 0).edit().clear().commit()
            settings = SettingsRepository(isolated)
            check(!settings.customNotificationsEnabled) { "Original notification layout must be off by default" }
            check(!settings.customHideAppIcon) { "Original layouts must show the app icon by default" }
            if (customSettingsOnly) {
                val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                waitForIdleSync()
                onMain { checkCustomSettingsUi(activity) }
                waitForIdleSync()
                onMain {
                    check(MainActivity::class.java.getDeclaredField("originalLayoutHelpDialog")
                        .apply { isAccessible = true }.get(activity) == null) { "Dismissed help retained its dialog" }
                    activity.finish()
                }
                result.putString("stream", "PASS: last Widget settings block, custom toggle and size controls")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (liveSnapshotOnly) {
                onMain { NotificationListener.forceRefresh(targetContext) }
                for (attempt in 0 until 100) {
                    if (NotificationListener.snapshot().isNotEmpty()) break
                    Thread.sleep(100)
                }
                onMain {
                    val cards = NotificationListener.snapshot()
                    check(cards.isNotEmpty()) { "No live notifications available" }
                    settings.contentMode = 0
                    settings.compactMode = false
                    settings.ongoingMode = 0
                    run {
                        val size = SettingsRepository(targetContext).widgetScale
                        settings.widgetScale = size
                        val root = WidgetRenderer.createViews(isolated, cards, settings, null,
                            WidgetRows.scaleFactor(size), 413, 1000).apply(isolated, FrameLayout(isolated))
                        root.measure(View.MeasureSpec.makeMeasureSpec((413 * isolated.resources.displayMetrics.density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bitmap)
                        canvas.drawColor(android.graphics.Color.BLACK)
                        root.draw(canvas)
                        File(targetContext.cacheDir, "live-widget.png").outputStream().use {
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        bitmap.recycle()
                    }
                    cards.forEachIndexed { index, card ->
                        card.previewImage?.let { bitmap ->
                            File(targetContext.cacheDir, "live-snapshot-$index.png").outputStream().use {
                                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                        }
                    }
                }
                result.putString("stream", "PASS: captured live snapshots in private app cache")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (privacyOnly) {
                onMain { checkCoreRegression() }
                result.putString("stream", "PASS: all core regressions, privacy policy matrix, filtering before grouping, hidden RemoteViews cleanup, cache revision and size guards, rendering")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (pickerOnly) {
                onMain { checkLocalization(); checkPickerPreview(); checkScreenVisibilitySetting(); checkDemoAvatar(); checkGrouping(); checkGroupedCardLayout(); checkConversationTail() }
                result.putString("stream", "PASS: picker preview, localization, screen visibility, demo avatar, grouping, and conversation tail")
                finish(Activity.RESULT_OK, result)
                return
            }
            var failure: Throwable? = null
            onMain {
                try { checkCoreRegression() } catch (e: Throwable) { failure = e }
            }
            failure?.let { throw it }
            val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitForIdleSync()
            onMain { checkPreviewUpdates(activity) }
            // Package discovery is asynchronous and must not block Activity construction.
            var appsLoaded = false
            for (attempt in 0 until 100) {
                onMain {
                    val filter = MainActivity::class.java.getDeclaredField("filterView").apply { isAccessible = true }.get(activity)
                    val apps = AppFilterView::class.java.getDeclaredField("apps").apply { isAccessible = true }.get(filter) as List<*>
                    appsLoaded = apps.isNotEmpty()
                }
                if (appsLoaded) break
                Thread.sleep(50)
            }
            check(appsLoaded) { "Application filter did not finish loading" }
            sendStatus(1, Bundle().apply { putString("stream", "Checking navigation backdrop\n") })
            checkNavigationBackdrop(activity)
            onMain {
                val root = activity.window.decorView
                if (root.width > 0 && root.height > 0) {
                    fun layout() {
                        root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
                        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                    }
                    fun capture(name: String) {
                        layout()
                        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                        root.draw(Canvas(bitmap))
                        File(targetContext.cacheDir, "audit-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        bitmap.recycle()
                    }
                    @Suppress("UNCHECKED_CAST")
                    val pages = MainActivity::class.java.getDeclaredField("tabPages").apply { isAccessible = true }.get(activity) as List<View>
                    pages.forEachIndexed { index, view -> view.visibility = if (index == 0) View.VISIBLE else View.GONE }
                    MainActivity::class.java.getDeclaredField("previewMode").apply { isAccessible = true }.set(activity, 0)
                    MainActivity::class.java.getDeclaredMethod("updatePreviewModeButtons").apply { isAccessible = true }.invoke(activity)
                    layout()
                    MainActivity::class.java.getDeclaredMethod("renderPreview").apply { isAccessible = true }.invoke(activity)
                    layout()
                    val host = MainActivity::class.java.getDeclaredField("previewHost").apply { isAccessible = true }.get(activity) as FrameLayout
                    check(host.childCount == 1)
                    check(host.getChildAt(0).visibility == View.VISIBLE)
                    capture("widget")
                    val settingsScroll = settingsScroll(pages[0])
                    val previewPosition = IntArray(2).also { host.getLocationOnScreen(it) }
                    settingsScroll.scrollTo(0, settingsScroll.height)
                    if (pages[0] !is android.widget.ScrollView) {
                        check((pages[0] as android.widget.LinearLayout).childCount == 2)
                        val panel = (pages[0] as android.widget.LinearLayout).getChildAt(0) as android.view.ViewGroup
                        check(panel !is android.widget.ScrollView)
                        fun checkPanelBounds(view: View) {
                            if (view.visibility != View.VISIBLE) return
                            val bounds = android.graphics.Rect()
                            view.getDrawingRect(bounds)
                            panel.offsetDescendantRectToMyCoords(view, bounds)
                            check(bounds.top >= 0 && bounds.bottom <= panel.height) { "Left panel content is clipped: $bounds / ${panel.height}" }
                            if (view is android.view.ViewGroup && view !== host) for (i in 0 until view.childCount) checkPanelBounds(view.getChildAt(i))
                        }
                        for (i in 0 until panel.childCount) checkPanelBounds(panel.getChildAt(i))
                        val previewContent = host.getChildAt(0)
                        check(previewContent.top + previewContent.height * previewContent.scaleY <= host.height - host.paddingBottom + 1)
                        check(previewPosition.contentEquals(IntArray(2).also { host.getLocationOnScreen(it) })) {
                            "Scrolling settings moves the preview in the two-column layout"
                        }
                    }
                    capture("settings")
                    fun firstSwitch(view: View): OneUiSwitch? {
                        if (view is OneUiSwitch) return view
                        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
                            firstSwitch(view.getChildAt(i))?.let { return it }
                        }
                        return null
                    }
                    firstSwitch(pages[0])?.let { toggle ->
                        val bounds = android.graphics.Rect()
                        toggle.getDrawingRect(bounds)
                        settingsScroll.offsetDescendantRectToMyCoords(toggle, bounds)
                        settingsScroll.scrollTo(0,
                            (bounds.top - 120 * targetContext.resources.displayMetrics.density).toInt().coerceAtLeast(0))
                        capture("switches")
                    }
                    for (index in 1..2) {
                        pages.forEachIndexed { i, view -> view.visibility = if (i == index) View.VISIBLE else View.GONE }
                        capture(if (index == 1) "access" else "filter")
                    }
                }
                activity.finish()
            }
            waitForIdleSync()
            captureLightTheme()
            result.putString("stream", "PASS: refresh queue, measurement cache, update keys, bitmap cleanup, hidden content cleanup, deferred preview, system grouping, ongoing settings, RemoteViews 12→1→0, music removal, screen visibility, privacy, overflow, large font, navigation backdrop updates, Activity launch")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", e.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun onMain(block: () -> Unit) {
        var failure: Throwable? = null
        runOnMainSync {
            try { block() } catch (e: Throwable) { failure = e }
        }
        failure?.let { throw it }
    }

    private fun checkCoreRegression() {
        val failures = mutableListOf<String>()
        val checks: List<Pair<String, () -> Unit>> = listOf(
            "privacy" to ::checkPrivacy,
            "widget unlock interaction" to ::checkWidgetUnlockInteraction,
            "widget editor interaction" to ::checkWidgetEditorInteraction,
            "Wake policy" to ::checkWakePolicy,
            "Card removal transitions" to ::checkCardRemoval,
            "Samsung first frame" to ::checkSurfaceFrames,
            "refresh queue" to ::checkRefreshQueue,
            "optimized rendering" to ::checkOptimizedRendering,
            "localization" to ::checkLocalization,
            "picker" to ::checkPickerPreview,
            "screen visibility" to ::checkScreenVisibilitySetting,
            "demo avatar" to ::checkDemoAvatar,
            "grouping" to ::checkGrouping,
            "passive services" to ::checkPassiveServices,
            "system notification users" to ::checkSystemNotificationUsers,
            "grouped layout" to ::checkGroupedCardLayout,
            "conversation tail" to ::checkConversationTail,
            "editor preview" to ::checkEditorPreview,
            "rendering" to ::checkRendering,
            "avatars" to ::checkAvatars,
            "packing" to ::checkPacking,
            "custom notification snapshots" to ::checkCustomSnapshots,
            "notification rendering cache" to ::checkNotificationRenderingCache,
            "header width" to ::checkHeaderWidth,
            "preview stage" to ::checkPreviewStage,
            "scale transitions" to ::checkScaleTransitions
        )
        checks.forEach { (name, run) ->
            try { run() } catch (e: Throwable) { failures += "$name: ${e.stackTraceToString()}" }
        }
        check(failures.isEmpty()) { failures.joinToString("\n\n") }
    }

    private fun checkWidgetUnlockInteraction() {
        val host = FrameLayout(isolated)
        fun views(live: Boolean) = WidgetRenderer.createViews(isolated, listOf(card("tap")),
            settings, null, 1f, 398, 289, enableUnlockTap = live)
        val previous = settings.tapToUnlockEnabled
        try {
            check(settings.tapToUnlockEnabled) { "Unlock on tap must be on by default" }
            val widgetHost = android.appwidget.AppWidgetHostView(isolated)
            val enabledViews = views(true)
            widgetHost.updateAppWidget(enabledViews)
            val enabledRoot = widgetHost.getChildAt(0)
            check(enabledRoot.hasOnClickListeners() && enabledRoot.isClickable) { "Enabled live widget must handle taps, including gaps" }
            val enabledKey = WidgetUpdateKey.create(isolated, emptyList(), null, settings, 398, 289, true)
            settings.tapToUnlockEnabled = false
            check(!SettingsRepository(isolated).tapToUnlockEnabled) { "Unlock setting was not persisted" }
            val disabledKey = WidgetUpdateKey.create(isolated, emptyList(), null, settings, 398, 289, true)
            check(enabledKey != disabledKey) { "Toggling unlock must invalidate the widget update cache" }
            val disabledViews = views(true)
            check(disabledViews.layoutId != enabledViews.layoutId) { "Tap behavior must replace the host tree" }
            widgetHost.updateAppWidget(disabledViews)
            val disabledRoot = widgetHost.getChildAt(0)
            check(disabledRoot !== enabledRoot && !disabledRoot.hasOnClickListeners() && !disabledRoot.isClickable) {
                "Disabling unlock must clear the existing host action"
            }
            settings.tapToUnlockEnabled = true
            val preview = views(false).apply(isolated, host)
            check(!preview.hasOnClickListeners() && !preview.isClickable) { "Preview must not launch unlock even when enabled" }
        } finally {
            settings.tapToUnlockEnabled = previous
        }

        val action = UnlockActivity.pendingIntent(isolated)
        check(action.isActivity && action.isImmutable && action.creatorPackage == targetContext.packageName)
        val info = targetContext.packageManager.getActivityInfo(
            android.content.ComponentName(targetContext, UnlockActivity::class.java),
            android.content.pm.PackageManager.ComponentInfoFlags.of(0))
        check(!info.exported) { "Other apps must not launch the unlock activity directly" }
        check(info.taskAffinity.isNullOrEmpty()) { "Unlock must not share the settings activity task" }
        check(info.launchMode == android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK) {
            "Repeated taps must reuse the pending unlock instead of creating competing requests"
        }
        check(info.flags and android.content.pm.ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
    }

    private fun checkWidgetEditorInteraction() {
        val probe = android.widget.RemoteViews(isolated.packageName, R.layout.widget_cards_intrinsic)
        val supported = LockStarLauncher.bind(isolated, probe)
        val lockStarInstalled = runCatching {
            isolated.packageManager.getPackageInfo("com.samsung.systemui.lockstar", 0)
        }.isSuccess
        if (android.os.Build.MANUFACTURER.equals("samsung", ignoreCase = true) && lockStarInstalled) {
            checkNotNull(LockStarLauncher.intent(isolated)) { "Installed LockStar is not accessible" }
            check(supported) { "Samsung long-press action could not be bound" }
        }
        val previous = settings.tapToUnlockEnabled
        val previousHold = settings.longPressLockStarEnabled
        check(previousHold) { "Long press should default to enabled" }
        try {
            fun key() = WidgetUpdateKey.create(isolated, emptyList(), null, settings, 398, 289, true)
            val before = key()
            settings.longPressLockStarEnabled = false
            check(!SettingsRepository(isolated).longPressLockStarEnabled && before != key())
            for (fixed in listOf(false, true)) for (samsung in listOf(false, true)) {
                for (interactive in listOf(false, true)) {
                    val host = android.appwidget.AppWidgetHostView(isolated)
                    for (tap in listOf(true, false)) for (hold in listOf(true, false)) {
                        settings.tapToUnlockEnabled = tap
                        settings.longPressLockStarEnabled = hold
                        val plan = WidgetRenderModel.build(emptyList(), settings, null, 398, 289, isolated)
                        val views = WidgetRenderer.createLiveViews(isolated, settings, 1f, 398, 289,
                            interactive, plan, useFixedSurface = fixed, useSamsungBoundsSurface = samsung)
                        // Exercise the serialized action received by an external widget host.
                        val parcel = android.os.Parcel.obtain()
                        val copy = try {
                            views.writeToParcel(parcel, 0)
                            parcel.setDataPosition(0)
                            android.widget.RemoteViews.CREATOR.createFromParcel(parcel)
                        } finally { parcel.recycle() }
                        host.updateAppWidget(copy)
                        val root = host.getChildAt(0)
                        check(root.id == R.id.widget_root)
                        if (!tap && !hold) check(!root.isClickable && !root.isLongClickable)
                        check(root.isLongClickable == (supported && hold) && root.hasOnLongClickListeners() == (supported && hold)) {
                            "Editor gesture mismatch: hold=$hold tap=$tap fixed=$fixed samsung=$samsung interactive=$interactive"
                        }
                        check(root.hasOnClickListeners() == tap) { "Editor gesture changed short-tap behavior" }
                    }
                }
            }
            settings.longPressLockStarEnabled = true
            val preview = EditorPreviewProvider.demoViews(isolated, 398, 289).apply(isolated, FrameLayout(isolated))
            check(!preview.isLongClickable && !preview.hasOnLongClickListeners()) {
                "Preview must not open the lock-screen editor"
            }
        } finally {
            settings.tapToUnlockEnabled = previous
            settings.longPressLockStarEnabled = previousHold
        }
    }

    private fun checkPrivacy() {
        val previous = WidgetStyle.read(settings)
        try {
            val public = android.app.Notification.VISIBILITY_PUBLIC
            val private = android.app.Notification.VISIBILITY_PRIVATE
            val secret = android.app.Notification.VISIBILITY_SECRET
            val noOverride = android.service.notification.NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE
            val unlocked = NotificationPrivacy(false, false, false)
            val locked = NotificationPrivacy(true, true, false)
            val allowed = locked.copy(showPrivateContent = true)
            check(unlocked.mode(secret, secret) == 0)
            check(locked.mode(public, noOverride) == 0)
            check(locked.mode(private, noOverride) == 2)
            check(allowed.mode(private, noOverride) == 0)
            check(allowed.mode(public, private) == 2)
            check(allowed.mode(public, secret) == null)
            check(allowed.mode(secret, public) == null)
            check(locked.copy(showNotifications = false).mode(public, public) == null)
            check(locked.mode(12345, noOverride) == 2)
            settings.contentMode = 0
            settings.ongoingMode = 2
            settings.blockedPackages = emptySet()
            settings.musicPillEnabled = true
            val picture = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            val sensitive = card("secret").copy(text = "SYNTHETIC-SECRET", senderImage = picture,
                previewImage = picture, lockscreenVisibility = private)
            val guarded = NotificationPrivacy.guardReplacement(sensitive.copy(lockscreenVisibilityOverride = noOverride), public, private)
            check(guarded.lockscreenVisibility == private && guarded.lockscreenVisibilityOverride == private)
            check(allowed.cards(listOf(guarded), settings).single().text.isEmpty())
            val hidden = NotificationPrivacy.guardReplacement(guarded, public, secret)
            check(allowed.cards(listOf(NotificationPrivacy.guardReplacement(hidden, public, noOverride)), settings).isEmpty())
            check(allowed.cards(listOf(NotificationPrivacy.guardReplacement(guarded, secret, public)), settings).isEmpty())
            val redacted = locked.cards(listOf(sensitive), settings).single()
            check(redacted.senderName == null && redacted.senderImage == null &&
                redacted.previewImage == null && redacted.text.isEmpty() && redacted.title.isEmpty())
            check(locked.cards(listOf(sensitive.copy(lockscreenVisibility = secret)), settings).isEmpty())
            settings.contentMode = 2
            check(allowed.cards(listOf(sensitive), settings).single().text.isEmpty())
            settings.contentMode = 0
            val blocked = sensitive.copy(packageName = "blocked.app", ongoing = true)
            val visible = sensitive.copy(key = "allowed", packageName = "allowed.app", title = "", text = "ALLOWED", ongoing = true)
            settings.blockedPackages = setOf("blocked.app")
            // Uses an old, unfiltered snapshot: no worker/notification event is required.
            val (cards, _) = WidgetRenderModel.prepare(listOf(blocked, visible), settings, null, isolated)
            check(cards.single().text == "ALLOWED") { "Excluded source leaked into an ongoing summary" }
            val track = MusicTrack("blocked.app", "SYNTHETIC-TRACK", "Artist", picture, lockscreenAllowed = true)
            check(allowed.music(track, settings) == null)
            check(locked.music(track.copy(packageName = "allowed.app"), settings) == null)
            check(allowed.music(track.copy(packageName = "allowed.app", lockscreenAllowed = false), settings) == null)
            settings.ongoingMode = 0
            val views = WidgetRenderer.createViews(isolated, listOf(sensitive), settings,
                track, 1f, 360, 4000, true).apply(isolated, FrameLayout(isolated))
            check(views.findViewById<android.view.ViewGroup>(R.id.widget_notification_container).childCount == 0) {
                "Hidden host tree retained notification rows"
            }
            check(views.findViewById<TextView>(R.id.music_title).text.isEmpty())
        } finally {
            settings.contentMode = previous.contentMode
            settings.ongoingMode = previous.ongoing
            settings.musicPillEnabled = previous.music
            settings.blockedPackages = previous.blocked
        }
    }

    private val viewport get() = targetContext.resources.getInteger(R.integer.lockstar_fixed_viewport_edge_px)
    private val blurWidth get() = targetContext.resources.getInteger(R.integer.lockstar_fixed_blur_bitmap_width_px)
    private val cardHeight get() = targetContext.resources.getInteger(R.integer.lockstar_fixed_card_bitmap_height_px)
    private val blurHeight get() = targetContext.resources.getInteger(R.integer.lockstar_fixed_aux_bitmap_height_px)

    private fun checkCardRemoval() {
        for (reason in listOf(NotificationListenerService.REASON_CANCEL,
            NotificationListenerService.REASON_APP_CANCEL, NotificationListenerService.REASON_APP_CANCEL_ALL)) {
            check(NotificationListener.shouldAnimateRemoval(reason))
        }
        for (reason in listOf(NotificationListenerService.REASON_CHANNEL_BANNED,
            NotificationListenerService.REASON_PROFILE_TURNED_OFF, NotificationListenerService.REASON_CANCEL_ALL, -1)) {
            check(!NotificationListener.shouldAnimateRemoval(reason))
        }
        check(AodCardsWidgetProvider.exitDelayMs(200, .5f) == 215L)
        check(AodCardsWidgetProvider.exitDelayMs(200, 1f) == 380L)
        check(AodCardsWidgetProvider.exitDelayMs(200, 2f) == 710L)

        val ids = listOf("A", "B", "C")
        fun key(names: List<String>) = WidgetUpdateKey.create(isolated,
            names.map { card(it).copy(packageName = "test.$it") }, null, settings, 398, 1000, true)
        val frame = AodCardsWidgetProvider.Companion.Rendered(key(ids), false, ids, emptyMap(),
            NotificationPrivacy.read(isolated))
        val afterA = key(ids.drop(1))
        val afterB = key(ids.drop(2))
        check(frame.canAnimate(afterA, false))
        val pending = frame.copy(exitTarget = afterA)
        val renamed = frame.copy(tops = mapOf("A" to 10, "C" to 90)).syncSlots(listOf("D", "B", "A"))
        check(renamed.slots == listOf("D", "B", "A"))
        check(renamed.tops == mapOf("D" to 10, "A" to 90))
        check(pending.syncSlots(ids.drop(1)) === pending)
        check(pending.canAnimate(afterA, true))
        check(!pending.canAnimate(afterB, false))
        check(!pending.canAnimate(afterB, true))
    }

    private fun checkSurfaceFrames() {
        check(MainActivity.durationText(isolated, 0, 1f) == isolated.getString(R.string.animation_off))
        check(MainActivity.durationText(isolated, 200, 0f) == isolated.getString(R.string.animation_system_off))
        for ((scale, ms) in listOf(.5f to 100, 1f to 200, 2f to 400)) {
            check(MainActivity.durationText(isolated, 200, scale) == isolated.getString(R.string.animation_ms, ms))
        }
        val originalDuration = settings.animationDurationMs
        try {
            for (ms in 0..500 step 100) {
                settings.animationDurationMs = ms
                check(SettingsRepository(isolated).animationDurationMs == ms)
            }
        } finally { settings.animationDurationMs = originalDuration }
        fun verify(resource: Int, width: Int, height: Int) {
            val view = View(targetContext)
            val bounds = android.animation.AnimatorInflater.loadAnimator(targetContext, resource)
                as android.animation.AnimatorSet
            bounds.setTarget(view)
            for (time in listOf(0L, bounds.totalDuration, 0L)) {
                bounds.currentPlayTime = time
                check(view.width == width && view.height == height) {
                    "Unexpected surface at ${time}ms: ${view.width} x ${view.height}, expected $width x $height"
                }
            }
        }
        val layer = android.widget.CheckBox(targetContext)
        val enter = android.animation.AnimatorInflater.loadAnimator(targetContext, R.animator.widget_card_enter)
            as android.animation.AnimatorSet
        enter.setTarget(layer)
        for (ms in listOf(0L, enter.totalDuration / 4, enter.totalDuration / 2, enter.totalDuration)) {
            enter.currentPlayTime = ms
            check(layer.width == blurWidth && layer.height == cardHeight && layer.alpha >= .65f)
            if (ms == 0L) check(layer.top > 0 && layer.alpha < 1f)
        }
        check(layer.top == 0 && layer.alpha == 1f)
        for (resource in listOf(R.animator.widget_card_appear, R.animator.widget_card_exit)) {
            val fade = android.animation.AnimatorInflater.loadAnimator(targetContext, resource)
                as android.animation.AnimatorSet
            fade.setTarget(layer)
            val start = if (resource == R.animator.widget_card_exit) 1f else 0f
            fade.currentPlayTime = 0L
            check(layer.alpha == start)
            fade.currentPlayTime = fade.totalDuration / 2
            check(layer.alpha > 0f && layer.alpha < 1f)
            fade.currentPlayTime = fade.totalDuration
            check(layer.alpha == 1f - start && layer.height == cardHeight)
        }
        for ((delta, scale) in listOf(-170 to .75f, 245 to 1.3f)) {
            layer.scaleY = scale
            layer.pivotY = SamsungBlurWidgetSurface.movePivot(delta, scale)
            val move = android.animation.AnimatorInflater.loadAnimator(targetContext, R.animator.widget_card_move)
                as android.animation.AnimatorSet
            move.setTarget(layer)
            move.currentPlayTime = 0L
            check(kotlin.math.abs(layer.pivotY * (1f - scale) - delta) < .1f)
            move.currentPlayTime = move.totalDuration / 2
            check(kotlin.math.abs(layer.pivotY * (1f - scale)) in .1f..kotlin.math.abs(delta.toFloat()))
            move.currentPlayTime = move.totalDuration
            check(layer.pivotY == 0f)
        }
        for (ms in 100..500 step 100) {
            for (base in listOf(R.animator.widget_card_appear, R.animator.widget_card_enter,
                R.animator.widget_card_exit, R.animator.widget_card_move, R.animator.widget_card_move_after_exit)) {
                val id = SamsungBlurWidgetSurface.timedAnimator(targetContext, base, ms)
                val animator = android.animation.AnimatorInflater.loadAnimator(targetContext, id)
                val delay = if (base == R.animator.widget_card_move_after_exit) ms * 65L / 100 else 0L
                check(animator.totalDuration == ms + delay) { "Wrong duration for $id at $ms ms" }
            }
        }
        val half = targetContext.resources.getInteger(R.integer.widget_card_exit_half_ms).toLong()
        val exit = android.animation.AnimatorInflater.loadAnimator(targetContext, R.animator.widget_card_exit)
            as android.animation.AnimatorSet
        exit.setTarget(layer)
        exit.currentPlayTime = half
        check(kotlin.math.abs(layer.alpha - .5f) < .02f)
        layer.pivotY = 400f
        val delayed = android.animation.AnimatorInflater.loadAnimator(targetContext, R.animator.widget_card_move_after_exit)
            as android.animation.AnimatorSet
        delayed.setTarget(layer)
        delayed.currentPlayTime = half
        check(layer.pivotY == 400f)
        delayed.currentPlayTime = exit.totalDuration
        check(layer.pivotY in 1f..399f)
        delayed.currentPlayTime = delayed.totalDuration
        check(layer.pivotY == 0f)
        verify(R.animator.widget_surface_bounds, viewport, viewport)
        verify(R.animator.widget_blur_card_bounds, blurWidth, cardHeight)
        verify(R.animator.widget_blur_check_box_bounds, blurWidth, blurHeight)
    }

    private fun checkRefreshQueue() {
        data class Scheduled(val task: Runnable, val at: Long)
        var now = 0L
        val scheduled = mutableListOf<Scheduled>()
        val starts = mutableListOf<Pair<Long, Int>>()
        val queue = RefreshQueue(
            post = { task, delay -> scheduled += Scheduled(task, now + delay) },
            remove = { task -> scheduled.removeAll { it.task === task } },
            start = { token -> starts += now to token }
        )
        fun advance(to: Long) {
            while (true) {
                val next = scheduled.minByOrNull { it.at }?.takeIf { it.at <= to } ?: break
                scheduled.remove(next)
                now = next.at
                next.task.run()
            }
            now = to
        }
        queue.request()
        advance(50); queue.request()
        advance(100); queue.request()
        advance(120)
        check(starts.size == 1 && starts.single().first == 120L) { "Events postponed the first deadline" }
        val token = starts.single().second
        repeat(100) { queue.request() }
        advance(1000)
        check(starts.size == 1 && queue.running && !queue.pending) { "Concurrent refreshes were queued" }
        check(queue.revision == token) { "An ordinary event cancelled a publishable snapshot" }
        queue.complete()
        advance(1120)
        check(starts.size == 2)
        queue.request(0, invalidate = true)
        check(queue.revision != starts.last().second) { "Settings did not invalidate the old snapshot" }
        queue.cancel()
        queue.request(0)
        advance(2000)
        check(starts.size == 2) { "Reconnect overlapped the old worker" }
        queue.complete()
        advance(2120)
        check(starts.size == 3 && starts.last().second == queue.revision)
        queue.complete()
        queue.request()
        queue.cancel()
        advance(3000)
        check(starts.size == 3 && !queue.running && !queue.pending)
    }

    private fun checkOptimizedRendering() {
        val previous = WidgetStyle.read(settings)
        try {
            settings.contentMode = 0
            settings.compactMode = false
            settings.widgetScale = 1
            settings.maxTextLines = 2

            settings.musicPillEnabled = true
            settings.overflowBadgePosition = 1
            val picture = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(0xffaabbcc.toInt()) }
            val cards = (1..14).map { card("optimized-$it").copy(previewImage = picture, senderImage = picture) }
            val music = MusicTrack("player", "Track", "Artist", picture)
            fun key() = WidgetUpdateKey.create(isolated, cards, music, settings, 360, 4000, true)
            val originalKey = key()
            check(originalKey == key())
            picture.eraseColor(0xff112233.toInt())
            check(originalKey != key()) { "Mutated pixels did not invalidate the widget" }
            val beforeSettings = key()
            settings.maxTextLines = 3
            check(beforeSettings != key())
            settings.maxTextLines = 2

            settings.contentMode = 2
            val appOnly = key()
            val hiddenChanges = cards.map { it.copy(title = "Hidden title", text = "Hidden text", senderImage = null) }
            check(appOnly == WidgetUpdateKey.create(isolated, hiddenChanges, music.copy(title = "Hidden track"),
                settings, 360, 4000, true)) { "Hidden content invalidated an app-only widget" }
            settings.contentMode = 0

            WidgetLayout.clearCache()
            val first = WidgetRenderModel.build(cards, settings, music, 360, 4000, isolated)
            val measured = WidgetLayout.measurementCount
            check(first == WidgetRenderModel.build(cards, settings, music, 360, 4000, isolated))
            check(WidgetLayout.measurementCount == measured) { "Unchanged rows were measured again" }
            WidgetRenderModel.build(cards, settings, music, 300, 4000, isolated)
            check(WidgetLayout.measurementCount > measured) { "Width change reused stale geometry" }
            val beforeFont = WidgetLayout.measurementCount
            WidgetRenderModel.build(cards, settings, music, 360, 4000, fontContext(1.6f))
            check(WidgetLayout.measurementCount > beforeFont) { "Font scale reused stale geometry" }
            val beforeLines = WidgetLayout.measurementCount
            settings.maxTextLines = 3
            WidgetRenderModel.build(cards, settings, music, 360, 4000, isolated)
            check(WidgetLayout.measurementCount > beforeLines) { "Text line setting reused stale geometry" }
            settings.maxTextLines = 2

            fun views(items: List<NotificationCard>, track: MusicTrack? = music) =
                WidgetRenderer.createViews(isolated, items, settings, track, 1f, 360, 4000)
            val root = views(cards).apply(isolated, FrameLayout(isolated))
            WidgetRenderer.createViews(isolated, cards, settings, music, 1f, 360, 4000, true).reapply(isolated, root)
            check(root.findViewById<View>(R.id.widget_content).visibility == View.INVISIBLE)
            check(root.findViewById<View>(R.id.widget_overflow_row).visibility == View.GONE)
            check(root.findViewById<android.view.ViewGroup>(R.id.widget_notification_container).childCount == 0) { "Hidden widget retained rows" }
            views(cards).reapply(isolated, root)
            check(root.findViewById<View>(R.id.widget_content).visibility == View.VISIBLE)
            check(root.findViewById<View>(R.id.widget_overflow_row).visibility == View.VISIBLE)
            views(listOf(cards.first().copy(previewImage = null, senderImage = null)), null).reapply(isolated, root)
            check(root.findViewById<android.widget.ImageView>(R.id.card_image).drawable == null) { "Removed attachment remained in the ImageView" }
            check(root.findViewById<android.widget.ImageView>(R.id.app_icon_badge).drawable == null)
            check(root.findViewById<android.widget.ImageView>(R.id.music_art).drawable == null)
            check(root.findViewById<android.view.ViewGroup>(R.id.widget_notification_container).childCount == 1)
            views(emptyList(), null).reapply(isolated, root)
            check(root.findViewById<View>(R.id.avatar_main) == null)
            views(emptyList(), null).reapply(isolated, root)
            check(root.findViewById<View>(R.id.widget_overflow_row).visibility == View.GONE)
        } finally {
            settings.contentMode = previous.contentMode
            settings.compactMode = previous.compact
            settings.widgetScale = previous.scale
            settings.maxTextLines = previous.lines
            settings.musicPillEnabled = previous.music
            settings.overflowBadgePosition = previous.overflowPosition
            WidgetLayout.clearCache()
        }
    }

    private fun checkPreviewUpdates(activity: Activity) {
        val type = MainActivity::class.java
        val select = type.getDeclaredMethod("selectTab", Int::class.javaPrimitiveType).apply { isAccessible = true }
        val mode = type.getDeclaredField("previewMode").apply { isAccessible = true }
        val tab = type.getDeclaredField("selectedTab").apply { isAccessible = true }
        val count = type.getDeclaredField("previewRenderCount").apply { isAccessible = true }
        val oldSnapshot = CardState.value
        val oldMode = mode.getInt(activity)
        val oldTab = tab.getInt(activity)
        try {
            mode.setInt(activity, 1)
            select.invoke(activity, 0)
            val snapshot = CardsSnapshot(cards = listOf(card("preview-refresh")), connection = ConnectionState.CONNECTED)
            CardState.publish(snapshot)
            val visibleCount = count.getInt(activity)
            check(activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
            CardState.publish(snapshot.copy(updatedAt = 100))
            check(count.getInt(activity) == visibleCount) { "Timestamp-only update rebuilt preview" }
            select.invoke(activity, 1)
            CardState.publish(snapshot.copy(cards = listOf(card("new-preview").copy(text = "Latest text"))))
            check(count.getInt(activity) == visibleCount) { "Hidden preview was rebuilt" }
            select.invoke(activity, 0)
            check(count.getInt(activity) == visibleCount + 1) { "Returning to preview did not show latest snapshot" }
        } finally {
            mode.setInt(activity, oldMode)
            type.getDeclaredMethod("updatePreviewSecurity").apply { isAccessible = true }.invoke(activity)
            CardState.publish(oldSnapshot)
            select.invoke(activity, oldTab)
        }
    }

    private fun checkCustomSettingsUi(activity: Activity) {
        val type = MainActivity::class.java
        val prefsField = type.getDeclaredField("settings").apply { isAccessible = true }
        val originalPrefs = prefsField.get(activity)
        val originalSnapshot = CardState.value
        val refresh = type.getDeclaredMethod("updateContentControls").apply { isAccessible = true }
        val select = type.getDeclaredMethod("selectTab", Int::class.javaPrimitiveType).apply { isAccessible = true }
        try {
            // Exercise real controls using isolated preferences; user settings stay intact.
            prefsField.set(activity, settings)
            settings.contentMode = 0
            settings.compactMode = false
            select.invoke(activity, 0)
            val root = activity.window.decorView
            val experimental = root.findViewWithTag<android.widget.LinearLayout>("experimental_settings")
            val experimentalBody = root.findViewWithTag<View>("experimental_content")
            val experimentalHeader = root.findViewWithTag<View>("experimental_header")
            val groups = experimental.parent as android.view.ViewGroup
            check(groups.getChildAt(groups.childCount - 1) === experimental) { "Experimental is not the last Widget block" }
            check(experimentalBody.visibility == View.GONE) { "Experimental must start collapsed" }
            val beforeExpansion = WidgetStyle.read(settings)
            val rendersBeforeExpansion = CustomNotificationSnapshot.stats.attempts
            experimentalHeader.performClick()
            check(experimentalBody.visibility == View.VISIBLE)
            check(WidgetStyle.read(settings) == beforeExpansion)
            check(CustomNotificationSnapshot.stats.attempts == rendersBeforeExpansion)
            val card = root.findViewWithTag<android.widget.LinearLayout>("custom_notification_settings")
            check(card != null)
            val parent = card.parent as android.view.ViewGroup
            check(parent.getChildAt(parent.childCount - 1) === card) { "Custom settings are not the last Widget block" }
            val toggleRow = card.getChildAt(0) as android.view.ViewGroup
            val toggle = toggleRow.getChildAt(1) as OneUiSwitch
            val choices = type.getDeclaredField("customScaleChoices").apply { isAccessible = true }.get(activity) as android.view.ViewGroup
            fun choice(index: Int) = choices.getChildAt(index)
            settings.customNotificationsEnabled = true
            toggle.isChecked = true
            refresh.invoke(activity)
            check(activity.getString(R.string.custom_notifications_scale_default) == "Default")
            val hideRow = card.findViewWithTag<android.view.ViewGroup>("original_layout_hide_icon")
            val hideToggle = hideRow.getChildAt(1) as OneUiSwitch
            check(!hideToggle.isChecked)
            hideToggle.isChecked = true
            check(settings.customHideAppIcon)
            hideToggle.isChecked = false
            check(!settings.customHideAppIcon)
            choice(3).performClick()
            check(settings.customNotificationScale == 2)
            toggle.isChecked = false
            check(!settings.customNotificationsEnabled && (0..3).none { choice(it).isEnabled })
            check(!hideToggle.isEnabled)
            toggle.isChecked = true
            check(settings.customNotificationsEnabled && (0..3).all { choice(it).isEnabled })
            choice(0).performClick()
            check(settings.customNotificationScale == -1)
            settings.compactMode = true
            refresh.invoke(activity)
            check((0..3).none { choice(it).isEnabled })
            settings.compactMode = false
            toggle.isChecked = false
            refresh.invoke(activity)
            check(!settings.customNotificationsEnabled)
            val help = root.findViewWithTag<View>("original_notification_layout_heading").findViewWithTag<View>("settings_help")
            val beforeHelp = CustomNotificationSnapshot.stats.attempts
            help.performClick()
            val dialog = type.getDeclaredField("originalLayoutHelpDialog").apply { isAccessible = true }.get(activity) as android.app.Dialog
            check(dialog.isShowing && !settings.customNotificationsEnabled)
            val helpRoot = dialog.window!!.decorView
            val helpWidth = dialog.window!!.attributes.width
            val helpHeight = dialog.window!!.attributes.height
            helpRoot.measure(View.MeasureSpec.makeMeasureSpec(helpWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(helpHeight, View.MeasureSpec.EXACTLY))
            helpRoot.layout(0, 0, helpWidth, helpHeight)
            val image = helpRoot.findViewWithTag<android.widget.ImageView>("original_layout_help_image")
            check(image.drawable is android.graphics.drawable.BitmapDrawable)
            check(CustomNotificationSnapshot.stats.attempts == beforeHelp) { "Help rendered a personal notification" }
            val helpScreenshot = Bitmap.createBitmap(helpWidth, helpHeight, Bitmap.Config.ARGB_8888)
            helpRoot.draw(Canvas(helpScreenshot))
            File(targetContext.cacheDir, "original-layout-help.png").outputStream().use {
                helpScreenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            helpScreenshot.recycle()
            helpRoot.findViewWithTag<View>("original_layout_help_close").performClick()
            check(!dialog.isShowing)
            val width = root.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels
            val height = root.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
            fun capture(name: String) {
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, height)
                val title = root.findViewWithTag<TextView>("experimental_title")
                val flask = root.findViewWithTag<View>("experimental_flask")
                val glyphs = android.graphics.Rect()
                title.paint.getTextBounds(title.text.toString(), 0, title.text.length, glyphs)
                val textCentre = title.top + title.baseline + glyphs.exactCenterY()
                val iconCentre = flask.top + flask.translationY + flask.height / 2f
                if (experimentalBody.visibility == View.VISIBLE) {
                    check(kotlin.math.abs(textCentre - iconCentre) <= 1f) { "Flask is not centred with the title" }
                }
                var ancestor: android.view.ViewParent? = experimental.parent
                while (ancestor != null) {
                    if (ancestor is android.widget.ScrollView) ancestor.scrollTo(0, ancestor.getChildAt(0).height)
                    ancestor = ancestor.parent
                }
                toggle.jumpDrawablesToCurrentState()
                val screenshot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(screenshot))
                File(targetContext.cacheDir, name).outputStream().use {
                    screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                screenshot.recycle()
            }
            capture("experimental-settings-expanded.png")
            val beforeCollapse = WidgetStyle.read(settings)
            val rendersBeforeCollapse = CustomNotificationSnapshot.stats.attempts
            experimentalHeader.performClick()
            check(experimentalBody.visibility == View.GONE)
            check(WidgetStyle.read(settings) == beforeCollapse) { "Collapsing Experimental changed feature settings" }
            check(CustomNotificationSnapshot.stats.attempts == rendersBeforeCollapse)
            capture("experimental-settings-collapsed.png")
            experimentalHeader.performClick()
            check(experimentalBody.visibility == View.VISIBLE)
            check(settings.customNotificationScale == -1 && !settings.customNotificationsEnabled)
        } finally {
            prefsField.set(activity, originalPrefs)
            CardState.publish(originalSnapshot)
        }
    }

    private fun checkLocalization() {
        fun localized(language: String): Context {
            val config = android.content.res.Configuration(isolated.resources.configuration)
            config.setLocale(java.util.Locale.forLanguageTag(language))
            return isolated.createConfigurationContext(config)
        }
        // The interface and demo content stay in English on non-English devices.
        for (language in listOf("en", "ru", "de", "ar")) {
            val context = localized(language)
            check(context.getString(R.string.preview_title) == "Preview")
            check(context.getString(R.string.localized_073) == "2 new messages")
            check(context.getString(R.string.localized_079) == "Calendar")
            val summary = context.getString(R.string.filter_summary, 2, 3)
            check(summary.startsWith("Blocked: ") && summary.contains(" · Showing: "))
        }
    }

    private fun checkPickerPreview() {
        check(WidgetRenderer.sizeFor(android.os.Bundle()) == (398 to 289))
        val preview = android.widget.RemoteViews(isolated.packageName, R.layout.widget_picker_preview)
            .apply(isolated, FrameLayout(isolated))
        check(preview.findViewById<View>(R.id.music_pill).visibility == View.VISIBLE)
        check(preview.findViewById<TextView>(R.id.music_title).text == isolated.getString(R.string.demo_music_title))
        for (id in listOf(R.id.picker_demo_row_0, R.id.picker_demo_row_1, R.id.picker_demo_row_2, R.id.picker_demo_row_3)) {
            check(preview.findViewById<View>(id).visibility == View.VISIBLE)
        }
        val density = isolated.resources.displayMetrics.density
        preview.measure(View.MeasureSpec.makeMeasureSpec((398 * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((289 * density).toInt(), View.MeasureSpec.EXACTLY))
        preview.layout(0, 0, preview.measuredWidth, preview.measuredHeight)
        check(preview.findViewById<View>(R.id.picker_demo_row_3).bottom <= preview.height) { "Picker preview is clipped" }
        if (pickerOnly) {
            val bitmap = Bitmap.createBitmap(preview.width, preview.height, Bitmap.Config.ARGB_8888)
            preview.draw(Canvas(bitmap))
            File(targetContext.cacheDir, "picker-preview.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private fun checkScreenVisibilitySetting() {
        check(!settings.showWhenScreenOn)
        val previousMusic = settings.musicPillEnabled
        settings.musicPillEnabled = true
        val cards = (1..14).map { card(it.toString()).copy(title = "Card $it", postTime = 0) }
        val music = MusicTrack("player", "Track", "Artist", null)
        fun render(interactive: Boolean) = WidgetRenderer.createViews(isolated, cards, settings, music,
            1f, 360, 4000, interactive).apply(isolated, FrameLayout(isolated))
        var root = render(true)
        check(root.findViewById<View>(R.id.widget_content).visibility == View.INVISIBLE)
        check(root.findViewById<View>(R.id.widget_overflow_row).visibility == View.GONE)
        settings.showWhenScreenOn = true
        check(SettingsRepository(isolated).showWhenScreenOn)
        root = render(true)
        check(root.findViewById<View>(R.id.widget_content).visibility == View.VISIBLE)
        check(root.findViewById<View>(R.id.music_pill).visibility == View.VISIBLE)
        check(root.findViewById<View>(R.id.card_shell).visibility == View.VISIBLE)
        check(root.findViewById<View>(R.id.widget_overflow_row).visibility == View.VISIBLE)
        settings.showWhenScreenOn = false
        check(render(false).findViewById<View>(R.id.widget_content).visibility == View.VISIBLE)
        settings.musicPillEnabled = previousMusic
    }

    private fun checkDemoAvatar() {
        val avatar = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        isolated.getDrawable(R.drawable.demo_person_avatar)!!.apply {
            setBounds(0, 0, 64, 64)
            draw(Canvas(avatar))
        }
        val sample = card("telegram").copy(packageName = "org.telegram.messenger", senderImage = avatar)
        fun render() = WidgetRenderer.createViews(isolated, listOf(sample), settings, null, 1f, 360, 400)
            .apply(isolated, FrameLayout(isolated))
        settings.compactMode = false
        val badge = render().findViewById<View>(R.id.app_icon_badge_frame)
        check(badge.visibility == View.VISIBLE)
        check((badge.background as android.graphics.drawable.ColorDrawable).color == android.graphics.Color.TRANSPARENT)
        check(badge.paddingLeft == 0 && badge.paddingRight == 0)
        settings.compactMode = true
        check(render().findViewById<View>(R.id.app_icon_badge_frame).visibility == View.GONE)
        settings.compactMode = false
        avatar.recycle()
    }

    private fun checkGroupedCardLayout() {
        val avatar = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.MAGENTA) }
        val grouped = card("grouped").copy(senderImage = avatar, groupCount = 2, isCollapsedGroup = true)
        fun views(item: NotificationCard) = WidgetRenderer.createViews(isolated, listOf(item), settings, null, 1f, 360, 400)
        settings.compactMode = false
        val root = views(grouped).apply(isolated, FrameLayout(isolated))
        check(root.findViewById<View>(R.id.app_icon_badge_frame).visibility == View.GONE)
        check(root.findViewById<View>(R.id.card_author_count).visibility == View.GONE)
        val image = root.findViewById<android.widget.ImageView>(R.id.card_group_thumbnail)
        check(image.visibility == View.VISIBLE)
        check((image.drawable as android.graphics.drawable.BitmapDrawable).bitmap.getPixel(32, 32) == android.graphics.Color.MAGENTA)
        check(root.findViewById<TextView>(R.id.card_group_count_right).text == "2")
        for (width in listOf(180, 360, 430)) {
            var expectedPositions: List<Int>? = null
            for (count in listOf(2, 19, 123)) {
            val item = grouped.copy(senderName = "A very long notification title that should fit", groupCount = count)
            val view = WidgetRenderer.createViews(isolated, listOf(item), settings, null, 1f, width, 400)
                .apply(isolated, FrameLayout(isolated))
            val density = isolated.resources.displayMetrics.density
            view.measure(View.MeasureSpec.makeMeasureSpec((width * density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val shell = view.findViewById<android.view.ViewGroup>(R.id.card_shell)
            val column = view.findViewById<View>(R.id.card_content_column)
            val thumb = view.findViewById<View>(R.id.card_group_thumbnail)
            val counter = view.findViewById<View>(R.id.card_group_count_right)
            check(column.right <= thumb.left && thumb.right <= counter.left && counter.right <= shell.width) {
                "Grouped card content overlaps or is clipped: width=$width count=$count"
            }
            val positions = listOf(thumb.left, thumb.right, counter.left, counter.right)
            if (expectedPositions == null) expectedPositions = positions
            else check(positions == expectedPositions) { "Thumbnail or counter shifted: width=$width count=$count" }
            check((counter as TextView).gravity and android.view.Gravity.HORIZONTAL_GRAVITY_MASK == android.view.Gravity.CENTER_HORIZONTAL)
            }
        }
        settings.compactMode = true
        views(grouped).reapply(isolated, root)
        check(image.visibility == View.GONE)
        check(root.findViewById<View>(R.id.card_group_count_right).visibility == View.VISIBLE)
        settings.compactMode = false
        views(grouped.copy(groupCount = 1, isCollapsedGroup = false)).reapply(isolated, root)
        check(root.findViewById<View>(R.id.card_group_count_right).visibility == View.GONE)
        check(root.findViewById<View>(R.id.app_icon_badge_frame).visibility == View.VISIBLE)
        avatar.recycle()
    }

    private fun checkConversationTail() {
        settings.contentMode = 0
        val messages = "Old message\n" + "A long message that wraps across multiple lines ".repeat(4) + "LATEST"
        for (fontScale in listOf(1f, 1.5f)) for (width in listOf(180, 360, 430)) for (lines in 2..3) {
            val context = fontContext(fontScale)
            settings.maxTextLines = lines
            val sample = card("conversation").copy(text = messages, isConversation = true, groupCount = 3)
            val view = WidgetRenderer.createViews(context, listOf(sample), settings, null, 1f, width, 1000)
                .apply(context, FrameLayout(context))
            view.measure(View.MeasureSpec.makeMeasureSpec((width * context.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val body = view.findViewById<TextView>(R.id.card_text)
            check(body.text.toString().endsWith("LATEST"))
            check(!body.text.toString().contains("Old message"))
            check(body.layout.lineCount <= lines && body.layout.getEllipsisCount(body.layout.lineCount - 1) == 0) {
                "Latest text clipped: width=$width font=$fontScale lines=$lines"
            }
            val nonConversation = sample.copy(isConversation = false)
            val ordinary = WidgetRenderer.createViews(context, listOf(nonConversation), settings, null, 1f, width, 1000)
                .apply(context, FrameLayout(context)).findViewById<TextView>(R.id.card_text)
            check(ordinary.text.toString() == messages)
        }
        settings.maxTextLines = 2
        val chat = card("group-chat").copy(
            senderName = "Alex", conversationTitle = "Team channel", title = "",
            text = "Latest message in the group chat", isConversation = true
        )
        val preview = WidgetRenderer.createViews(isolated, listOf(chat), settings, null, 1f, 360, 1000)
            .apply(isolated, FrameLayout(isolated))
        check(preview.findViewById<TextView>(R.id.app_name).text.toString() == "Team channel")
        check(preview.findViewById<TextView>(R.id.card_title).text.toString() == "Alex")
        check(preview.findViewById<TextView>(R.id.card_text).maxLines == 1)
        check(NotificationPrivacy.redact(chat, 1).conversationTitle == null)
    }

    private fun checkNavigationBackdrop(activity: Activity) {
        lateinit var pages: List<View>
        lateinit var scroll: android.widget.ScrollView
        lateinit var backdrop: NavigationBackdrop
        var originalVisibility = emptyList<Int>()
        var originalScroll = 0
        onMain {
            @Suppress("UNCHECKED_CAST")
            pages = MainActivity::class.java.getDeclaredField("tabPages").apply { isAccessible = true }.get(activity) as List<View>
            originalVisibility = pages.map { it.visibility }
            pages.forEachIndexed { index, view -> view.visibility = if (index == 0) View.VISIBLE else View.GONE }
            scroll = settingsScroll(pages[0])
            originalScroll = scroll.scrollY
            scroll.scrollTo(0, 0)
            fun find(view: View): NavigationBackdrop? {
                if (view is NavigationBackdrop) return view
                if (view is android.view.ViewGroup) for (index in 0 until view.childCount) {
                    find(view.getChildAt(index))?.let { return it }
                }
                return null
            }
            backdrop = checkNotNull(find(activity.window.decorView))
        }
        fun renderedFrame() {
            val ready = java.util.concurrent.CountDownLatch(1)
            onMain {
                val decor = activity.window.decorView
                // Animation callbacks precede drawing. PixelCopy needs a committed frame.
                decor.viewTreeObserver.registerFrameCommitCallback { ready.countDown() }
                decor.invalidate()
            }
            check(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "Window did not commit a frame" }
        }
        fun pixels(): IntArray {
            var result = IntArray(0)
            onMain {
                val bitmap = NavigationBackdrop::class.java.getDeclaredField("snapshot").apply { isAccessible = true }.get(backdrop) as? Bitmap
                checkNotNull(bitmap) { "Navigation backdrop has no captured page" }
                result = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(result, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            }
            return result
        }
        renderedFrame()
        val before = pixels()
        onMain { scroll.scrollTo(0, (160 * activity.resources.displayMetrics.density).toInt()) }
        renderedFrame()
        val changed = !before.contentEquals(pixels())

        // PixelCopy includes GPU RenderEffect; Canvas screenshots do not.
        lateinit var screenshot: Bitmap
        onMain { screenshot = Bitmap.createBitmap(activity.window.decorView.width, activity.window.decorView.height, Bitmap.Config.ARGB_8888) }
        val copied = java.util.concurrent.CountDownLatch(1)
        var status = -1
        onMain {
            android.view.PixelCopy.request(activity.window, screenshot, { status = it; copied.countDown() },
                android.os.Handler(android.os.Looper.getMainLooper()))
        }
        check(copied.await(5, java.util.concurrent.TimeUnit.SECONDS) && status == android.view.PixelCopy.SUCCESS) {
            "Could not capture hardware navigation backdrop: $status"
        }
        val mode = if (pages[0] is android.widget.ScrollView) "narrow" else "wide"
        File(targetContext.cacheDir, "audit-blur-$mode.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        screenshot.recycle()
        check(changed) { "Widget backdrop did not update after scrolling its settings pane: scroll=${scroll.scrollY}, mode=$mode" }
        onMain {
            scroll.scrollTo(0, originalScroll)
            pages.forEachIndexed { index, view -> view.visibility = originalVisibility[index] }
        }
        renderedFrame()
    }

    private fun settingsScroll(page: View): android.widget.ScrollView =
        if (page is android.widget.ScrollView) page
        else (page as android.widget.LinearLayout).getChildAt(1) as android.widget.ScrollView

    private fun captureLightTheme() {
        val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("regression_light_theme", true))
        waitForIdleSync()
        onMain {
            check(activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                android.content.res.Configuration.UI_MODE_NIGHT_NO)
            val toggle = OneUiSwitch(activity)
            var changes = 0
            toggle.setOnCheckedChangeListener { _, _ -> changes++ }
            toggle.isChecked = true
            check(toggle.isChecked)
            toggle.isChecked = false
            check(!toggle.isChecked && changes == 2)
            val root = activity.window.decorView
            if (root.width > 0 && root.height > 0) {
                fun layout() {
                    root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                }
                @Suppress("UNCHECKED_CAST")
                val pages = MainActivity::class.java.getDeclaredField("tabPages").apply { isAccessible = true }.get(activity) as List<View>
                pages.forEachIndexed { i, page -> page.visibility = if (i == 0) View.VISIBLE else View.GONE }
                MainActivity::class.java.getDeclaredField("previewMode").apply { isAccessible = true }.set(activity, 0)
                MainActivity::class.java.getDeclaredMethod("updatePreviewModeButtons").apply { isAccessible = true }.invoke(activity)
                MainActivity::class.java.getDeclaredMethod("renderPreview").apply { isAccessible = true }.invoke(activity)
                layout()
                settingsScroll(pages[0]).scrollTo(0, pages[0].height)
                layout()
                val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                File(targetContext.cacheDir, "audit-light.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            activity.finish()
        }
        waitForIdleSync()
    }

    private fun card(key: String, ongoing: Boolean = false) =
        NotificationCard(key, "com.example.test", "App", "Same name", "Title", "Message text",
            key.hashCode().toLong(), ongoing, null, null)

    @Suppress("DEPRECATION")
    private fun checkSystemNotificationUsers() {
        val listener = NotificationListener()
        val notification = android.app.Notification.Builder(isolated, "regression")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .build()
        fun user(id: Int): android.os.UserHandle = android.os.Parcel.obtain().let { parcel ->
            try {
                parcel.writeInt(id)
                parcel.setDataPosition(0)
                android.os.UserHandle.CREATOR.createFromParcel(parcel)
            } finally {
                parcel.recycle()
            }
        }
        fun notice(uid: Int, user: android.os.UserHandle) =
            android.service.notification.StatusBarNotification(
                "android", "android", 62, null, uid, 0, 0, notification, user, 0L)
        val systemUid = android.os.Process.SYSTEM_UID
        val ownUid = android.os.Process.myUid()
        check(listener.isVisibleNotificationUser(notice(ownUid, android.os.Process.myUserHandle())))
        check(listener.isVisibleNotificationUser(notice(systemUid, user(-1))))
        check(!listener.isVisibleNotificationUser(notice(ownUid, user(-1))))
        val currentUserId = notice(ownUid, android.os.Process.myUserHandle()).userId
        check(!listener.isVisibleNotificationUser(notice(systemUid, user(currentUserId + 1))))
    }

    private fun checkPassiveServices() {
        val listener = NotificationListener()
        val notification = android.app.Notification.Builder(isolated, "regression")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setCategory(android.app.Notification.CATEGORY_SERVICE)
            .build()
        val low = android.app.NotificationManager.IMPORTANCE_LOW
        check(!listener.isPassiveServiceNotification(notification, low))
        notification.flags = android.app.Notification.FLAG_FOREGROUND_SERVICE
        check(listener.isPassiveServiceNotification(notification, low))
        check(!listener.isPassiveServiceNotification(notification, android.app.NotificationManager.IMPORTANCE_DEFAULT))
        notification.extras.putBoolean(android.app.Notification.EXTRA_PROGRESS_INDETERMINATE, true)
        check(!listener.isPassiveServiceNotification(notification, low))
        notification.extras.remove(android.app.Notification.EXTRA_PROGRESS_INDETERMINATE)
        notification.extras.putInt(android.app.Notification.EXTRA_PROGRESS_MAX, 100)
        check(!listener.isPassiveServiceNotification(notification, low))
        notification.extras.remove(android.app.Notification.EXTRA_PROGRESS_MAX)
        notification.category = android.app.Notification.CATEGORY_NAVIGATION
        check(!listener.isPassiveServiceNotification(notification, low))
    }

    private fun checkGrouping() {
        // Matching authors alone must not merge unrelated notifications.
        val unidentified = listOf(card("1"), card("2"))
        check(CardGrouper.prepare(unidentified, 0).size == 2)
        val differentApps = listOf(card("1"), card("2").copy(packageName = "another.app"))
        check(CardGrouper.prepare(differentApps, 0).size == 2)
        val mixed = listOf(card("regular"), card("permanent1", true), card("permanent2", true))
        check(CardGrouper.prepare(mixed, 0).size == 3)
        check(CardGrouper.prepare(mixed, 1).single().key == "regular")
        check(CardGrouper.prepare(mixed, 2).single { it.isOngoingGroup }.groupCount == 2)
        val ranked = listOf(
            card("regular-top").copy(systemRank = 0),
            card("permanent-middle", true).copy(systemRank = 1),
            card("regular-bottom").copy(systemRank = 2),
            card("permanent-bottom", true).copy(systemRank = 3)
        )
        check(CardGrouper.prepare(ranked.reversed(), 0).map { it.key } == ranked.map { it.key })
        val rankedGroup = CardGrouper.prepare(ranked.reversed(), 2)
        check(rankedGroup.map { it.systemRank } == listOf(0, 1, 2))
        check(rankedGroup[1].isOngoingGroup)
        val emailGroup = listOf(
            card("older-email").copy(systemRank = 0, postTime = 300, sortTime = 100, systemGroupKey = "mail"),
            card("newer-email").copy(systemRank = 1, postTime = 200, sortTime = 200, systemGroupKey = "mail"),
            card("test-notification").copy(systemRank = 2, postTime = 100, sortTime = 250)
        )
        check(CardGrouper.prepare(emailGroup, 0).first().key == "older-email")
        val timeOrdered = CardGrouper.prepare(emailGroup, 0, sortByTime = true)
        check(timeOrdered.first().key == "test-notification")
        check(timeOrdered.last().sortTime == 200L)

        val system = listOf(card("summary").copy(systemGroupKey = "g", isSystemGroupSummary = true),
            card("child1").copy(systemGroupKey = "g"), card("child2").copy(systemGroupKey = "g"))
        check(CardGrouper.prepare(system, 0).single().groupCount == 2)
        // Auto-group summaries are often ongoing even for dismissible messages.
        val autoGroup = system.map { if (it.isSystemGroupSummary) it.copy(ongoing = true) else it }
        val messages = CardGrouper.prepare(autoGroup, 1)
        check(messages.single().groupCount == 2)
        check(!messages.single().ongoing)
        check(messages.single().text.contains("Message text"))
        // A permanent item in the same system group must not promote ordinary items.
        val mixedGroup = autoGroup.map { if (it.key == "child2") it.copy(ongoing = true) else it }
        val hidePermanent = CardGrouper.prepare(mixedGroup, 1)
        check(hidePermanent.single().key == "child1")
        check(hidePermanent.single().groupCount == 1)
        val showPermanent = CardGrouper.prepare(mixedGroup, 0)
        check(showPermanent.size == 2)
        check(showPermanent.count { it.ongoing } == 1)
        val groupPermanent = CardGrouper.prepare(mixedGroup, 2)
        check(groupPermanent.size == 2)
        check(groupPermanent.single { !it.ongoing }.key == "child1")
        // Missing summaries and standalone notifications must remain visible.
        val withoutSummary = CardGrouper.prepare(system.drop(1).mapIndexed { index, item ->
            item.copy(postTime = index.toLong(), text = "message $index")
        }, 1)
        check(withoutSummary.size == 1 && withoutSummary.single().groupCount == 2)
        check(withoutSummary.single().text == "message 1")
        check(CardGrouper.prepare(system.drop(1).mapIndexed { index, item ->
            item.copy(systemGroupKey = "conversation$index")
        }, 1).size == 2)
        val bundled = "system:instagram:auto-group"
        val aKey = NotificationGrouping.groupKey(true, "shortcut-a", bundled, true)
        val bKey = NotificationGrouping.groupKey(true, "shortcut-b", bundled, true)
        check(aKey != bKey)
        check(NotificationGrouping.groupKey(true, null, bundled, true) == null)
        val chats = listOf(card("chat-a"), card("chat-b")).mapIndexed { index, item ->
            item.copy(isConversation = true, systemGroupKey = if (index == 0) aKey else bKey)
        }
        check(CardGrouper.prepare(chats, 1).size == 2)
        val sameChat = CardGrouper.prepare(chats.map { it.copy(systemGroupKey = aKey) }, 1).single()
        check(sameChat.groupCount == 2 && !sameChat.isCollapsedGroup)
        // Slack supplies a workspace group for children with distinct channel shortcuts.
        val workspaceChats = chats.map { chat ->
            chat.copy(systemGroupKey = NotificationGrouping.groupKey(true, chat.key, bundled, true,
                appGroup = "workspace"))
        }
        val workspace = CardGrouper.prepare(workspaceChats, 1).single()
        check(workspace.groupCount == 2)
        val workspaceSummary = card("workspace-summary").copy(isSystemGroupSummary = true,
            systemGroupKey = NotificationGrouping.groupKey(true, null, bundled, true, appGroup = "workspace"))
        check(CardGrouper.prepare(workspaceChats + workspaceSummary, 1).single() == workspace)

        check(NotificationGrouping.groupKey(false, "photo-group", "photos-system-group", true) == "photos-system-group")
        check(CardGrouper.prepare(listOf(card("standalone")), 1).size == 1)
    }

    private fun fontContext(fontScale: Float): Context {
        val config = android.content.res.Configuration(isolated.resources.configuration).apply {
            this.fontScale = fontScale
        }
        return object : ContextWrapper(isolated.createConfigurationContext(config)) {
            override fun getSharedPreferences(name: String, mode: Int) = isolated.getSharedPreferences(name, mode)
        }
    }

    private fun checkEditorPreview() {
        check(!EditorPreviewProvider.isEditorCaller(isolated, android.os.Process.myUid()))
        val editorUid = runCatching {
            isolated.packageManager.getApplicationInfo("com.samsung.android.app.dressroom", 0).uid
        }.getOrNull()
        if (editorUid != null) check(EditorPreviewProvider.isEditorCaller(isolated, editorUid))
        else check(!EditorPreviewProvider.isEditorCaller(isolated, 1000))
        val oldPosition = settings.overflowBadgePosition
        val oldMode = settings.contentMode
        val oldBlocked = settings.blockedPackages
        try {
            settings.contentMode = 0
            settings.blockedPackages = emptySet()
            val badges = listOf(R.id.widget_overflow_left, R.id.widget_overflow_center, R.id.widget_overflow_right)
            for (position in 0..2) {
                settings.overflowBadgePosition = position
                val small = EditorPreviewProvider.demoViews(isolated, 398, 160).apply(isolated, FrameLayout(isolated))
                check(small.findViewById<View>(R.id.widget_overflow_row).visibility == View.VISIBLE)
                for ((index, id) in badges.withIndex()) {
                    val badge = small.findViewById<TextView>(id)
                    check((badge.visibility == View.VISIBLE) == (index == position))
                    if (index == position) check(badge.text.startsWith("+"))
                }
                val large = EditorPreviewProvider.demoViews(isolated, 398, 2000).apply(isolated, FrameLayout(isolated))
                check(large.findViewById<View>(R.id.widget_overflow_row).visibility == View.GONE)
            }
        } finally {
            settings.overflowBadgePosition = oldPosition
            settings.contentMode = oldMode
            settings.blockedPackages = oldBlocked
        }
        val demo = EditorPreviewProvider.render(isolated, 600, 430, true)
        val pixels = IntArray(demo.width * demo.height)
        demo.getPixels(pixels, 0, demo.width, 0, 0, demo.width, demo.height)
        check(pixels.any { it ushr 24 != 0 }) { "Editor demo is empty" }
        demo.recycle()
        val uri = EditorPreviewProvider.uri(isolated, 600, 430)
        val live = isolated.contentResolver.openInputStream(uri).use { android.graphics.BitmapFactory.decodeStream(it) }
        checkNotNull(live)
        check(live.width == 1 && live.height == 1 && live.getPixel(0, 0) == 0) {
            "Non-editor caller received preview pixels"
        }
        live.recycle()
        check(runCatching {
            isolated.contentResolver.openInputStream(uri.buildUpon().appendQueryParameter("unused", "safe").path("unknown").build())?.close()
        }.isFailure)
    }

    private fun checkRendering() {
        settings.contentMode = 0
        settings.musicPillEnabled = true
        settings.ongoingMode = 0
        val cards = (1..14).map { card(it.toString()).copy(title = "Card $it", postTime = 0) }
        val music = MusicTrack("com.example.player", "Track", "Artist", null)
        fun views(list: List<NotificationCard>, track: MusicTrack? = null, interactive: Boolean = false) =
            WidgetRenderer.createViews(isolated, list, settings, track, 1f, 360, 4000, interactive)
        val iconColors = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        for (color in listOf(android.graphics.Color.RED, android.graphics.Color.GREEN, android.graphics.Color.BLUE)) {
            iconColors.eraseColor(color)
            val tint = MusicCardColor.fromIcon(iconColors)
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(tint, hsv)
            val original = FloatArray(3)
            android.graphics.Color.colorToHSV(color, original)
            check(kotlin.math.abs(hsv[0] - original[0]) < 2f)
            check(hsv[2] in .30f.. .63f && hsv[1] in .64f.. .91f)
            check(android.graphics.Color.alpha(tint) == 255)
            fun luminance(channel: Int): Double {
                val value = channel / 255.0
                return if (value <= .04045) value / 12.92 else Math.pow((value + .055) / 1.055, 2.4)
            }
            val luma = .2126 * luminance(android.graphics.Color.red(tint)) +
                .7152 * luminance(android.graphics.Color.green(tint)) +
                .0722 * luminance(android.graphics.Color.blue(tint))
            val subtitleLuma = .2126 * luminance(208) + .7152 * luminance(208) + .0722 * luminance(214)
            check((subtitleLuma + .05) / (luma + .05) >= 4.5) { "Music tint is too light for subtitle" }
        }
        iconColors.eraseColor(android.graphics.Color.WHITE)
        check(MusicCardColor.fromIcon(iconColors) == 0xD9171719.toInt())
        iconColors.recycle()
        val squareArt = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.MAGENTA)
        }
        val roundedArt = WidgetRows.roundedMusicArtwork(squareArt)
        check(roundedArt.width == roundedArt.height)
        check(roundedArt.getPixel(0, 0) == android.graphics.Color.TRANSPARENT)
        check(roundedArt.getPixel(64, 64) == android.graphics.Color.MAGENTA)
        squareArt.recycle()
        roundedArt.recycle()
        // Pausing removes the row and its reserved space; resuming restores it.
        val mediaHost = android.appwidget.AppWidgetHostView(isolated)
        for (paused in listOf(false, true, false)) {
            val track = music.copy(paused = paused)
            val model = WidgetRenderModel.build(cards, settings, track, 360, 4000, isolated)
            check((model.music == null) == paused)
            mediaHost.updateAppWidget(views(cards, track))
            check((mediaHost.findViewById<View>(R.id.music_pill).visibility == View.GONE) == paused)
            check(NotificationPrivacy(false, true, true).music(track, settings) ==
                if (paused) null else track)
        }
        val mediaNotification = android.app.Notification.Builder(isolated, "regression")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setCategory(android.app.Notification.CATEGORY_TRANSPORT).build()
        val listener = NotificationListener()
        check(listener.isMediaNotification(mediaNotification))
        check(!listener.isMediaNotification(android.app.Notification()))
        settings.musicPillEnabled = false
        for (paused in listOf(false, true)) {
            mediaHost.updateAppWidget(views(cards, music.copy(paused = paused)))
            check(mediaHost.findViewById<View>(R.id.music_pill).visibility == View.GONE)
        }
        settings.musicPillEnabled = true
        // Music and ordinary cards must share both horizontal edges at each size.
        for (compact in listOf(false, true)) {
            settings.compactMode = compact
            for (size in 0..2) {
                val scale = WidgetRows.scaleFactor(size)
                val widthDp = if (compact) 280 else 398
                val widthPx = (widthDp * isolated.resources.displayMetrics.density).toInt()
                val geometry = WidgetRenderer.createViews(isolated, cards.take(1), settings,
                    music, scale, widthDp, 289).apply(isolated, FrameLayout(isolated))
                geometry.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(759, View.MeasureSpec.EXACTLY))
                geometry.layout(0, 0, widthPx, 759)
                val pill = geometry.findViewById<View>(R.id.music_pill)
                val shell = geometry.findViewById<View>(R.id.card_shell)
                val panel = geometry.findViewById<android.view.ViewGroup>(R.id.widget_notification_container)
                val cardBounds = android.graphics.Rect(0, 0, shell.width, shell.height)
                panel.offsetDescendantRectToMyCoords(shell, cardBounds)
                val inset = (8f * scale * isolated.resources.displayMetrics.density + .5f).toInt()
                check(cardBounds.left == inset && cardBounds.top == inset &&
                    panel.width - cardBounds.right == inset && panel.height - cardBounds.bottom == inset) {
                    "Notification panel insets differ: compact=$compact size=$size bounds=$cardBounds"
                }
                check(pill.width == shell.width && pill.left == shell.left) {
                    "Music width differs from notification width: compact=$compact size=$size"
                }
                fun start(id: Int): Int {
                    val view = geometry.findViewById<View>(id)
                    val bounds = android.graphics.Rect()
                    view.getDrawingRect(bounds)
                    (geometry as android.view.ViewGroup).offsetDescendantRectToMyCoords(view, bounds)
                    return bounds.left
                }
                check(start(R.id.music_placeholder) == start(R.id.avatar_main)) {
                    "Music artwork does not align with notification icon"
                }
                check(start(R.id.music_title) == start(R.id.app_name)) {
                    "Music title does not align with notification text"
                }
            }
        }
        settings.compactMode = false
        // Exercise host updates and geometry, not just direct RemoteViews.reapply.
        settings.showWhenScreenOn = false
        for (tap in listOf(false, true)) {
            settings.tapToUnlockEnabled = tap
            val host = android.appwidget.AppWidgetHostView(isolated)
            fun update(interactive: Boolean, width: Int): android.widget.RemoteViews {
                val remote = WidgetRenderer.createViews(isolated, cards, settings, music, 1f,
                    width, 4000, interactive, enableUnlockTap = true)
                host.updateAppWidget(remote)
                host.measure(View.MeasureSpec.makeMeasureSpec(
                    (width * isolated.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                host.layout(0, 0, host.measuredWidth, host.measuredHeight)
                return remote
            }
            val visible = update(false, 360)
            repeat(3) {
                val oldRoot = host.findViewById<View>(R.id.widget_root)
                val hidden = update(true, 700)
                check(hidden.layoutId == visible.layoutId)
                check(host.findViewById<View>(R.id.widget_root) === oldRoot)
                check(host.findViewById<android.view.ViewGroup>(R.id.widget_notification_container).childCount == 0)
                update(true, 360) // Fold while interactive and empty.
                val hiddenRoot = host.findViewById<View>(R.id.widget_root)
                update(false, 360)
                check(host.findViewById<View>(R.id.widget_root) === hiddenRoot)
                val restored = host.findViewById<android.view.ViewGroup>(R.id.widget_notification_container)
                check(restored.childCount == WidgetRows.MAX_VISIBLE_CARDS)
                for (index in 0 until restored.childCount) {
                    check(restored.getChildAt(index).width > 0 && restored.getChildAt(index).height > 0)
                }
                check(host.findViewById<View>(R.id.music_pill).height > 0)
            }
            settings.showWhenScreenOn = true
            check(update(true, 360).layoutId == visible.layoutId)
            settings.showWhenScreenOn = false
        }
        settings.tapToUnlockEnabled = false
        // Reproduce the observed missing child measurement without assuming a
        // Samsung fold lifecycle: onLayout must repair it via the size variant.
        val recoveryHost = object : android.appwidget.AppWidgetHostView(isolated) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                setMeasuredDimension(View.MeasureSpec.getSize(widthMeasureSpec),
                    View.MeasureSpec.getSize(heightMeasureSpec))
            }
        }
        val recoveryPlan = WidgetRenderModel.build(cards, settings, music, 398, 289, isolated)
        recoveryHost.updateAppWidget(WidgetRenderer.createLiveViews(isolated, settings, 1f,
            398, 289, false, recoveryPlan, useFixedSurface = true, useSamsungBoundsSurface = false))
        val recoveryWidth = (398 * isolated.resources.displayMetrics.density).toInt()
        val recoveryHeight = (289 * isolated.resources.displayMetrics.density).toInt()
        recoveryHost.measure(View.MeasureSpec.makeMeasureSpec(recoveryWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(recoveryHeight, View.MeasureSpec.EXACTLY))
        check(recoveryHost.findViewById<View>(R.id.widget_root).measuredWidth == 0)
        recoveryHost.layout(0, 0, recoveryWidth, recoveryHeight)
        check(recoveryHost.findViewById<View>(R.id.widget_root).width > 0)
        check(recoveryHost.findViewById<View>(R.id.widget_surface).height > 0)
        val surfaceHost = android.appwidget.AppWidgetHostView(isolated)
        val surfacePlan = WidgetRenderModel.build(cards, settings, music, 398, 289, isolated)
        fun updateSurface(interactive: Boolean) = surfaceHost.updateAppWidget(
            WidgetRenderer.createLiveViews(isolated, settings, 1f, 398, 289, interactive, surfacePlan,
                useFixedSurface = true, useSamsungBoundsSurface = false))
        updateSurface(true)
        surfaceHost.measure(View.MeasureSpec.makeMeasureSpec(398, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(289, View.MeasureSpec.EXACTLY))
        surfaceHost.layout(0, 0, surfaceHost.measuredWidth, surfaceHost.measuredHeight)
        val surface = surfaceHost.findViewById<android.widget.ImageView>(R.id.widget_surface)
        check(surface.width > 0 && surface.height > 0)
        val blankWidth = surface.drawable.intrinsicWidth
        val blankHeight = surface.drawable.intrinsicHeight
        val frame = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
        val frameCanvas = Canvas(frame)
        repeat(3) {
            // Simulate a host that applies updates but skips the next layout pass.
            updateSurface(false)
            check(surfaceHost.findViewById<View>(R.id.widget_surface) === surface)
            check(surface.drawable.intrinsicWidth == blankWidth && surface.drawable.intrinsicHeight == blankHeight)
            check(!surface.isLayoutRequested)
            surface.draw(frameCanvas)
            check(frame.getPixel(frame.width / 2, frame.height / 5) != android.graphics.Color.TRANSPARENT)
            updateSurface(true)
            frame.eraseColor(android.graphics.Color.TRANSPARENT)
            check(!surface.isLayoutRequested)
            surface.draw(frameCanvas)
            check(frame.getPixel(frame.width / 2, frame.height / 5) == android.graphics.Color.TRANSPARENT)
        }
        frame.recycle()
        if (SamsungWidgetSurface.available) {
            // A new editor host has no size options and a blank screen-on frame.
            // It must negotiate the normal size even with wrap-content/AT_MOST specs.
            fun checkNewHiddenSurface(width: Int, height: Int) {
                val freshHost = android.appwidget.AppWidgetHostView(isolated).apply { setPadding(0, 0, 0, 0) }
                freshHost.updateAppWidget(checkNotNull(SamsungWidgetSurface.create(isolated, settings, null, width, height)))
                val limit = (700 * isolated.resources.displayMetrics.density + .5f).toInt()
                freshHost.measure(View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
                val expectedWidth = (width * isolated.resources.displayMetrics.density + .5f).toInt()
                val expectedHeight = (height * isolated.resources.displayMetrics.density + .5f).toInt()
                check(freshHost.measuredWidth == expectedWidth && freshHost.measuredHeight == expectedHeight) {
                    "New hidden surface collapsed: ${freshHost.measuredWidth}x${freshHost.measuredHeight}, expected ${expectedWidth}x${expectedHeight}"
                }
                check((freshHost.findViewById<View>(R.id.widget_root) as android.widget.CheckBox).buttonDrawable == null)
            }
            val initialSize = WidgetRenderer.sizeFor(android.os.Bundle().apply {
                putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, 1)
            })
            val initialPlaceholder = android.widget.RemoteViews(isolated.packageName,
                R.layout.widget_cards_intrinsic).apply(isolated, FrameLayout(isolated))
            val initialLimit = (700 * isolated.resources.displayMetrics.density + .5f).toInt()
            initialPlaceholder.measure(View.MeasureSpec.makeMeasureSpec(initialLimit, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(initialLimit, View.MeasureSpec.AT_MOST))
            check(initialPlaceholder.measuredWidth == (initialSize.first * isolated.resources.displayMetrics.density + .5f).toInt())
            check(initialPlaceholder.measuredHeight == (initialSize.second * isolated.resources.displayMetrics.density + .5f).toInt())
            checkNewHiddenSurface(initialSize.first, initialSize.second)
            checkNewHiddenSurface(390, 292)
            // Exercise the actual drawable path without ANY measure/layout call.
            // This catches ImageView's missing-frame failure, rather than assuming a
            // normal host traversal is proof of recovery in the affected SystemUI.
            fun intrinsicViews(interactive: Boolean) = WidgetRenderer.createLiveViews(isolated,
                settings, 1f, 398, 289, interactive, surfacePlan, useFixedSurface = true)
            val button = intrinsicViews(false).apply(isolated, FrameLayout(isolated)) as android.widget.CheckBox
            val drawableFrame = Bitmap.createBitmap(recoveryWidth, recoveryHeight, Bitmap.Config.ARGB_8888)
            val drawablePixels = IntArray(drawableFrame.width * drawableFrame.height)
            fun drawWithoutMeasure() {
                check(button.measuredWidth == 0 && button.measuredHeight == 0)
                button.left = 0; button.top = 0
                button.right = viewport; button.bottom = viewport
                drawableFrame.eraseColor(android.graphics.Color.TRANSPARENT)
                button.draw(Canvas(drawableFrame))
                drawableFrame.getPixels(drawablePixels, 0, drawableFrame.width,
                    0, 0, drawableFrame.width, drawableFrame.height)
            }
            check(!button.isClickable && !button.hasOnClickListeners())
            repeat(3) {
                intrinsicViews(true).reapply(isolated, button)
                check(button.buttonDrawable?.intrinsicWidth == 1) { "Live host must load only the transparent preview pixel" }
                drawWithoutMeasure()
                check(drawablePixels.all { it ushr 24 == 0 }) { "Hidden drawable surface leaked pixels" }
                intrinsicViews(false).reapply(isolated, button)
                val iconDrawable = checkNotNull(button.buttonDrawable)
                check(iconDrawable.intrinsicWidth == (398 * isolated.resources.displayMetrics.density + .5f).toInt())
                check(iconDrawable.intrinsicHeight == (289 * isolated.resources.displayMetrics.density + .5f).toInt())
                drawWithoutMeasure()
                check(drawablePixels.any { it ushr 24 != 0 }) { "Drawable surface cannot draw without a measure pass" }
            }
            val rtlConfig = android.content.res.Configuration(isolated.resources.configuration).apply {
                setLayoutDirection(java.util.Locale.forLanguageTag("ar"))
            }
            val rtlContext = isolated.createConfigurationContext(rtlConfig)
            val rtlButton = WidgetRenderer.createLiveViews(rtlContext, settings, 1f, 398, 289,
                false, surfacePlan, useFixedSurface = true).apply(rtlContext, FrameLayout(rtlContext))
            rtlButton.left = 0; rtlButton.top = 0
            rtlButton.right = viewport; rtlButton.bottom = viewport
            drawableFrame.eraseColor(android.graphics.Color.TRANSPARENT)
            rtlButton.draw(Canvas(drawableFrame))
            drawableFrame.getPixels(drawablePixels, 0, drawableFrame.width,
                0, 0, drawableFrame.width, drawableFrame.height)
            check(drawablePixels.any { it ushr 24 != 0 }) { "RTL surface moved its bitmap outside the host clip" }
            settings.tapToUnlockEnabled = true
            val tapViews = intrinsicViews(false)
            val tapButton = tapViews.apply(isolated, FrameLayout(isolated))
            check(tapButton.isClickable && tapButton.hasOnClickListeners())
            settings.tapToUnlockEnabled = false
            check(tapViews.layoutId != intrinsicViews(false).layoutId)
            check(SamsungWidgetSurface.create(isolated, settings, null, Int.MAX_VALUE, 289) == null)
            drawableFrame.recycle()
            // The panel cannot fit this height, so even a supported blur API must use the bitmap path.
            val cramped = WidgetRenderer.createLiveViews(isolated, settings, 1f, 398, 1,
                false, surfacePlan, useFixedSurface = true, useSamsungBlur = true)
            check(cramped.layoutId == intrinsicViews(false).layoutId)
            if (SamsungBlurWidgetSurface.available) {
                val blurPlan = WidgetRenderModel(cards.take(2), music, 2)
                val blurViews = WidgetRenderer.createLiveViews(isolated, settings, 1f, 398, 289,
                    false, blurPlan, useFixedSurface = true, useSamsungBlur = true)
                check(blurViews.layoutId == R.layout.widget_cards_blurred)
                val blurred = blurViews.apply(isolated, FrameLayout(isolated)) as FrameLayout
                val height = blurred.layoutParams.height
                val cardCount = blurPlan.cards.size
                check(blurred.childCount == cardCount + 2)
                val panel = blurred.getChildAt(0)
                val musicBitmap = blurred.getChildAt(cardCount)
                val overflowBitmap = blurred.getChildAt(cardCount + 1)
                // Apply the bounds animator's final values without a host measure/layout pass.
                blurred.right = viewport
                blurred.bottom = viewport
                for (index in 0 until blurred.childCount) {
                    val child = blurred.getChildAt(index) as android.widget.CheckBox
                    child.right = blurWidth
                    child.bottom = if (index < cardCount) cardHeight
                    else blurHeight
                    val layer = checkNotNull(child.buttonDrawable)
                    check(layer.intrinsicWidth == child.width && layer.intrinsicHeight == child.height)
                }
                check(panel.y > 0 && panel.y + panel.height * panel.scaleY < height)
                check(musicBitmap.y + musicBitmap.height * musicBitmap.scaleY < panel.y)
                check(panel.y + panel.height * panel.scaleY < overflowBitmap.y)
                val unmeasured = Bitmap.createBitmap(recoveryWidth, recoveryHeight, Bitmap.Config.ARGB_8888)
                blurred.draw(Canvas(unmeasured))
                val pixels = IntArray(unmeasured.width * unmeasured.height)
                unmeasured.getPixels(pixels, 0, unmeasured.width, 0, 0, unmeasured.width, unmeasured.height)
                check(pixels.any { it ushr 24 != 0 }) { "Blur surface lost bitmap content without layout" }
                unmeasured.recycle()
                val cardsOnly = WidgetRenderer.createLiveViews(isolated, settings, 1f, 398, 289,
                    false, blurPlan.copy(music = null, overflow = 0), useFixedSurface = true, useSamsungBlur = true)
                cardsOnly.reapply(isolated, blurred)
                check(blurred.childCount == cardCount && blurred.getChildAt(0) === panel)
                blurViews.reapply(isolated, blurred)
                check(blurred.childCount == cardCount + 2 && blurred.getChildAt(0) === panel)
                val hiddenViews = WidgetRenderer.createLiveViews(isolated, settings, 1f, 398, 289,
                    true, blurPlan, useFixedSurface = true, useSamsungBlur = true)
                check(hiddenViews.layoutId != blurViews.layoutId)
            } else {
                val fallback = WidgetRenderer.createLiveViews(isolated, settings, 1f, 398, 289,
                    false, surfacePlan, useFixedSurface = true, useSamsungBlur = true)
                check(fallback.layoutId == intrinsicViews(false).layoutId)
                val button = fallback.apply(isolated, FrameLayout(isolated)) as android.widget.CheckBox
                check(button.buttonDrawable != null)
            }
        }
        val root = views(cards, music).apply(isolated, FrameLayout(isolated))
        val content = root.findViewById<android.view.ViewGroup>(R.id.widget_content)
        check(content.getChildAt(0).id == R.id.widget_music_container) { "Music must appear above notifications" }
        check(root.findViewById<android.view.ViewGroup>(R.id.widget_notification_container).childCount == WidgetRows.MAX_VISIBLE_CARDS)
        check(root.findViewById<android.view.ViewGroup>(R.id.widget_music_container).childCount == 1)
        check(root.findViewById<TextView>(R.id.music_artist).text.toString() == music.artist)
        check(root.findViewById<TextView>(R.id.widget_overflow_center).text.toString() == "+2")
        val rows = root.findViewById<android.view.ViewGroup>(R.id.widget_notification_container)
        fun checkRows(expected: List<NotificationCard>) {
            check(rows.childCount == expected.size)
            expected.forEachIndexed { index, card ->
                check(rows.getChildAt(index).findViewById<TextView>(R.id.card_title).text.toString() == card.title) {
                    "Dynamic row $index contains another notification's content"
                }
            }
        }
        checkRows(cards.take(WidgetRows.MAX_VISIBLE_CARDS))
        val firstRow = rows.getChildAt(0)
        val reordered = cards.take(3).reversed()
        views(reordered).reapply(isolated, root)
        checkRows(reordered)
        check(rows.getChildAt(0) === firstRow) { "Unchanged row template was not reused" }
        views(listOf(cards[4])).reapply(isolated, root)
        checkRows(listOf(cards[4]))
        views(cards.take(1)).reapply(isolated, root)
        check(root.findViewById<View>(R.id.music_pill).visibility == View.GONE)
        check(root.findViewById<android.view.ViewGroup>(R.id.widget_notification_container).childCount == 1)
        views(emptyList()).reapply(isolated, root)
        check(root.findViewById<android.view.ViewGroup>(R.id.widget_notification_container).childCount == 0)
        check(root.findViewById<View>(R.id.widget_overflow_center).visibility == View.GONE)
        check(root.findViewById<View>(R.id.widget_overflow_row).visibility == View.GONE)
        views(listOf(card("group", true).copy(isOngoingGroup = true))).reapply(isolated, root)
        check(root.findViewById<View>(R.id.card_group_badge).visibility == View.VISIBLE)
        views(emptyList()).reapply(isolated, root)
        check(root.findViewById<View>(R.id.card_group_badge) == null)
        views(cards, music, true).reapply(isolated, root)
        check(root.visibility == View.VISIBLE)
        check(root.findViewById<View>(R.id.widget_content).visibility == View.INVISIBLE)
        check(root.findViewById<View>(R.id.widget_overflow_row).visibility == View.GONE)
        val retainedMusic = root.findViewById<View>(R.id.music_pill)
        fun measuredSize(): Pair<Int, Int> {
            root.measure(View.MeasureSpec.makeMeasureSpec((360 * isolated.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            return root.measuredWidth to root.measuredHeight
        }
        // Production sets explicit root bounds, independent of hidden content.
        root.layoutParams = android.view.ViewGroup.LayoutParams(360, 4000)
        measuredSize()
        check(root.findViewById<TextView>(R.id.music_title).text.isEmpty())
        check(root.findViewById<View>(R.id.card_text) == null)
        views(cards, music).reapply(isolated, root)
        check(measuredSize().second > 0)
        check(root.findViewById<View>(R.id.music_pill) === retainedMusic) { "Music was replaced during the AOD transition" }
        check(root.findViewById<View>(R.id.widget_content).visibility == View.VISIBLE)
        views(cards.take(1)).reapply(isolated, root)
        check(root.visibility == View.VISIBLE)
        check(root.findViewById<View>(R.id.card_shell).visibility == View.VISIBLE)

        settings.contentMode = 1
        views(cards.take(1), music).reapply(isolated, root)
        check(root.findViewById<TextView>(R.id.card_title).visibility == View.GONE)
        check(root.findViewById<TextView>(R.id.card_text).visibility == View.GONE)
        check(root.findViewById<TextView>(R.id.app_name).text.toString() == "Same name")
        check(root.findViewById<View>(R.id.music_pill).visibility == View.GONE)
        settings.contentMode = 2
        val appOnly = WidgetRenderModel.prepare(listOf(
            card("chat-one").copy(packageName = "chat.app", groupCount = 3, isConversation = true),
            card("chat-two").copy(packageName = "chat.app", groupCount = 2, isConversation = true),
            card("other-app").copy(packageName = "other.app", groupCount = 4, isCollapsedGroup = true)
        ), settings, null, isolated).first
        check(appOnly.size == 2 && appOnly.map { it.packageName }.toSet().size == 2)
        check(appOnly.all { it.groupCount == 1 && !it.isCollapsedGroup && it.senderName == null && it.text.isEmpty() })
        views(appOnly.take(1)).reapply(isolated, root)
        check(root.findViewById<View>(R.id.card_author_count).visibility == View.GONE)
        views(cards.take(1)).reapply(isolated, root)
        check(root.findViewById<TextView>(R.id.app_name).text.toString() == "App")
        settings.contentMode = 0
        val small = WidgetRenderModel.build(cards, settings, null, 180, 300, fontContext(1f))
        val large = WidgetRenderModel.build(cards, settings, null, 180, 300, fontContext(1.6f))
        // Integer packing can give the same count at one particular height.
        // Verify font growth across boundaries instead of relying on a single one.
        val fontPacking = (200..600 step 20).map { height ->
            WidgetRenderModel.build(cards, settings, null, 180, height, fontContext(1f)).cards.size to
                WidgetRenderModel.build(cards, settings, null, 180, height, fontContext(1.6f)).cards.size
        }
        check(large.cards.size <= small.cards.size && fontPacking.all { (normal, enlarged) -> enlarged <= normal })
        check(fontPacking.any { (normal, enlarged) -> enlarged < normal }) { "Font scale did not affect packing: $fontPacking" }
        check(small.cards.size + small.overflow == cards.size)
        // Long messages and system-group snippets must be measured as 2–3 visible
        // lines, not as their entire unabridged text (which used to hide all cards).
        for (lines in 2..3) {
            settings.maxTextLines = lines
            val long = card("long").copy(title = "", text = (1..300).joinToString("\n") { "Message $it" })
            val short = long.copy(text = (1..lines).joinToString("\n") { "Message $it" })
            for (track in listOf(null, music)) {
                val longPlan = WidgetRenderModel.build(listOf(long), settings, track, 356, 265, isolated)
                val shortPlan = WidgetRenderModel.build(listOf(short), settings, track, 356, 265, isolated)
                check(longPlan.cards.size == 1) { "Full text disappeared with $lines visible lines" }
                check(longPlan.cards.size == shortPlan.cards.size)
            }
            val paragraph = card("paragraph").copy(text = "Long message ".repeat(1000))
            check(WidgetRenderModel.build(listOf(paragraph), settings, null, 356, 265, isolated).cards.size == 1)
        }
        settings.maxTextLines = 2
        val hiddenGroup = WidgetRenderModel.build(listOf(CardGrouper.groupOngoing(listOf(card("x", true)))!!),
            settings.apply { contentMode = 2 }, null, 360, 400, isolated)
        check(hiddenGroup.cards.single().appName.isNotBlank())
        settings.contentMode = 0
        val picture = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val illustrated = cards.map { it.copy(previewImage = picture, senderImage = picture) }
        val budgeted = WidgetRenderModel.build(illustrated, settings, null, 360, 4000, isolated)
        check(budgeted.cards.sumOf { (it.previewImage?.allocationByteCount ?: 0) +
            (it.senderImage?.allocationByteCount ?: 0) } <= 2 * 1024 * 1024)
        settings.compactMode = true
        val compact = WidgetRenderModel.build(illustrated, settings, music, 360, 4000, isolated)
        check(compact.cards.all { it.previewImage == null && it.senderImage == null })
    }

    @Suppress("DEPRECATION")
    private fun checkAvatars() {
        settings.customNotificationsEnabled = true
        settings.compactMode = false
        settings.ongoingMode = 0
        val avatar = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.MAGENTA) }
        val picture = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val notification = android.app.Notification.Builder(targetContext, "regression")
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Author").setContentText("Message")
            .setLargeIcon(avatar).setStyle(android.app.Notification.BigPictureStyle().bigPicture(picture)).build()
        val sbn = android.service.notification.StatusBarNotification("example.sender", "example.sender",
            1, null, android.os.Process.myUid(), 0, 0, notification,
            android.os.Process.myUserHandle(), System.currentTimeMillis())
        val service = NotificationListener()
        android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }.invoke(service, isolated)
        try {
            val read = NotificationListener::class.java.getDeclaredMethod("readCard",
                android.service.notification.StatusBarNotification::class.java, Set::class.java, Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
            fun parse(withPreview: Boolean) = read.invoke(service, sbn, emptySet<String>(), withPreview, 0, 0) as NotificationCard
            val late = parse(false) // Same path used after the first 24 notifications.
            check(late.senderImage?.getPixel(32, 32) == android.graphics.Color.MAGENTA)
            check(late.previewImage == null)
            val secondAvatar = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(android.graphics.Color.BLUE)
            }
            val me = android.app.Person.Builder().setName("Me").setKey("me").build()
            val first = android.app.Person.Builder().setName("First").setKey("first")
                .setIcon(android.graphics.drawable.Icon.createWithBitmap(avatar)).build()
            val second = android.app.Person.Builder().setName("Second").setKey("second")
                .setIcon(android.graphics.drawable.Icon.createWithBitmap(secondAvatar)).build()
            val style = android.app.Notification.MessagingStyle(me).setGroupConversation(true)
                .setConversationTitle("Group")
                .addMessage("First message", 1, first)
                .addMessage("Second message", 2, second)
                .addMessage("Third message", 3, second)
            val groupNotification = android.app.Notification.Builder(targetContext, "regression")
                .setSmallIcon(android.R.drawable.ic_dialog_info).setStyle(style).build()
            val composite = checkNotNull(service.groupConversationAvatar(groupNotification, style.messages))
            check(composite.getPixel(82, 46) == android.graphics.Color.MAGENTA)
            check(composite.getPixel(46, 82) == android.graphics.Color.BLUE)
            check(composite.getPixel(0, 0) == android.graphics.Color.TRANSPARENT)
            check(composite.getPixel(118, 106) ushr 24 == 0xFF) { "Framework notification icon badge was missing" }
            check(service.groupConversationAvatar(groupNotification, style.messages.takeLast(2)) == null)
            composite.recycle()
            secondAvatar.recycle()
            val unpicturedSender = android.app.Person.Builder().setName("No photo").setKey("no-photo").build()
            val directNotification = android.app.Notification.Builder(targetContext, "regression")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setStyle(android.app.Notification.MessagingStyle(me).setGroupConversation(false)
                    .addMessage("Direct message", 1, unpicturedSender))
                .build()
            val directSbn = android.service.notification.StatusBarNotification("android", "android", 21,
                null, android.os.Process.myUid(), 0, 0, directNotification,
                android.os.Process.myUserHandle(), System.currentTimeMillis())
            val directCard = read.invoke(service, directSbn, emptySet<String>(), false, 0, 0) as NotificationCard
            check(directCard.senderImage != null && !directCard.hasCompositeAvatar)


            val full = parse(true) // A cached avatar must not suppress a newly needed preview.
            check(full.previewImage != null)
            check(parse(false).senderImage != null)
            check(parse(false).previewImage == null)
            val appOnly = read.invoke(service, sbn, emptySet<String>(), true, 2, 0) as NotificationCard
            check(appOnly.senderImage == null && appOnly.previewImage == null && appOnly.senderName == null && appOnly.text.isEmpty())
            val senderOnly = read.invoke(service, sbn, emptySet<String>(), true, 1, 0) as NotificationCard
            check(senderOnly.text.isEmpty() && senderOnly.title.isEmpty() && senderOnly.previewImage == null)
            val customView = android.widget.RemoteViews("android", android.R.layout.simple_list_item_1).apply {
                setTextViewText(android.R.id.text1, "Custom status")
            }
            @Suppress("DEPRECATION")
            val customNotification = android.app.Notification.Builder(targetContext, "regression")
                .setSmallIcon(android.R.drawable.ic_dialog_info).setCustomContentView(customView).build()
            val customSbn = android.service.notification.StatusBarNotification("android", "android", 2, null,
                android.os.Process.myUid(), 0, 0, customNotification, android.os.Process.myUserHandle(), System.currentTimeMillis())
            fun parseCustom(preview: Boolean, mode: Int) = read.invoke(service, customSbn,
                emptySet<String>(), preview, mode, 0) as NotificationCard
            check(parseCustom(true, 0).let { it.isCustomContent && it.previewImage != null })
            var previous: Bitmap? = null
            for (size in listOf(0, 1, 2, 0)) {
                settings.widgetScale = size
                val selected = parseCustom(true, 0).previewImage!!
                check(selected !== previous) { "Size change reused the previous custom snapshot" }
                check(parseCustom(true, 0).previewImage === selected) { "Unchanged size missed the snapshot cache" }
                previous = selected
            }
            settings.widgetScale = 1
            check(parseCustom(false, 0).previewImage == null)
            check(parseCustom(false, 1).let { it.previewImage == null && it.text.isEmpty() })
            check(parseCustom(false, 2).previewImage == null)
            val older = card("older").copy(senderImage = avatar, systemGroupKey = "avatar-group")
            val newer = card("newer").copy(senderImage = null, systemGroupKey = "avatar-group", postTime = Long.MAX_VALUE)
            val summary = card("summary").copy(systemGroupKey = "avatar-group", isSystemGroupSummary = true)
            check(CardGrouper.prepare(listOf(summary, older, newer), 0).single().senderImage != null)
            check(CardGrouper.prepare(listOf(summary, older, newer.copy(senderName = "Another sender")), 0)
                .single().senderImage == null) { "Group borrowed a different sender's photo" }
            settings.compactMode = false
            settings.contentMode = 0
            val views = WidgetRenderer.createViews(isolated, listOf(late), settings, null, 1f, 360, 265)
            val root = views.apply(isolated, FrameLayout(isolated))
            check(root.findViewById<View>(R.id.app_icon_badge_frame).visibility == View.GONE)
            check(root.findViewById<View>(R.id.card_group_thumbnail).visibility == View.VISIBLE)
            val drawable = root.findViewById<android.widget.ImageView>(R.id.card_group_thumbnail).drawable as android.graphics.drawable.BitmapDrawable
            check(drawable.bitmap.getPixel(32, 32) == android.graphics.Color.MAGENTA)
            check(drawable.bitmap.getPixel(0, 0) == android.graphics.Color.TRANSPARENT)

            // Telegram can deliver multiple messages as one MessagingStyle
            // notification. The badge counts messages, not Android records.
            val author = android.app.Person.Builder().setName("Anna").build()
            val self = android.app.Person.Builder().setName("Me").build()
            fun parseMessages(count: Int, number: Int, id: Int): NotificationCard {
                val style = android.app.Notification.MessagingStyle(self)
                for (index in 1..count) style.addMessage("Message $index", index.toLong(), author)
                val n = android.app.Notification.Builder(targetContext, "regression")
                    .setSmallIcon(android.R.drawable.ic_dialog_info).setStyle(style).setNumber(number)
                    .setWhen(1_700_000_000_000L).setShowWhen(id != 4).build()
                val item = android.service.notification.StatusBarNotification("example.sender", "example.sender", id, null,
                    android.os.Process.myUid(), 0, 0, n, android.os.Process.myUserHandle(), System.currentTimeMillis())
                return read.invoke(service, item, emptySet<String>(), false, 0, 0) as NotificationCard
            }
            val twoMessages = parseMessages(2, 0, 2)
            check(twoMessages.groupCount == 2)
            val hiddenNotification = android.app.Notification.Builder(targetContext, "regression")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setStyle(android.app.Notification.MessagingStyle(self)
                    .addMessage("First", 1L, author).addMessage("Second", 2L, author)).build()
            val hiddenSbn = android.service.notification.StatusBarNotification("example.sender", "example.sender", 99, null,
                android.os.Process.myUid(), 0, 0, hiddenNotification, android.os.Process.myUserHandle(), System.currentTimeMillis())
            val hiddenCard = read.invoke(service, hiddenSbn, emptySet<String>(), false, 2, 0) as NotificationCard
            check(hiddenCard.groupCount == 2 && hiddenCard.text.isEmpty() && hiddenCard.senderName == null)
            check(twoMessages.displayTime == 1_700_000_000_000L)
            check(twoMessages.displayTime != twoMessages.postTime)
            val twoViews = WidgetRenderer.createViews(isolated, listOf(twoMessages), settings, null, 1f, 360, 265)
            twoViews.reapply(isolated, root)
            check(root.findViewById<TextView>(R.id.card_author_count).text.toString() == "2")
            check(root.findViewById<View>(R.id.card_author_count).visibility == View.VISIBLE)
            check(root.findViewById<TextView>(R.id.card_time).text.toString() ==
                android.text.format.DateFormat.getTimeFormat(isolated).format(java.util.Date(1_700_000_000_000L)))
            val hiddenTime = parseMessages(1, 0, 4)
            check(hiddenTime.displayTime == null)
            WidgetRenderer.createViews(isolated, listOf(hiddenTime), settings, null, 1f, 360, 265).reapply(isolated, root)
            check(root.findViewById<View>(R.id.card_time).visibility == View.GONE)
            val oneMessage = parseMessages(1, 0, 3)
            check(oneMessage.groupCount == 1)
            check(parseMessages(2, 7, 4).groupCount == 7)
            val systemGroup = CardGrouper.prepare(listOf(
                twoMessages.copy(key = "summary", systemGroupKey = "g", isSystemGroupSummary = true, groupCount = 100),
                twoMessages.copy(key = "a", systemGroupKey = "g"),
                twoMessages.copy(key = "b", systemGroupKey = "g", groupCount = 3)), 0).single()
            check(systemGroup.groupCount == 5)
            check(WidgetRenderModel.build(listOf(systemGroup), settings, null, 360, 48, isolated).overflow == 5)
            WidgetRenderer.createViews(isolated, listOf(oneMessage), settings, null, 1f, 360, 265).reapply(isolated, root)
            check(root.findViewById<View>(R.id.card_author_count).visibility == View.GONE)
            check(root.findViewById<View>(R.id.card_time).visibility == View.VISIBLE)
            val mark = NotificationListener::class.java.getDeclaredMethod("markSourceChanged", String::class.java)
                .apply { isAccessible = true }
            repeat(2050) { mark.invoke(service, "synthetic-source-$it") }
            val versions = NotificationListener::class.java.getDeclaredField("sourceChanges")
                .apply { isAccessible = true }.get(service) as Map<*, *>
            check(versions.size <= 1024) { "Source metadata grew without bound while the worker was blocked" }
            val queue = NotificationListener::class.java.getDeclaredField("refreshQueue")
                .apply { isAccessible = true }.get(service) as RefreshQueue
            queue.cancel()
            NotificationListener::class.java.getDeclaredMethod("clearCardCache").apply { isAccessible = true }.invoke(service)
            read.invoke(service, sbn, emptySet<String>(), true, 0, 0) // old revision after policy change
            val cache = NotificationListener::class.java.getDeclaredField("cardCache")
                .apply { isAccessible = true }.get(service) as android.util.LruCache<*, *>
            check(cache.size() == 0) { "Canceled parse repopulated the notification cache" }
        } finally {
            val thread = NotificationListener::class.java.getDeclaredField("workerThread").apply { isAccessible = true }.get(service) as android.os.HandlerThread
            thread.quitSafely()
        }
    }

    private fun checkPacking() {
        settings.contentMode = 0
        settings.compactMode = false
        settings.musicPillEnabled = true
        val items = (1..6).map { index -> card("packing$index").copy(
            title = if (index % 2 == 0) "Title" else "",
            text = if (index % 3 == 0) "Short message" else "Message with long text ".repeat(20)) }
        for (fontScale in listOf(1f, 1.5f)) {
            val config = android.content.res.Configuration(targetContext.resources.configuration).apply { this.fontScale = fontScale }
            val context = object : ContextWrapper(targetContext.createConfigurationContext(config)) {
                override fun getSharedPreferences(name: String, mode: Int) = isolated.getSharedPreferences(name, mode)
            }
            val density = context.resources.displayMetrics.density
            for (size in 0..2) for (height in listOf(180, 265)) for (withMusic in listOf(false, true)) {
                settings.widgetScale = size
                val scale = WidgetRows.scaleFactor(size)
                val track = if (withMusic) MusicTrack("player", "Track", "Author", null) else null
                val (ordered, preparedMusic) = WidgetRenderModel.prepare(items, settings, track, context)
                val plan = WidgetRenderModel.build(items, settings, track, 356, height, context)
                fun measured(views: android.widget.RemoteViews): Int {
                    val root = views.apply(context, FrameLayout(context))
                    root.measure(View.MeasureSpec.makeMeasureSpec((356 * density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    return root.measuredHeight
                }
                val views = WidgetRenderer.createViews(context, items, settings, track, scale, 356, height)
                val available = (height * density + .5f).toInt()
                check(measured(views) <= available) { "Widget clips: font=$fontScale size=$size height=$height music=$withMusic" }
                if (plan.cards.size < items.size) {
                    val nextCount = plan.cards.size + 1
                    val nextPlan = WidgetRenderModel(ordered.take(nextCount), preparedMusic, ordered.size - nextCount)
                    val next = WidgetRenderer.createViews(context, nextPlan.cards, settings, preparedMusic, scale,
                        356, 4000, plan = nextPlan)
                    val nextHeight = measured(next)
                    check(nextHeight > available) {
                        "A complete extra card could fit: font=$fontScale size=$size height=$height music=$withMusic " +
                            "nextCount=$nextCount measured=$nextHeight available=$available"
                    }
                }
            }
        }
        settings.widgetScale = 1
    }

    private fun checkNotificationRenderingCache() {
        settings.customNotificationsEnabled = true
        settings.contentMode = 0
        settings.compactMode = false
        settings.ongoingMode = 0
        settings.widgetScale = 1
        val service = NotificationListener()
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }.invoke(service, isolated)
        fun field(name: String) = NotificationListener::class.java.getDeclaredField(name).apply { isAccessible = true }
        val queue = field("refreshQueue").get(service) as RefreshQueue
        val active = field("active")
        val oldService = active.get(null)
        val oldSnapshot = CardState.value
        val read = NotificationListener::class.java.getDeclaredMethod("readCard",
            android.service.notification.StatusBarNotification::class.java, Set::class.java,
            Boolean::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val remote = android.widget.RemoteViews("android", android.R.layout.simple_list_item_1).apply {
            setTextViewText(android.R.id.text1, "Cached custom row")
        }
        fun source(id: Int, ongoing: Boolean = false): android.service.notification.StatusBarNotification {
            val notification = android.app.Notification.Builder(targetContext, "regression")
                .setSmallIcon(android.R.drawable.ic_dialog_info).setCustomContentView(remote)
                .setOngoing(ongoing).setVisibility(android.app.Notification.VISIBILITY_PUBLIC).build()
            return android.service.notification.StatusBarNotification("android", "android", id, null,
                android.os.Process.myUid(), 0, 0, notification, android.os.Process.myUserHandle(), 1000L)
        }
        fun parse(source: android.service.notification.StatusBarNotification, mode: Int = 0,
            blocked: Set<String> = emptySet()): NotificationCard? {
            // Mirror the worker's captured input revisions without starting a real service worker.
            val changes = field("sourceChanges").get(service) as Map<*, *>
            field("parsingChanges").set(service, changes.toMap())
            field("parsingRankingRevision").setLong(service, field("rankingRevision").getLong(service))
            return read.invoke(service, source, blocked, true, mode, queue.revision) as NotificationCard?
        }
        try {
            val custom = source(700)
            val before = CustomNotificationSnapshot.stats.attempts
            val first = parse(custom)!!
            check(CustomNotificationSnapshot.stats.attempts == before + 1)
            repeat(10) { check(parse(custom)?.previewImage === first.previewImage) }
            check(CustomNotificationSnapshot.stats.attempts == before + 1)
            settings.customHideAppIcon = true
            check(parse(custom)?.previewImage === first.previewImage)
            check(CustomNotificationSnapshot.stats.attempts == before + 1) { "Hiding the app icon re-rendered the source notification" }
            settings.customHideAppIcon = false

            active.set(null, service)
            field("listenerConnected").setBoolean(service, true)
            val other = source(701)
            CardState.publish(oldSnapshot.copy(cards = listOf(first, first.copy(key = other.key))))
            val keys = CardState.value.cards.map { it.key }
            val revision = queue.revision
            repeat(3) { service.onNotificationPosted(other) }
            check(queue.revision == revision) { "Replacement cancelled unrelated parses" }
            check(CardState.value.cards.map { it.key } == keys) { "Replacement interrupted the card stack" }
            service.onNotificationRemoved(other)
            check(CardState.value.cards == listOf(first))
            check(parse(custom)?.previewImage === first.previewImage) { "Unrelated update discarded the custom cache" }

            val parcel = android.os.Parcel.obtain()
            val ranking = try {
                parcel.writeInt(0)
                parcel.setDataPosition(0)
                android.service.notification.NotificationListenerService.RankingMap.CREATOR.createFromParcel(parcel)
            } finally { parcel.recycle() }
            service.onNotificationRankingUpdate(ranking)
            check(parse(custom)?.previewImage === first.previewImage) { "Ranking update redrew unchanged content" }
            val policy = NotificationPrivacy.read(isolated)
            check(CardState.value.cards == policy.cards(CardState.value.cards, settings))

            val receiver = field("screenReceiver").get(service) as android.content.BroadcastReceiver
            receiver.onReceive(isolated, Intent(Intent.ACTION_SCREEN_OFF))
            check(parse(custom)?.previewImage === first.previewImage) { "Screen off discarded the custom cache" }
            receiver.onReceive(isolated, Intent(Intent.ACTION_SCREEN_ON))
            check(parse(custom)?.previewImage === first.previewImage) { "Screen on discarded the custom cache" }
            check(CustomNotificationSnapshot.stats.attempts == before + 1)

            service.onNotificationPosted(custom)
            check(parse(custom)?.previewImage !== first.previewImage)
            check(CustomNotificationSnapshot.stats.attempts == before + 2) { "Changed source did not render exactly once" }

            val hiddenStart = CustomNotificationSnapshot.stats.attempts
            settings.compactMode = true
            check(parse(source(702))?.let { it.previewImage == null && it.senderImage == null } == true)
            settings.compactMode = false
            settings.ongoingMode = 1
            check(parse(source(703, true))?.previewImage == null)
            settings.ongoingMode = 2
            check(parse(source(704, true))?.previewImage == null)
            check(parse(source(705), 1)?.previewImage == null)
            check(parse(source(706), 2)?.previewImage == null)
            check(CustomNotificationSnapshot.stats.attempts == hiddenStart) { "Hidden images were rendered" }
            settings.ongoingMode = 0
            check(parse(source(703, true))?.previewImage != null) { "Showing ongoing cards did not load their image" }
            check(parse(source(702))?.previewImage != null) { "Disabling compact mode did not load the image" }
            check(parse(custom, 2)?.let { it.previewImage == null && it.text.isEmpty() } == true)
            check(parse(custom, blocked = setOf("android")) == null)
            val cache = field("cardCache").get(service) as android.util.LruCache<*, *>
            check(!cache.snapshot().containsKey(custom.key)) { "Blocked source retained its cached bitmap" }

            // The override changes only custom cards, and keeps exactly the selected snapshot.
            val configurable = source(710)
            settings.widgetScale = 1
            settings.customNotificationScale = -1
            check(settings.customNotificationsEnabled)
            val shared = parse(configurable)!!
            val sharedKey = WidgetUpdateKey.create(isolated, listOf(shared), null, settings, 398, 220, true)
            val sharedCount = CustomNotificationSnapshot.stats.attempts
            settings.customNotificationScale = 1
            check(parse(configurable)?.previewImage === shared.previewImage)
            settings.widgetScale = 2
            check(parse(configurable)?.previewImage === shared.previewImage) { "Global size redrew an overridden custom card" }
            check(CustomNotificationSnapshot.stats.attempts == sharedCount)
            settings.customNotificationScale = 2
            val large = parse(configurable)!!
            check(large.previewImage !== shared.previewImage)
            check(CustomNotificationSnapshot.stats.attempts == sharedCount + 1)
            for (global in 0..2) {
                settings.widgetScale = global
                val root = WidgetRenderer.createViews(isolated, listOf(large), settings, null,
                    WidgetRows.scaleFactor(global), 398, 220).apply(isolated, FrameLayout(isolated))
                root.measure(View.MeasureSpec.makeMeasureSpec((398 * isolated.resources.displayMetrics.density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                val expectedIcon = (44f * WidgetRows.scaleFactor(global) * isolated.resources.displayMetrics.density + .5f).toInt()
                check(root.findViewById<View>(R.id.avatar_main).measuredWidth == expectedIcon) {
                    "Custom notification app icon ignores the shared size"
                }
            }
            check(parse(configurable)?.previewImage === large.previewImage) { "Shared icon size redrew the overridden content" }
            settings.customNotificationsEnabled = false
            val hiddenCount = CustomNotificationSnapshot.stats.attempts
            check(parse(configurable) == null) { "Disabled custom layouts must skip empty notifications" }
            check(CustomNotificationSnapshot.stats.attempts == hiddenCount)
            val ordinary = card("ordinary-photo").copy(previewImage = shared.previewImage)
            val hiddenCards = WidgetRenderModel.prepare(listOf(large, ordinary), settings, null, isolated).first
            check(hiddenCards.first { it.key == large.key }.previewImage == null)
            check(hiddenCards.first { it.key == ordinary.key }.previewImage === shared.previewImage)
            val disabledKey = WidgetUpdateKey.create(isolated, listOf(shared), null, settings, 398, 220, true)
            check(sharedKey != disabledKey) { "Custom settings did not invalidate the widget update key" }
            settings.customNotificationsEnabled = true
            check(parse(configurable)?.previewImage != null)
            check(CustomNotificationSnapshot.stats.attempts == hiddenCount + 1)
            settings.customNotificationScale = -1
            settings.widgetScale = 0
            check(parse(configurable)?.previewImage != null)
            check(CustomNotificationSnapshot.stats.attempts == hiddenCount + 2)
            // Disabled means the legacy parser, including image-only and ongoing fallbacks.
            settings.customNotificationsEnabled = false
            val legacyRenders = CustomNotificationSnapshot.stats.attempts
            check(parse(source(720)) == null)
            val legacyOngoing = parse(source(721, true))!!
            check(!legacyOngoing.isCustomContent && legacyOngoing.text == isolated.getString(R.string.localized_002))
            val photoSource = source(722)
            val photo = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            photoSource.notification.extras.putParcelable(android.app.Notification.EXTRA_PICTURE, photo)
            val legacyPhoto = parse(photoSource)!!
            check(!legacyPhoto.isCustomContent && legacyPhoto.previewImage === photo)
            check(WidgetRenderModel.prepare(listOf(legacyPhoto), settings, null, isolated)
                .first.single().previewImage === photo) { "Disabled custom layouts hid an ordinary attachment" }
            check(CustomNotificationSnapshot.stats.attempts == legacyRenders)
            settings.customNotificationsEnabled = true
            check(parse(photoSource)?.let { it.isCustomContent && it.previewImage !== photo } == true) {
                "Enabling custom layouts reused the legacy cached card"
            }
            settings.customNotificationsEnabled = false
            check(parse(photoSource)?.let { !it.isCustomContent && it.previewImage === photo } == true) {
                "Disabling custom layouts did not restore the original attachment"
            }
            settings.compactMode = true
            val compactSource = source(723).apply {
                notification.contentView = null
                notification.extras.putParcelable(android.app.Notification.EXTRA_PICTURE, photo)
            }
            val compactPhoto = parse(compactSource)!!
            check(!compactPhoto.isCustomContent && compactPhoto.previewImage == null && compactPhoto.senderImage == null)
            check(parse(compactSource) == compactPhoto) { "Cached compact photo-only card disappeared" }
            val compactPlan = WidgetRenderModel.build(listOf(compactPhoto), settings, null, 398, 1000, isolated)
            check(compactPlan.cards.single().key == compactPhoto.key && compactPlan.overflow == 0)
            check(WidgetRenderModel.build(listOf(compactPhoto), settings, null, 398, 1, isolated).overflow == 1)
            check(parse(source(724).apply { notification.contentView = null }) == null) {
                "Compact mode retained a genuinely empty notification"
            }
            val unnamedSender = source(726).apply {
                notification.contentView = null
                notification.extras.apply {
                    putCharSequence(android.app.Notification.EXTRA_TITLE, "Private room")
                    putCharSequence(android.app.Notification.EXTRA_CONVERSATION_TITLE, "Private room")
                    putParcelableArray(android.app.Notification.EXTRA_MESSAGES, arrayOf(Bundle().apply {
                        putCharSequence("text", "Hello")
                        putLong("time", 1000L)
                    }))
                }
            }
            check(parse(unnamedSender)?.conversationTitle == "Private room")
            val hiddenChat = requireNotNull(parse(unnamedSender, mode = 1))
            check(hiddenChat.senderName == null && hiddenChat.conversationTitle == null && hiddenChat.title.isEmpty())
            val message = android.app.Notification.MessagingStyle.Message("", 1000L, "").apply {
                setData("image/png", android.net.Uri.parse("content://regression.invalid/hidden-image"))
            }
            val messageSource = source(725).apply {
                notification.contentView = null
                notification.extras.putParcelableArray(android.app.Notification.EXTRA_MESSAGES,
                    arrayOf(Bundle().apply {
                        putCharSequence("text", message.text)
                        putLong("time", message.timestamp)
                        putString("type", message.dataMimeType)
                        putParcelable("uri", message.dataUri)
                    }))
            }
            check(parse(messageSource)?.let { it.previewImage == null && it.text.isEmpty() } == true) {
                "Compact mode dropped an image message or tried to load its inaccessible URI"
            }
            check(CustomNotificationSnapshot.stats.attempts == legacyRenders + 1)
            settings.compactMode = false
            check(parse(compactSource)?.previewImage === photo) { "Leaving compact mode did not restore the image" }
        } finally {
            queue.cancel()
            (field("refreshHandler").get(service) as android.os.Handler).removeCallbacksAndMessages(null)
            field("listenerConnected").setBoolean(service, false)
            active.set(null, oldService)
            CardState.publish(oldSnapshot)
            AodCardsWidgetProvider.renderAll(targetContext)
            (field("workerThread").get(service) as android.os.HandlerThread).quitSafely()
            settings.compactMode = false
            settings.ongoingMode = 0
            settings.widgetScale = 1
            settings.customNotificationsEnabled = false
            settings.customNotificationScale = -1
        }
    }

    private fun checkCustomSnapshots() {
        settings.customNotificationsEnabled = true
        settings.contentMode = 0
        settings.compactMode = false
        settings.ongoingMode = 0
        // Reproduce a MATCH_PARENT remote canvas with a small row centred vertically.
        val padded = Bitmap.createBitmap(512, 410, Bitmap.Config.ARGB_8888)
        Canvas(padded).drawRect(80f, 170f, 430f, 240f,
            android.graphics.Paint().apply { color = android.graphics.Color.WHITE })
        val trimmed = CustomNotificationSnapshot.trimPadding(padded)!!
        check(trimmed.width == 512 && trimmed.height == 72) { "Custom row still contains vertical slack" }
        check(trimmed.getPixel(80, 1) == android.graphics.Color.WHITE)
        check(trimmed.getPixel(0, 1) == android.graphics.Color.TRANSPARENT) { "Horizontal layout must be preserved" }
        check(padded.isRecycled)
        val empty = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        check(CustomNotificationSnapshot.trimPadding(empty) == null && empty.isRecycled)
        val full = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.WHITE)
        }
        check(CustomNotificationSnapshot.trimPadding(full) === full && !full.isRecycled)
        val remote = android.widget.RemoteViews("android", android.R.layout.simple_list_item_1).apply {
            setTextViewText(android.R.id.text1, "Custom notification")
            setTextColor(android.R.id.text1, android.graphics.Color.WHITE)
        }
        val snapshot = CustomNotificationSnapshot.render(targetContext, remote, "android")
        check(snapshot != null && snapshot.width <= 1024 && snapshot.allocationByteCount <= 1024 * 1024)
        val item = card("custom").copy(title = "", text = "", senderName = null,
            previewImage = snapshot, isCustomContent = true)
        // Every custom size must retain the same outer width as an ordinary card.
        for (global in 0..2) for (custom in 0..2) for (width in listOf(180, 398)) for (hide in listOf(false, true)) {
            settings.widgetScale = global
            settings.customNotificationScale = custom
            settings.customHideAppIcon = hide
            val normal = card("ordinary-width")
            val root = WidgetRenderer.createViews(isolated, listOf(normal, item), settings, null,
                WidgetRows.scaleFactor(global), width, 1000).apply(isolated, FrameLayout(isolated))
            root.measure(View.MeasureSpec.makeMeasureSpec((width * isolated.resources.displayMetrics.density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            val ordinaryShell = root.findViewById<View>(R.id.card_shell)
            val customShell = root.findViewById<android.view.ViewGroup>(R.id.widget_notification_container).getChildAt(1).findViewById<View>(R.id.card_shell)
            check(ordinaryShell.visibility == View.VISIBLE && customShell.visibility == View.VISIBLE)
            check(ordinaryShell.left == customShell.left && ordinaryShell.right == customShell.right) {
                "Custom card width differs: widget=$global custom=$custom width=$width hide=$hide"
            }
            if (!hide) {
                val ordinaryIcon = root.findViewById<View>(R.id.avatar_main)
                val customIcon = root.findViewById<android.view.ViewGroup>(R.id.widget_notification_container).getChildAt(1).findViewById<View>(R.id.avatar_main)
                fun bounds(view: View) = android.graphics.Rect(0, 0, view.width, view.height).also {
                    (root as android.view.ViewGroup).offsetDescendantRectToMyCoords(view, it)
                }
                val ordinaryBounds = bounds(ordinaryIcon)
                val customBounds = bounds(customIcon)
                check(ordinaryBounds.left == customBounds.left && ordinaryBounds.right == customBounds.right &&
                    ordinaryIcon.height == customIcon.height) {
                    "App icon columns differ: widget=$global custom=$custom width=$width"
                }
            }
        }
        settings.customNotificationScale = -1
        WidgetLayout.clearCache()
        val originalRenders = CustomNotificationSnapshot.stats.attempts
        for (size in 0..2) for (width in listOf(180, 398, 600)) {
            settings.widgetScale = size
            settings.customHideAppIcon = false
            fun views(card: NotificationCard = item) = WidgetRenderer.createViews(isolated, listOf(card),
                settings, null, WidgetRows.scaleFactor(size), width, 1000)
            val root = views().apply(isolated, FrameLayout(isolated))
            fun layout() {
                root.measure(View.MeasureSpec.makeMeasureSpec((width * isolated.resources.displayMetrics.density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            }
            layout()
            val avatar = root.findViewById<android.widget.ImageView>(R.id.avatar_main)
            val frame = root.findViewById<View>(R.id.avatar_container)
            val image = root.findViewById<android.widget.ImageView>(R.id.card_image)
            check(frame.visibility == View.VISIBLE && avatar.drawable != null)
            val shownWidth = image.width
            val shownKey = WidgetUpdateKey.create(isolated, listOf(item), null, settings, width, 1000, true)
            val measuredBefore = WidgetLayout.measurementCount
            settings.customHideAppIcon = true
            val hiddenKey = WidgetUpdateKey.create(isolated, listOf(item), null, settings, width, 1000, true)
            check(shownKey != hiddenKey)
            views().reapply(isolated, root)
            layout()
            check(frame.visibility == View.GONE && avatar.drawable == null)
            check(image.width > shownWidth) { "Hiding the app icon did not release its horizontal space" }
            check(WidgetLayout.measurementCount > measuredBefore) { "Icon change reused stale row geometry" }
            val ordinary = item.copy(isCustomContent = false)
            views(ordinary).reapply(isolated, root)
            layout()
            check(frame.visibility == View.VISIBLE) { "Hide app icon affected an ordinary notification" }
            settings.customHideAppIcon = false
            views().reapply(isolated, root)
            layout()
            check(frame.visibility == View.VISIBLE && avatar.drawable != null)
        }
        check(CustomNotificationSnapshot.stats.attempts == originalRenders)
        // Keep the original full-width content scale and packing matrix as well.
        settings.customHideAppIcon = true
        for (width in listOf(180, 398, 600)) {
            val heights = (0..2).map { size ->
                settings.widgetScale = size
                val selected = CustomNotificationSnapshot.render(targetContext, remote, "android", WidgetRows.scaleFactor(size))!!
                val sizedItem = item.copy(previewImage = selected)
                val root = WidgetRenderer.createViews(isolated, listOf(sizedItem), settings, null,
                    WidgetRows.scaleFactor(size), width, 1000).apply(isolated, FrameLayout(isolated))
                root.measure(View.MeasureSpec.makeMeasureSpec((width * isolated.resources.displayMetrics.density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                root.findViewById<View>(R.id.card_image).measuredHeight.also { selected.recycle() }
            }
            check(heights[0] < heights[1] && heights[1] < heights[2]) {
                "Custom content ignores size selector at width=$width: $heights"
            }
        }
        for (mode in 1..2) check(NotificationPrivacy.redact(item, mode).previewImage == null)
        val density = isolated.resources.displayMetrics.density
        for (size in 0..2) for (width in listOf(180, 299, 300, 398, 600)) {
            settings.widgetScale = size
            val scale = WidgetRows.scaleFactor(size)
            fun views(card: NotificationCard) = WidgetRenderer.createViews(isolated, listOf(card), settings,
                null, scale, width, 1000)
            val root = views(item).apply(isolated, FrameLayout(isolated))
            fun layout() {
                root.measure(View.MeasureSpec.makeMeasureSpec((width * density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            }
            layout()
            val image = root.findViewById<View>(R.id.card_image)
            check(image.height <= kotlin.math.ceil(120f * scale * density).toInt())
            check(root.findViewById<View>(R.id.card_header).visibility == View.GONE)
            // A normal photo-only card must keep its app identity, and reapply must reset geometry.
            val ordinary = item.copy(isCustomContent = false)
            views(ordinary).reapply(isolated, root)
            layout()
            check(root.findViewById<View>(R.id.card_header).visibility == View.VISIBLE)
            check(root.findViewById<View>(R.id.avatar_container).visibility == View.VISIBLE)
            check(image.height == (64f * scale * density + .5f).toInt())
            views(item).reapply(isolated, root)
            layout()
            val items = List(12) { item.copy(key = "custom-$it") }
            val height = 220
            val packed = WidgetRenderer.createViews(isolated, items, settings, null, scale, width, height)
                .apply(isolated, FrameLayout(isolated))
            packed.measure(View.MeasureSpec.makeMeasureSpec((width * density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            check(packed.measuredHeight <= (height * density + .5f).toInt()) { "Custom cards clip: $width/$size" }
        }
        // Equal heights with different widths must produce distinct measurement cache entries.
        settings.widgetScale = 1
        WidgetLayout.clearCache()
        WidgetRenderModel.build(listOf(item), settings, null, 398, 1000, isolated)
        val before = WidgetLayout.measurementCount
        val narrow = Bitmap.createBitmap(40, snapshot.height, Bitmap.Config.ARGB_8888)
        WidgetRenderModel.build(listOf(item.copy(previewImage = narrow)), settings, null, 398, 1000, isolated)
        check(WidgetLayout.measurementCount > before)
        check(CardGrouper.groupOngoing(listOf(item.copy(ongoing = true)))?.text == item.appName)
        settings.contentMode = 1
        check(WidgetRenderModel.prepare(listOf(item), settings, null, isolated).first.single().previewImage == null)
        settings.contentMode = 0
        settings.compactMode = true
        check(WidgetRenderModel.prepare(listOf(item), settings, null, isolated).first.single().previewImage == null)
        settings.compactMode = false
        settings.customHideAppIcon = false
    }

    private fun checkHeaderWidth() {
        settings.contentMode = 0
        settings.compactMode = false
        for (fontScale in listOf(1f, 1.5f)) {
            val narrowerWidths = mutableMapOf<Pair<Int, Int>, Int>()
            val config = android.content.res.Configuration(targetContext.resources.configuration).apply { this.fontScale = fontScale }
            val context = object : ContextWrapper(targetContext.createConfigurationContext(config)) {
                override fun getSharedPreferences(name: String, mode: Int) = isolated.getSharedPreferences(name, mode)
            }
            val density = context.resources.displayMetrics.density
            for (size in 0..2) for (width in listOf(180, 356, 600)) for (count in listOf(1, 2, 12, 123)) {
                settings.widgetScale = size
                val item = card("wide-header").copy(senderName = "Very long sender name ".repeat(20), groupCount = count)
                val views = WidgetRenderer.createViews(context, listOf(item), settings, null,
                    WidgetRows.scaleFactor(size), width, 1000)
                val root = views.apply(context, FrameLayout(context))
                root.measure(View.MeasureSpec.makeMeasureSpec((width * density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                val name = root.findViewById<TextView>(R.id.app_name)
                val parent = name.parent as android.view.ViewGroup
                val badge = root.findViewById<View>(R.id.card_author_count)
                val time = root.findViewById<TextView>(R.id.card_time)
                check(name.right <= time.left) { "Author overlaps time: $width/$size/$fontScale" }
                check(time.right <= parent.width) { "Time leaves the header: $width/$size/$fontScale" }
                if (count > 1) check(name.right <= badge.left && badge.right <= time.left) { "Group count overlaps name/time: $width/$size/$fontScale" }
                if (width == 356) narrowerWidths[size to count] = name.width
                if (width == 600) check(name.width > narrowerWidths.getValue(size to count)) { "Author width did not grow with available space" }
                if (width == 600 && size == 1 && fontScale == 1f) {
                    check(name.width > 180 * density) { "Author still has the fixed 180dp cap" }
                }
                val body = root.findViewById<TextView>(R.id.card_text)
                val column = root.findViewById<View>(R.id.card_content_column)
                check(body.width == column.width) { "Message body does not fill the text column" }
                val short = item.copy(senderName = "Buddy ♥", title = "", text = "H\nH")
                WidgetRenderer.createViews(context, listOf(short), settings, null, WidgetRows.scaleFactor(size), width, 1000).reapply(context, root)
                root.measure(View.MeasureSpec.makeMeasureSpec((width * density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                val previous = if (count > 1) badge else name
                check(time.left - previous.right <= 8 * WidgetRows.scaleFactor(size) * density) { "Time is detached from the author/count: $width/$size/$fontScale/$count" }
                if (width == 356 && size == 1 && fontScale == 1f && count == 2) {
                    val screenshot = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                    root.draw(Canvas(screenshot))
                    File(targetContext.cacheDir, "audit-notification-header.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    screenshot.recycle()
                }
            }
        }
        settings.widgetScale = 1
    }

    private fun checkPreviewStage() {
        settings.contentMode = 0
        settings.compactMode = false
        settings.widgetScale = 1
        val density = isolated.resources.displayMetrics.density
        val items = (1..8).map { card("preview$it") }
        val views = WidgetRenderer.createViews(isolated, items, settings, null, 1f, 393, 261)
        fun measure(stage: WidgetPreviewStage, width: Int) {
            stage.measure(View.MeasureSpec.makeMeasureSpec((width * density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            stage.layout(0, 0, stage.measuredWidth, stage.measuredHeight)
        }
        for (width in listOf(180, 356, 600)) {
            val stage = WidgetPreviewStage(isolated)
            stage.show(views, 393)
            measure(stage, width)
            val child = stage.getChildAt(0)
            val right = child.left + child.width * child.scaleX
            val bottom = child.top + child.height * child.scaleY
            check(child.left >= stage.paddingLeft)
            check(child.top >= stage.paddingTop)
            check(right <= stage.width - stage.paddingRight + 1)
            check(bottom <= stage.height - stage.paddingBottom + 1) { "Preview clips its footer" }
            check(kotlin.math.abs(child.left - (stage.width - right)) <= 2) { "Preview is not horizontally centered" }
            check(child.scaleX == child.scaleY)
            val natural = views.apply(isolated, FrameLayout(isolated))
            natural.measure(View.MeasureSpec.makeMeasureSpec(child.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            check(child.height == natural.measuredHeight) { "Preview reserves empty widget host height" }
            check(stage.height - stage.paddingTop - stage.paddingBottom - child.height * child.scaleY < 2f) {
                "Preview leaves empty space below its content"
            }
            check(kotlin.math.abs(child.left - stage.paddingLeft) <= 1) { "Preview leaves an unused side gutter" }
            check(kotlin.math.abs(right - (stage.width - stage.paddingRight)) <= 1) { "Preview does not fill the available width" }
            check(child.findViewById<View>(R.id.widget_overflow_row).visibility == View.VISIBLE)
            stage.showMessage("No notifications")
            measure(stage, width)
            check(stage.childCount == 1 && stage.getChildAt(0) is TextView)
            check(stage.height <= (160 * density + 1).toInt()) { "Empty preview retained its old height" }
        }

    }

    private fun checkScaleTransitions() {
        settings.contentMode = 0
        settings.compactMode = false
        settings.musicPillEnabled = true
        val items = (1..14).map { card("scale$it").copy(groupCount = 2) }
        val music = MusicTrack("player", "Track", "Author", null)
        fun views(size: Int): android.widget.RemoteViews {
            settings.widgetScale = size
            return WidgetRenderer.createViews(isolated, items, settings, music, WidgetRows.scaleFactor(size), 356, 4000)
        }
        val density = isolated.resources.displayMetrics.density
        fun layout(root: View) {
            root.measure(View.MeasureSpec.makeMeasureSpec((356 * density + .5f).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
        val normal = views(1).apply(isolated, FrameLayout(isolated))
        layout(normal)
        val normalFont = normal.findViewById<TextView>(R.id.card_text).textSize
        val normalAvatar = normal.findViewById<View>(R.id.avatar_main).width
        val reused = views(1).apply(isolated, FrameLayout(isolated))
        val dimensions = listOf(R.id.avatar_container, R.id.avatar_main, R.id.app_icon_badge_frame,
            R.id.card_author_count, R.id.card_group_badge, R.id.music_art_container, R.id.music_activity,
            R.id.widget_overflow_center, R.id.widget_overflow_row)
        val fonts = listOf(R.id.app_name, R.id.card_title, R.id.card_text, R.id.card_time,
            R.id.card_author_count, R.id.widget_overflow_center, R.id.music_title, R.id.music_artist)
        for (size in listOf(0, 1, 2, 1, 0, 2, 1)) {
            views(size).reapply(isolated, reused)
            layout(reused)
            val font = reused.findViewById<TextView>(R.id.card_text).textSize
            val avatar = reused.findViewById<View>(R.id.avatar_main).width
            when (size) {
                0 -> { check(font < normalFont); check(avatar < normalAvatar) }
                2 -> { check(font > normalFont); check(avatar > normalAvatar) }
                1 -> {
                    check(kotlin.math.abs(font - normalFont) < .01f)
                    check(avatar == normalAvatar)
                    check(reused.paddingLeft == normal.paddingLeft)
                    for (id in fonts) check(kotlin.math.abs(reused.findViewById<TextView>(id).textSize - normal.findViewById<TextView>(id).textSize) < .01f)
                    for (id in dimensions) {
                        val actual = reused.findViewById<View>(id)
                        val expected = normal.findViewById<View>(id)
                        check(actual.layoutParams.width == expected.layoutParams.width)
                        check(actual.layoutParams.height == expected.layoutParams.height)
                        check(actual.paddingLeft == expected.paddingLeft)
                    }
                }
            }
        }
        settings.widgetScale = 1
    }
}
