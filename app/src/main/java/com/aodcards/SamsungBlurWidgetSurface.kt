package com.aodcards

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import kotlin.math.roundToInt

/** Keeps the LockStar slot full size while each notification CheckBox owns its own blur background. */
internal object SamsungBlurWidgetSurface {
    private data class BlurApi(
        val builder: java.lang.reflect.Constructor<*>,
        val setRadius: java.lang.reflect.Method,
        val setCornerRadius: java.lang.reflect.Method,
        val setColor: java.lang.reflect.Method,
        val build: java.lang.reflect.Method,
        val apply: java.lang.reflect.Method
    )

    private val api by lazy {
        runCatching {
            val info = Class.forName("android.view.SemBlurInfo")
            val builder = Class.forName("android.view.SemBlurInfo\$Builder")
            val int = Int::class.javaPrimitiveType
            BlurApi(
                builder.getConstructor(int),
                builder.getMethod("setRadius", int),
                builder.getMethod("setBackgroundCornerRadius", Float::class.javaPrimitiveType),
                builder.getMethod("setBackgroundColor", int),
                builder.getMethod("build"),
                RemoteViews::class.java.getMethod("semSetBlurInfo", int, info)
            )
        }.getOrNull()
    }

    val available: Boolean get() = SamsungWidgetSurface.available && api != null

    // A scaled layer starts at translationY + (1 - scaleY) * pivotY.
    // Samsung XML can animate to a constant zero while each row starts at its own offset.
    internal fun movePivot(delta: Int, scaleY: Float): Float =
        if (kotlin.math.abs(1f - scaleY) < .001f) 0f else delta / (1f - scaleY)

    internal fun timedAnimator(context: Context, animator: Int, durationMs: Int): Int {
        val array = when (animator) {
            R.animator.widget_card_appear -> R.array.widget_card_appear_timings
            R.animator.widget_card_enter -> R.array.widget_card_enter_timings
            R.animator.widget_card_exit -> R.array.widget_card_exit_timings
            R.animator.widget_card_move -> R.array.widget_card_move_timings
            R.animator.widget_card_move_after_exit -> R.array.widget_card_move_after_exit_timings
            else -> return animator
        }
        val variants = context.resources.obtainTypedArray(array)
        return try { variants.getResourceId(durationMs / 100 - 1, animator) }
        finally { variants.recycle() }
    }

