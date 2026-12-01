package com.aodcards

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.view.View
import android.util.TypedValue
import android.widget.RemoteViews
import java.util.Date

object WidgetRows {
    private const val NOTIFICATION_BODY_SP = 13f
    private val icons = android.util.LruCache<String, Bitmap>(64)
    private val notificationIcons = android.util.LruCache<Pair<Icon, Int>, Bitmap>(16)
    const val MAX_VISIBLE_CARDS = 12
    private const val NOTIFICATION_INSET_DP = 8f
    internal fun notificationInsetPx(context: Context, scale: Float): Int =
        (NOTIFICATION_INSET_DP * scale * context.resources.displayMetrics.density + .5f).toInt()

    fun scaleFactor(size: Int): Float = when (size.coerceIn(0, 2)) { 0 -> .85f; 2 -> 1.15f; else -> 1f }
    private fun musicSubtitle(context: Context, track: MusicTrack) = if (track.paused) {
        context.getString(R.string.music_paused) + if (track.artist.isNotBlank()) " · ${track.artist}" else ""
    } else track.artist.ifBlank { context.getString(R.string.music_playing) }

    private fun RemoteViews.setShown(id: Int, shown: Boolean) =
        setViewVisibility(id, if (shown) View.VISIBLE else View.GONE)

    private fun setImage(views: RemoteViews, id: Int, bitmap: Bitmap?) {
        if (bitmap == null) views.setImageViewResource(id, 0)
        else views.setImageViewBitmap(id, bitmap)
    }

    fun applyMusic(context: Context, views: RemoteViews, track: MusicTrack?, scale: Float = 1f, widthDp: Int = 360) {
        views.setShown(R.id.music_pill, track != null)
        if (track == null) {
            views.setTextViewText(R.id.music_title, "")
            views.setTextViewText(R.id.music_artist, "")
            setImage(views, R.id.music_art, null)
            return
        }
        views.setTextViewText(R.id.music_title, track.title)
        views.setTextViewText(R.id.music_artist, musicSubtitle(context, track))
        views.setTextColor(R.id.music_artist, 0xFFD0D0D6.toInt())
        val hasArtwork = track.artwork != null
        views.setShown(R.id.music_art, hasArtwork)
        views.setViewVisibility(R.id.music_placeholder, if (hasArtwork) View.GONE else View.VISIBLE)
        setImage(views, R.id.music_art, track.artwork?.let(::roundedMusicArtwork))
        applyMusicScale(context = context, views = views, scale = scale, widthDp = widthDp)
        views.setColorStateList(R.id.music_pill, "setBackgroundTintList",
            ColorStateList.valueOf(MusicCardColor.forPackage(context, track.packageName)))
    }

    // clipToOutline is not applied by the software Canvas used for the Samsung
    // surface. Bake the outline into artwork that is drawn into the widget bitmap.
    internal fun roundedMusicArtwork(source: Bitmap): Bitmap = roundedArtwork(source, 10f / 44f)

    private fun roundedArtwork(source: Bitmap, radiusFraction: Float): Bitmap {
        val side = 128
        val shader = android.graphics.BitmapShader(source,
            android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
        val scale = maxOf(side.toFloat() / source.width, side.toFloat() / source.height)
        shader.setLocalMatrix(android.graphics.Matrix().apply {
            setScale(scale, scale)
            postTranslate((side - source.width * scale) / 2f, (side - source.height * scale) / 2f)
        })
        return Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply {
            val radius = side * radiusFraction
            Canvas(this).drawRoundRect(0f, 0f, side.toFloat(), side.toFloat(), radius, radius,
                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or
                    android.graphics.Paint.FILTER_BITMAP_FLAG).apply { this.shader = shader })
        }
    }

