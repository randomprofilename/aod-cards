package com.aodcards

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import kotlin.math.roundToInt

/** Both the live widget and preview use this exact RemoteViews tree. */
object WidgetRenderer {
    const val DEFAULT_WIDTH_DP = 398
    const val DEFAULT_HEIGHT_DP = 289
    fun sizeFor(options: android.os.Bundle): Pair<Int, Int> {
        val sizes = if (android.os.Build.VERSION.SDK_INT >= 31) {
            @Suppress("DEPRECATION")
            options.getParcelableArrayList<android.util.SizeF>(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_SIZES)
                .orEmpty().filter { it.width > 0 && it.height > 0 }.distinct()
        } else emptyList()
        val size = sizes.singleOrNull()
        val width = size?.width?.toInt()?.takeIf { it > 0 }
            ?: options.getInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH).takeIf { it > 0 }
            ?: options.getInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: DEFAULT_WIDTH_DP
        val height = size?.height?.toInt()?.takeIf { it > 0 }
            ?: options.getInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it > 0 }
            ?: options.getInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT).takeIf { it > 0 } ?: DEFAULT_HEIGHT_DP
        return width to height
    }

    internal fun createLiveViews(context: Context, settings: SettingsRepository, scale: Float,
        width: Int, height: Int, screenInteractive: Boolean, plan: WidgetRenderModel,
        useFixedSurface: Boolean, useSamsungBoundsSurface: Boolean = true,
        useSamsungBlur: Boolean = false, animations: Map<Int, Int> = emptyMap(),
        oldTops: Map<String, Int> = emptyMap(), recordTop: ((Int, Int) -> Unit)? = null, afterExit: WidgetRenderModel? = null): RemoteViews {
        if (useFixedSurface) {
            val hidden = screenInteractive && !settings.showWhenScreenOn
            val empty = hidden || plan.cards.isEmpty() && plan.music == null && plan.overflow == 0
            val content by lazy {
                createViews(context, plan.cards, settings, plan.music, scale, width, height, plan = plan)
            }
            val frame by lazy { if (empty) null else drawSurface(context, content, width, height) }
            if (useSamsungBoundsSurface && SamsungWidgetSurface.available) {
                if (!empty && useSamsungBlur && plan.cards.isNotEmpty() &&
                    SamsungBlurWidgetSurface.available) {
                    runCatching {
                        val root = layoutSurface(context, content, width, height)
                        // Measure the final stack now so both animations run on the host's clock.
                        val destinations = afterExit?.takeIf { it.cards.isNotEmpty() }?.let { next ->
                            val nextRoot = layoutSurface(context, createViews(context, next.cards, settings,
                                next.music, scale, width, height, plan = next), width, height)
                            val panel = nextRoot.findViewById<ViewGroup>(R.id.widget_notification_container)
                            next.cards.mapIndexed { i, card ->
                                val shell = panel.getChildAt(i).findViewById<View>(R.id.card_shell)
                                val rect = android.graphics.Rect()
                                shell.getDrawingRect(rect)
                                nextRoot.offsetDescendantRectToMyCoords(shell, rect)
                                card.key to rect.top
                            }.toMap()
                        }.orEmpty()
                        SamsungBlurWidgetSurface.create(context, settings, root, plan.music != null, plan.overflow > 0,
                            animations, plan.cards.map { oldTops[it.key] }, recordTop,
                            plan.cards.map { destinations[it.key] })
                    }.onFailure { android.util.Log.w("AODCards", "Could not build per-card blur", it) }
                        .getOrNull()?.let { return it }
                }
                SamsungWidgetSurface.create(context, settings, frame, width, height, editorPreview = hidden)?.let { return it }
            }
            // LockStar can stop laying out new children after folding. Mount the image
            // with the same intrinsic size in both states and let XML fill the host.
            // Construct both variants directly. Samsung's RemoteViews copy omits the root override.
            fun surface() = RemoteViews(context.packageName, if (settings.tapToUnlockEnabled)
                R.layout.widget_cards_surface_tap_unlock else R.layout.widget_cards_surface,
                LockStarLauncher.rootOverride(settings)).apply {
                if (settings.tapToUnlockEnabled) {
                    setOnClickPendingIntent(R.id.widget_root, UnlockActivity.pendingIntent(context))
                }
                LockStarLauncher.bind(context, this)
                val bitmap = frame
                if (bitmap == null) setImageViewResource(R.id.widget_surface, R.drawable.widget_surface_blank)
                else setImageViewBitmap(R.id.widget_surface, bitmap)
            }
            // Samsung's host explicitly remeasures its child in onLayout when a
            // size variant changes. The fallback is selected before host bounds
            // are known. This repairs the synthetic missing-measure case, but
            // the real LockStar failure can recur when the selected size stays unchanged.
            // Both variants carry identical pixels and visibility policy.
            return RemoteViews(linkedMapOf(
                android.util.SizeF(1f, 1f) to surface(),
                android.util.SizeF(width.coerceAtLeast(2).toFloat(), height.coerceAtLeast(2).toFloat()) to surface()
            ))
        }
        return createViews(context, plan.cards, settings, plan.music, scale, width, height,
            screenInteractive, plan, enableUnlockTap = true).apply {
            setViewLayoutWidth(R.id.widget_root, width.toFloat(), TypedValue.COMPLEX_UNIT_DIP)
            setViewLayoutHeight(R.id.widget_root, height.toFloat(), TypedValue.COMPLEX_UNIT_DIP)
        }
    }

    private fun layoutSurface(context: Context, views: RemoteViews, width: Int, height: Int): ViewGroup {
        val density = context.resources.displayMetrics.density
        val widthPx = (width * density).roundToInt().coerceAtLeast(1)
        val heightPx = (height * density).roundToInt().coerceAtLeast(1)
        val root = views.apply(context, FrameLayout(context)) as ViewGroup
        root.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, widthPx, heightPx)
        return root
    }

    private fun drawSurface(context: Context, views: RemoteViews, width: Int, height: Int): Bitmap {
        val root = layoutSurface(context, views, width, height)
        val bitmap = Bitmap.createBitmap(context.resources.getDimensionPixelSize(R.dimen.widget_surface_width),
            context.resources.getDimensionPixelSize(R.dimen.widget_surface_height), Bitmap.Config.ARGB_8888)
        bitmap.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(bitmap)
        canvas.scale(bitmap.width.toFloat() / root.width, bitmap.height.toFloat() / root.height)
        root.draw(canvas)
        return bitmap
    }

    fun createViews(
        context: Context,
        cards: List<NotificationCard>,
        settings: SettingsRepository,
        music: MusicTrack?,
        scale: Float,
        width: Int,
        height: Int,
        screenInteractive: Boolean = false,
        plan: WidgetRenderModel = WidgetRenderModel.build(cards, settings, music, width, height, context),
        enableUnlockTap: Boolean = false
    ): RemoteViews {
        val unlockOnTap = enableUnlockTap && settings.tapToUnlockEnabled
        // Distinct IDs replace the host tree when disabling taps, removing both
        // the old PendingIntent and View's clickable flag without remote reflection.
        val views = RemoteViews(context.packageName,
            if (unlockOnTap) R.layout.widget_cards_dynamic_tap_unlock else R.layout.widget_cards_dynamic_passive,
            LockStarLauncher.rootOverride(settings))
        // The entire live widget, including gaps and hidden content, is a tap target.
        // In-app previews must never request an unlock.
        if (unlockOnTap) views.setOnClickPendingIntent(R.id.widget_root, UnlockActivity.pendingIntent(context))
        if (enableUnlockTap) LockStarLauncher.bind(context, views)
        val hideContent = screenInteractive && !settings.showWhenScreenOn
        // The provider sets explicit root bounds for LockStar. Hidden content is
        // cleared as well as hidden; visibility alone would retain secrets in the host.
        views.setViewVisibility(R.id.widget_root, android.view.View.VISIBLE)
        views.setViewVisibility(R.id.widget_content, if (hideContent) android.view.View.INVISIBLE else android.view.View.VISIBLE)
        WidgetRows.applyRootScale(context, views, scale)
        val orderedCards = if (hideContent) emptyList() else plan.cards
        val overflow = if (hideContent) 0 else plan.overflow
        val panel = R.id.widget_notification_container
        val inset = WidgetRows.notificationInsetPx(context, scale)
        views.setViewVisibility(panel, if (orderedCards.isEmpty()) View.GONE else View.VISIBLE)
        views.setViewPadding(panel, 0, inset, 0, 0)
        views.removeAllViews(panel)
        val colorContext = settings.cardTheme.colorContext(context)
        orderedCards.forEachIndexed { index, card ->
            val row = WidgetRows.notificationRow(context, card, settings, scale, width, colorContext)
            // Reuse positions without hashing notification keys. Each row fully binds its state.
            views.addStableView(panel, row, index)
        }
        WidgetRows.applyMusic(context, views, if (hideContent) null else plan.music, scale, width)
        WidgetRows.applyOverflow(context, views, scale, overflow, settings.overflowBadgePosition)
        return views
    }
}