    fun create(context: Context, settings: SettingsRepository, root: ViewGroup,
        hasMusic: Boolean, hasOverflow: Boolean, animations: Map<Int, Int> = emptyMap(),
        oldTops: List<Int?> = emptyList(), recordTop: ((Int, Int) -> Unit)? = null, exitTops: List<Int?> = emptyList()): RemoteViews? {
        val blur = api ?: return null
        val animate = SamsungWidgetSurface.boundsAnimator ?: return null
        if (!SamsungWidgetSurface.supportsSize(context, root.width, root.height)) return null
        fun boundsOf(child: View) = Rect(0, 0, child.width, child.height).also {
            root.offsetDescendantRectToMyCoords(child, it)
        }
        val panel = root.findViewById<ViewGroup>(R.id.widget_notification_container) ?: return null
        val bounds = boundsOf(panel)
        if (bounds.isEmpty || !Rect(0, 0, root.width, root.height).contains(bounds)) return null

        val bitmapWidth = context.resources.getInteger(R.integer.lockstar_fixed_blur_bitmap_width_px)
        val cardHeight = context.resources.getInteger(R.integer.lockstar_fixed_card_bitmap_height_px)
        val layerHeight = context.resources.getInteger(R.integer.lockstar_fixed_aux_bitmap_height_px)
        val density = context.resources.displayMetrics.density
        val info = blur.builder.newInstance(0) // BLUR_MODE_WINDOW
        blur.setRadius.invoke(info, (44f * density).roundToInt())
        blur.setCornerRadius.invoke(info, cardHeight / 2f)
        blur.setColor.invoke(info, settings.cardTheme.colorContext(context).getColor(R.color.notification_card_blur_fill))
        val blurInfo = blur.build.invoke(info)
        val views = RemoteViews(context.packageName, if (settings.tapToUnlockEnabled)
            R.layout.widget_cards_blurred_tap_unlock else R.layout.widget_cards_blurred,
            LockStarLauncher.rootOverride(settings))
        val px = TypedValue.COMPLEX_UNIT_PX
        views.setViewLayoutWidth(R.id.widget_root, root.width.toFloat(), px)
        views.setViewLayoutHeight(R.id.widget_root, root.height.toFloat(), px)
        views.setInt(R.id.widget_root, "setLayoutDirection", View.LAYOUT_DIRECTION_LTR)
        // LockStar can skip measuring/layout on a display switch. Set both the
        // root and its children directly; each child's transform is relative to
        // the widget origin and follows the slot when the user moves it.
        animate.invoke(views, R.id.widget_root, R.animator.widget_surface_bounds)
        if (settings.tapToUnlockEnabled) {
            views.setOnClickPendingIntent(R.id.widget_root, UnlockActivity.pendingIntent(context))
        }
        LockStarLauncher.bind(context, views)

        fun bitmapLayer(area: Rect, card: Boolean = false, animation: Int? = null, pivot: Float = 0f, draw: (Canvas) -> Unit = root::draw): RemoteViews {
            val id = R.id.widget_blur_layer
            val bitmapHeight = if (card) cardHeight else layerHeight
            val animator = when {
                animation != null -> timedAnimator(context, animation, settings.animationDurationMs)
                card -> R.animator.widget_blur_card_bounds
                else -> R.animator.widget_blur_check_box_bounds
            }
            val bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
            bitmap.density = Bitmap.DENSITY_NONE
            val canvas = Canvas(bitmap)
            canvas.scale(bitmapWidth.toFloat() / area.width(), bitmapHeight.toFloat() / area.height())
            canvas.translate(-area.left.toFloat(), -area.top.toFloat())
            draw(canvas)
            return RemoteViews(context.packageName, R.layout.widget_blur_layer).apply {
                setViewLayoutWidth(id, bitmapWidth.toFloat(), px)
                setViewLayoutHeight(id, bitmapHeight.toFloat(), px)
                setFloat(id, "setPivotX", 0f)
                setFloat(id, "setPivotY", pivot)
                setFloat(id, "setScaleX", area.width().toFloat() / bitmapWidth)
                setFloat(id, "setScaleY", area.height().toFloat() / bitmapHeight)
                setFloat(id, "setTranslationX", area.left.toFloat())
                setFloat(id, "setTranslationY", area.top.toFloat())
                setInt(id, "setMinimumWidth", 0)
                setInt(id, "setMinimumHeight", 0)
                setFloat(id, "setAlpha", 1f)
                setIcon(id, "setButtonIcon", Icon.createWithBitmap(bitmap))
                if (!card) setInt(id, "setBackgroundResource", android.R.color.transparent)
                animate.invoke(this, id, animator)
                if (card) blur.apply.invoke(this, id, blurInfo)
            }
        }
        views.removeAllViews(R.id.widget_root)
        val stackEdges = (0 until panel.childCount).mapNotNull { index ->
            panel.getChildAt(index).findViewById<View>(R.id.card_stack_edge)
                ?.takeIf { it.visibility == View.VISIBLE }
                ?.let { it to boundsOf(it) }
        }
        if (stackEdges.isNotEmpty()) {
            val stackBounds = Rect(stackEdges.first().second)
            stackEdges.forEach { (_, area) -> stackBounds.union(area) }
            if (stackBounds.isEmpty || !bounds.contains(stackBounds)) return null
            val layer = bitmapLayer(stackBounds) { canvas ->
                for ((edge, area) in stackEdges) {
                    canvas.save()
                    canvas.translate(area.left.toFloat(), area.top.toFloat())
                    edge.draw(canvas)
                    canvas.restore()
                }
            }
            views.addStableView(R.id.widget_root, layer, WidgetRows.MAX_VISIBLE_CARDS + 2)
        }
        // Replace the bitmap placeholder with stable layers for cards, music and overflow.
        for (index in 0 until panel.childCount) {
            val shell = panel.getChildAt(index).findViewById<View>(R.id.card_shell)
            val area = boundsOf(shell)
            if (area.isEmpty || !bounds.contains(area)) return null
            // The host blur drawable supplies both the tint and the outline.
            // The foreground bitmap contains only the card's content.
            shell.background = null
            recordTop?.invoke(index, area.top)
            val destination = exitTops.getOrNull(index)
            val originalTop = area.top
            if (destination != null) area.offsetTo(area.left, destination)
            val delta = if (destination != null) originalTop - destination else (oldTops.getOrNull(index) ?: area.top) - area.top
            val pivot = movePivot(delta, area.height().toFloat() / cardHeight)
            val animation = when {
                pivot == 0f -> animations[index]
                destination != null -> R.animator.widget_card_move_after_exit
                else -> R.animator.widget_card_move
            }
            // Never recycle a fading view into the next card at this position.
            val stableId = if (animation == R.animator.widget_card_exit) WidgetRows.MAX_VISIBLE_CARDS + 3 else index
            views.addStableView(R.id.widget_root, bitmapLayer(area, card = true, animation = animation, pivot = pivot) { canvas ->
                canvas.translate(0f, (area.top - originalTop).toFloat())
                root.draw(canvas)
            }, stableId)
        }
        if (hasMusic) {
            val musicBounds = Rect(0, 0, root.width, bounds.top)
            if (!musicBounds.isEmpty) {
                views.addStableView(R.id.widget_root, bitmapLayer(musicBounds), WidgetRows.MAX_VISIBLE_CARDS)
            }
        }
        if (hasOverflow) {
            val overflow = root.findViewById<View>(R.id.widget_overflow_row)
            val overflowBounds = boundsOf(overflow)
            if (overflowBounds.intersect(0, 0, root.width, root.height)) {
                views.addStableView(R.id.widget_root, bitmapLayer(overflowBounds), WidgetRows.MAX_VISIBLE_CARDS + 1)
            }
        }
        return views
    }
}