    fun notificationRow(context: Context, card: NotificationCard, prefs: SettingsRepository,
        widgetScale: Float, widthDp: Int, colorContext: Context = context): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_notification_row)
        views.setViewVisibility(R.id.card_shell, View.VISIBLE)
        val scale = if (card.isCustomContent && card.previewImage != null && prefs.customNotificationsEnabled)
            scaleFactor(prefs.effectiveCustomNotificationScale) else widgetScale
        val appIcon = icons.get(card.packageName) ?: runCatching { drawableToBitmap(runCatching { context.packageManager.getApplicationIcon(card.packageName) }.getOrElse { context.packageManager.defaultActivityIcon }) }.getOrNull()?.also { icons.put(card.packageName, it) }
        val isGrouped = card.isCollapsedGroup && !card.isOngoingGroup
        val hideAppIcon = card.isCustomContent && card.previewImage != null && prefs.customHideAppIcon
        val customRow = card.isCustomContent && card.previewImage != null && !card.isOngoingGroup && !isGrouped
        val showSender = card.senderImage != null && !isGrouped && !card.isBigPicture && !customRow
        bindAvatar(context, views, card, appIcon, showSender, customRow, hideAppIcon)
        val thumbnail = if (isGrouped || card.isBigPicture) card.senderImage else null
        val usePhotoOutline = card.isBigPicture && !isGrouped
        val alreadyMasked = usePhotoOutline && thumbnail != null && thumbnail.hasAlpha() &&
            thumbnail.getPixel(0, 0) ushr 24 == 0 &&
            thumbnail.getPixel(thumbnail.width - 1, 0) ushr 24 == 0 &&
            thumbnail.getPixel(0, thumbnail.height - 1) ushr 24 == 0 &&
            thumbnail.getPixel(thumbnail.width - 1, thumbnail.height - 1) ushr 24 == 0
        views.setInt(R.id.card_group_thumbnail, "setBackgroundResource",
            when {
                alreadyMasked -> android.R.color.transparent
                usePhotoOutline -> R.drawable.notification_thumbnail_background
                else -> R.drawable.avatar_circle
            })
        setImage(views, R.id.card_group_thumbnail,
            if (usePhotoOutline && !alreadyMasked) thumbnail?.let { roundedArtwork(it, 5f / 36f) }
            else thumbnail)
        views.setShown(R.id.card_group_thumbnail, thumbnail != null)
        views.setTextViewText(R.id.card_group_count_right, if (isGrouped) card.groupCount.toString() else "")
        views.setShown(R.id.card_group_count_right, isGrouped)
        val sender = card.senderName?.takeIf { it.isNotBlank() }
        views.setTextViewText(R.id.app_name, card.conversationTitle ?: sender ?: card.appName)
        val time = card.displayTime?.let { android.text.format.DateFormat.getTimeFormat(context).format(Date(it)) }.orEmpty()
        views.setTextViewText(R.id.card_time, time)
        views.setViewVisibility(R.id.card_time, if (time.isEmpty()) View.GONE else View.VISIBLE)
        // Keep the count beside short names, but let long names use the entire
        // available header instead of truncating at an arbitrary 180dp.
        val metrics = context.resources.displayMetrics
        val timePaint = android.text.TextPaint().apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f * scale, metrics)
        }
        fun badgeWidth(minimumDp: Float, textSp: Float, count: Int): Float {
            val paint = android.text.TextPaint().apply {
                textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSp * scale, metrics)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            return maxOf(minimumDp * scale * metrics.density,
                paint.measureText(count.toString()) + 8f * scale * metrics.density)
        }
        val inlineCount = card.reportedConversationCount ?: card.groupCount
        val showInlineCount = inlineCount > 1 && !card.isOngoingGroup && !isGrouped
        val inlineBadgeWidth = badgeWidth(18f, 11f, inlineCount)
        val groupBadgeWidth = badgeWidth(22f, 12f, card.groupCount)
        val countPaint = android.text.TextPaint().apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f * scale, metrics)
        }
        // Keep the thumbnail and counter in the same position for one to three digits.
        // Allow larger counts to expand so they remain readable.
        val widestDigit = ('0'..'9').maxOf { countPaint.measureText(it.toString()) }
        val countWidth = kotlin.math.ceil(maxOf(widestDigit * 3, countPaint.measureText(card.groupCount.toString())) + 4f * scale * metrics.density)
        val thumbnailEndInset = if (card.isBigPicture && !isGrouped && thumbnail != null) 20f else 0f
        val thumbnailReserve = if (thumbnail != null) (44f + thumbnailEndInset) * scale * metrics.density else 0f
        val countReserve = thumbnailReserve + if (isGrouped) 8f * scale * metrics.density + countWidth
            else if (showInlineCount) inlineBadgeWidth + 6f * scale * metrics.density else 0f
        val compact = widthDp < 300
        val insetPx = notificationInsetPx(context, widgetScale)
        val reservedDp = (4f + if (compact) 20f else 28f) * widgetScale +
            (if (hideAppIcon) 0f else 46f + if (compact) 9f else 14f) * widgetScale +
            if (time.isEmpty()) 0f else 5f * scale
        val nameWidth = (widthDp * metrics.density - 2 * insetPx - reservedDp * metrics.density - countReserve - timePaint.measureText(time)).toInt() - 4
        views.setInt(R.id.app_name, "setMaxWidth", nameWidth.coerceAtLeast(1))
        views.setShown(R.id.card_header, !card.isOngoingGroup && !customRow)
        views.setTextViewText(R.id.card_group_badge, card.groupCount.toString())
        views.setShown(R.id.card_group_badge, card.isOngoingGroup)
        views.setTextViewText(R.id.card_author_count, if (showInlineCount) inlineCount.toString() else "")
        views.setShown(R.id.card_author_count, showInlineCount)
        views.setViewVisibility(R.id.avatar_container, if (card.isOngoingGroup || hideAppIcon) View.GONE else View.VISIBLE)
        val title = if (card.conversationTitle != null) sender.orEmpty() else card.title
        val showTitle = title.isNotBlank() && !card.isOngoingGroup
        views.setTextViewText(R.id.card_title, title)
        views.setShown(R.id.card_title, showTitle)
        val bodyLines = if (showTitle) (prefs.maxTextLines - 1).coerceAtLeast(1) else prefs.maxTextLines
        val bodyVisible = (prefs.showText || card.ongoing) && card.text.isNotBlank()
        val body = if (bodyVisible && '\n' in card.text && card.conversationTitle == null && card.isConversation &&
            card.groupCount > 1 && !isGrouped) {
            val density = metrics.density
            fun px(dp: Float) = (dp * scale * density + .5f).toInt()
            val bodyWidth = ((widthDp * density + .5f).toInt() - 2 * px(2f) - 2 * px(if (compact) 10f else 14f) - 2 * insetPx - px(46f) - px(if (compact) 9f else 14f) - 2).coerceAtLeast(1)
            lastVisibleLines(card.text, bodyLines, bodyWidth, context, scale)
        } else if (bodyVisible) card.text else ""
        views.setTextViewText(R.id.card_text, body)
        views.setShown(R.id.card_text, bodyVisible)
        val badgeTextInset = if (card.isOngoingGroup) (groupBadgeWidth + 10f * scale * metrics.density + .5f).toInt() else 0
        views.setViewPadding(R.id.card_text, 0, 0, badgeTextInset, 0)
        views.setShown(R.id.card_image, card.previewImage != null)
        setImage(views, R.id.card_image, card.previewImage)
        views.setInt(R.id.card_text, "setMaxLines", bodyLines)
        views.setInt(R.id.card_shell, "setBackgroundResource", surfaceForScale(widgetScale))
        views.setColorStateList(R.id.card_shell, "setBackgroundTintList",
            ColorStateList.valueOf(colorContext.getColor(R.color.notification_card_fill)))
        val primary = colorContext.getColor(R.color.notification_card_text)
        val muted = colorContext.getColor(R.color.notification_card_muted_text)
        views.setTextColor(R.id.app_name, primary)
        views.setTextColor(R.id.card_title, primary)
        views.setTextColor(R.id.card_author_count, primary)
        views.setTextColor(R.id.card_group_badge, primary)
        views.setTextColor(R.id.card_time, muted)
        views.setTextColor(R.id.card_group_count_right, muted)
        views.setTextColor(R.id.card_text, colorContext.getColor(R.color.notification_card_secondary_text))
        applyCardScale(context, views, scale, compact, widgetScale)
        views.setViewLayoutMargin(R.id.card_group_thumbnail, RemoteViews.MARGIN_END,
            thumbnailEndInset * scale, TypedValue.COMPLEX_UNIT_DIP)
        // The shared widget style owns the outer geometry; custom size only affects content.
        for (edge in listOf(RemoteViews.MARGIN_START, RemoteViews.MARGIN_END, RemoteViews.MARGIN_BOTTOM)) {
            views.setViewLayoutMargin(R.id.card_shell, edge, insetPx.toFloat(), TypedValue.COMPLEX_UNIT_PX)
        }
        views.setShown(R.id.card_stack_edge, isGrouped)
        if (isGrouped) {
            val stack = R.id.card_stack_edge
            val dp = TypedValue.COMPLEX_UNIT_DIP
            views.setViewLayoutHeight(stack, 4f * widgetScale, dp)
            for (edge in listOf(RemoteViews.MARGIN_START, RemoteViews.MARGIN_END)) {
                views.setViewLayoutMargin(stack, edge, 34f * widgetScale, dp)
            }
            views.setViewLayoutMargin(stack, RemoteViews.MARGIN_BOTTOM, 4f * widgetScale, dp)
            views.setColorStateList(stack, "setBackgroundTintList",
                ColorStateList.valueOf(colorContext.getColor(R.color.notification_card_stack_fill)))
        }
        if (hideAppIcon) views.setViewLayoutMargin(R.id.card_content_column, RemoteViews.MARGIN_START, 0f, TypedValue.COMPLEX_UNIT_PX)
        if (customRow) {
            val density = metrics.density
            fun px(value: Float) = (value * scale * density + .5f).toInt()
            fun sharedPx(value: Float) = (value * widgetScale * density + .5f).toInt()
            val horizontalPad = if (hideAppIcon) px(18f) else sharedPx(if (compact) 10f else 14f)
            views.setInt(R.id.card_shell, "setMinimumHeight", px(48f))
            views.setViewPadding(R.id.card_shell, horizontalPad, px(12f), horizontalPad, px(12f))
            // Width is already the host's final width; only insets scale with the style.
            // Match the rounded pixel arithmetic used by the actual RemoteViews tree.
            val rootPadding = (2f * widgetScale * density + .5f).toInt()
            val iconGap = if (hideAppIcon) 0 else sharedPx(if (compact) 9f else 14f)
            val iconReserve = if (hideAppIcon) 0 else sharedPx(46f) + iconGap
            val innerPx = ((widthDp * density + .5f).toInt() - 2 * rootPadding -
                2 * insetPx - 2 * horizontalPad - iconReserve).coerceAtLeast(1)
            val image = requireNotNull(card.previewImage)
            val heightPx = minOf(innerPx * image.height.toFloat() / image.width,
                120f * scale * density)
            views.setViewLayoutMargin(R.id.card_content_column, RemoteViews.MARGIN_START, iconGap.toFloat(), TypedValue.COMPLEX_UNIT_PX)
            views.setViewLayoutMargin(R.id.card_image, RemoteViews.MARGIN_TOP, 0f, TypedValue.COMPLEX_UNIT_PX)
            views.setViewLayoutHeight(R.id.card_image, kotlin.math.ceil(heightPx).toFloat(), TypedValue.COMPLEX_UNIT_PX)
        }
        views.setViewLayoutWidth(R.id.card_group_count_right, countWidth, TypedValue.COMPLEX_UNIT_PX)
        views.setViewLayoutWidth(R.id.card_author_count, kotlin.math.ceil(inlineBadgeWidth).toFloat(), TypedValue.COMPLEX_UNIT_PX)
        views.setViewLayoutWidth(R.id.card_group_badge, kotlin.math.ceil(groupBadgeWidth).toFloat(), TypedValue.COMPLEX_UNIT_PX)
        return views
    }

    /** TextView truncates multiline text at the end; conversations need the newest lines. */
    internal fun lastVisibleLines(text: String, maxLines: Int, widthPx: Int, context: Context, scale: Float): String {
        if (text.isEmpty() || maxLines <= 0) return text
        val paint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, NOTIFICATION_BODY_SP * scale, context.resources.displayMetrics)
        }
        val layout = android.text.StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx.coerceAtLeast(1))
            .setAlignment(android.text.Layout.Alignment.ALIGN_NORMAL)
            .setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
        if (layout.lineCount <= maxLines) return text
        return text.substring(layout.getLineStart(layout.lineCount - maxLines)).trimStart('\n', '\r')
    }

    fun applyRootScale(context: Context, views: RemoteViews, scale: Float) {
        val density = context.resources.displayMetrics.density
        fun px(value: Float) = (value * scale * density + .5f).toInt()
        views.setViewPadding(R.id.widget_root, px(2f), px(2f), px(2f), px(2f))
    }

    private val overflowBadges = listOf(R.id.widget_overflow_left, R.id.widget_overflow_center, R.id.widget_overflow_right)

    fun applyOverflow(context: Context, views: RemoteViews, scale: Float, count: Int, position: Int) {
        val padding = (6f * scale * context.resources.displayMetrics.density + .5f).toInt()
        val dp = TypedValue.COMPLEX_UNIT_DIP
        views.setShown(R.id.widget_overflow_row, count > 0)
        views.setViewLayoutHeight(R.id.widget_overflow_row, 22f * scale, dp)
        overflowBadges.forEachIndexed { index, id ->
            views.setShown(id, count > 0 && index == position)
            views.setTextViewText(id, if (count > 0) "+$count" else "")
            views.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, 11f * scale)
            views.setViewPadding(id, padding, 0, padding, 0)
            views.setViewLayoutHeight(id, 22f * scale, dp)
            views.setViewLayoutMargin(id, RemoteViews.MARGIN_START, 28f * scale, dp)
            views.setViewLayoutMargin(id, RemoteViews.MARGIN_END, 28f * scale, dp)
        }
    }

    private fun surfaceForScale(scale: Float): Int = when {
        scale < .95f -> R.drawable.card_surface_small
        scale > 1.05f -> R.drawable.card_surface_large
        else -> R.drawable.card_surface
    }

    private fun applyCardScale(context: Context, views: RemoteViews, scale: Float, compact: Boolean, widgetScale: Float) {
        val density = context.resources.displayMetrics.density
        fun px(value: Float) = (value * scale * density + .5f).toInt()
        fun size(id: Int, width: Float? = null, height: Float? = null, itemScale: Float = scale) {
            width?.let { views.setViewLayoutWidth(id, it * itemScale, TypedValue.COMPLEX_UNIT_DIP) }
            height?.let { views.setViewLayoutHeight(id, it * itemScale, TypedValue.COMPLEX_UNIT_DIP) }
        }
        fun margin(id: Int, side: Int, value: Float) {
            views.setViewLayoutMargin(id, side, value * scale, TypedValue.COMPLEX_UNIT_DIP)
        }
        fun textSize(id: Int, value: Float) = views.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, value * scale)

        val horizontalPad = ((if (compact) 10f else 14f) * widgetScale * density + .5f).toInt()
        views.setViewPadding(R.id.card_shell, horizontalPad, px(8f), horizontalPad, px(8f))
        views.setInt(R.id.card_shell, "setMinimumHeight", px(72f))
        size(R.id.avatar_container, 46f, 46f, widgetScale); size(R.id.avatar_main, 44f, 44f, widgetScale); size(R.id.app_icon_badge_frame, 22f, 22f, widgetScale)
        size(R.id.card_group_thumbnail, 36f, 36f); margin(R.id.card_group_thumbnail, RemoteViews.MARGIN_START, 8f)
        textSize(R.id.card_group_count_right, 14f); margin(R.id.card_group_count_right, RemoteViews.MARGIN_START, 8f)
        margin(R.id.card_group_count_right, RemoteViews.MARGIN_END, 0f)
        // Clear the old white frame when a host reapplies views from an earlier build.
        views.setInt(R.id.app_icon_badge_frame, "setBackgroundColor", android.graphics.Color.TRANSPARENT)
        views.setViewPadding(R.id.app_icon_badge_frame, 0, 0, 0, 0)
        views.setViewLayoutMargin(R.id.card_content_column, RemoteViews.MARGIN_START,
            (if (compact) 9f else 14f) * widgetScale, TypedValue.COMPLEX_UNIT_DIP)
        textSize(R.id.app_name, 15f); textSize(R.id.card_time, 11f); textSize(R.id.card_title, 14f); textSize(R.id.card_text, NOTIFICATION_BODY_SP)
        margin(R.id.card_time, RemoteViews.MARGIN_START, 5f)
        margin(R.id.card_title, RemoteViews.MARGIN_TOP, 1f)
        size(R.id.card_author_count, height = 18f); textSize(R.id.card_author_count, 11f)
        margin(R.id.card_author_count, RemoteViews.MARGIN_START, 4f)
        margin(R.id.card_author_count, RemoteViews.MARGIN_END, 2f)
        size(R.id.card_group_badge, height = 22f); textSize(R.id.card_group_badge, 12f)
        margin(R.id.card_group_badge, RemoteViews.MARGIN_TOP, 5f)
        margin(R.id.card_group_badge, RemoteViews.MARGIN_END, 10f)
        size(R.id.card_image, height = 64f); margin(R.id.card_image, RemoteViews.MARGIN_TOP, 4f)
    }

    private fun applyMusicScale(context: Context, views: RemoteViews, scale: Float, widthDp: Int) {
        fun text(id: Int, size: Float) = views.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, size * scale)
        val density = context.resources.displayMetrics.density
        fun px(value: Float) = (value * scale * density + .5f).toInt()
        val compact = widthDp < 300
        val horizontalPad = px(if (compact) 10f else 14f)
        views.setViewPadding(R.id.music_pill, horizontalPad, px(6f), horizontalPad, px(6f))
        views.setInt(R.id.music_pill, "setBackgroundResource", surfaceForScale(scale))
        views.setInt(R.id.music_pill, "setMinimumHeight", px(58f))
        views.setViewLayoutHeight(R.id.music_pill, android.view.ViewGroup.LayoutParams.WRAP_CONTENT.toFloat(), TypedValue.COMPLEX_UNIT_PX)
        views.setViewLayoutWidth(R.id.music_art_container, 46f * scale, TypedValue.COMPLEX_UNIT_DIP)
        views.setViewLayoutHeight(R.id.music_art_container, 46f * scale, TypedValue.COMPLEX_UNIT_DIP)
        for (id in listOf(R.id.music_art, R.id.music_placeholder)) {
            views.setViewLayoutWidth(id, 44f * scale, TypedValue.COMPLEX_UNIT_DIP)
            views.setViewLayoutHeight(id, 44f * scale, TypedValue.COMPLEX_UNIT_DIP)
        }
        views.setViewLayoutWidth(R.id.music_activity, 24f * scale, TypedValue.COMPLEX_UNIT_DIP)
        views.setViewLayoutHeight(R.id.music_activity, 24f * scale, TypedValue.COMPLEX_UNIT_DIP)
        val inset = notificationInsetPx(context, scale).toFloat()
        views.setViewLayoutMargin(R.id.music_pill, RemoteViews.MARGIN_START, inset, TypedValue.COMPLEX_UNIT_PX)
        views.setViewLayoutMargin(R.id.music_pill, RemoteViews.MARGIN_END, inset, TypedValue.COMPLEX_UNIT_PX)
        views.setViewLayoutMargin(R.id.music_info, RemoteViews.MARGIN_START, (if (compact) 9f else 14f) * scale, TypedValue.COMPLEX_UNIT_DIP)
        views.setViewLayoutMargin(R.id.music_pill, RemoteViews.MARGIN_BOTTOM, 5f * scale, TypedValue.COMPLEX_UNIT_DIP)
        text(R.id.music_title, 14f); text(R.id.music_artist, 12f); text(R.id.music_placeholder, 22f); text(R.id.music_activity, 13f)
    }

    private fun bindAvatar(context: Context, views: RemoteViews, card: NotificationCard,
        appIcon: Bitmap?, showSender: Boolean, customRow: Boolean, hideAppIcon: Boolean) {
        val notificationIcon = card.notificationIcon.takeIf { !showSender && !customRow }
            ?.let { notificationCardIcon(context, it, card.notificationIconBackground) }
        val avatar = when {
            customRow && hideAppIcon -> null
            showSender -> card.senderImage
            else -> notificationIcon ?: appIcon
        }
        views.setInt(R.id.avatar_main, "setBackgroundResource",
            if (notificationIcon != null || showSender && card.hasCompositeAvatar) android.R.color.transparent
            else R.drawable.avatar_circle)
        setImage(views, R.id.avatar_main, avatar)
        val showAppBadge = showSender && !card.hasCompositeAvatar
        views.setShown(R.id.app_icon_badge_frame, showAppBadge)
        setImage(views, R.id.app_icon_badge, if (showAppBadge) appIcon else null)
    }

    private fun notificationCardIcon(context: Context, icon: Icon, backgroundColor: Int): Bitmap? {
        val key = icon to backgroundColor
        notificationIcons.get(key)?.let { return it }
        val drawable = NotificationIcons.loadSmallIcon(context, icon)?.mutate() ?: return null
        val size = 128
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        NotificationIcons.cardBackground(context, backgroundColor).apply {
            setBounds(0, 0, size, size)
            draw(canvas)
        }
        val inset = NotificationIcons.cardIconInset(context, size)
        drawable.setTint(0xFFFAFAFA.toInt())
        drawable.setBounds(inset, inset, size - inset, size - inset)
        drawable.draw(canvas)
        notificationIcons.put(key, bitmap)
        return bitmap
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, 64, 64)
        drawable.draw(canvas)
        return bitmap
    }
}
