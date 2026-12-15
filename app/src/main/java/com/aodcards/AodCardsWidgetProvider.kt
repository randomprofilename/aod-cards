package com.aodcards

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log

class AodCardsWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = render(context, ids, force = true)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, widgetId: Int, newOptions: android.os.Bundle) = render(context, intArrayOf(widgetId), force = true)
    override fun onDeleted(context: Context, ids: IntArray) {
        ids.forEach { rendered.remove(it) }
        super.onDeleted(context, ids)
    }
    override fun onDisabled(context: Context) {
        rendered.evictAll()
        WidgetLayout.clearCache()
        super.onDisabled(context)
    }
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // LockStar keeps widget instances across app updates but may not request new views.
            // Requery active notifications so every display receives a fresh RemoteViews tree.
            NotificationListener.forceRefresh(context)
        }
    }

    companion object {
        internal data class Rendered(
            val key: WidgetUpdateKey, val hidden: Boolean, val slots: List<String>,
            val tops: Map<String, Int>, val privacy: NotificationPrivacy,
            val exitTarget: WidgetUpdateKey? = null
        ) {
            // Identical pixels can represent a different notification after grouping or redaction.
            fun syncSlots(next: List<String>): Rendered {
                if (exitTarget != null || slots == next) return this
                val positions = mutableMapOf<String, Int>()
                next.forEachIndexed { index, id -> tops[slots[index]]?.let { positions[id] = it } }
                return copy(slots = next, tops = positions)
            }

            // A second change interrupts the transition. Publish its final frame immediately.
            fun canAnimate(next: WidgetUpdateKey, finishExit: Boolean) =
                if (finishExit) exitTarget == next else exitTarget == null
        }

        internal fun exitDelayMs(durationMs: Int, scale: Float): Long =
            kotlin.math.ceil(durationMs * 1.65 * scale).toLong() + 50L

        private val rendered = android.util.LruCache<Int, Rendered>(32)
        private val handler = android.os.Handler(android.os.Looper.getMainLooper())
        fun renderAll(context: Context, removed: NotificationCard? = null) = render(context, null, removed = removed)
        internal fun usesFixedSurface(context: Context, settings: SettingsRepository): Boolean =
            !settings.showWhenScreenOn && supportsFixedSurface(context)

        internal fun supportsFixedSurface(context: Context): Boolean =
            Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)

        private fun render(context: Context, requestedIds: IntArray?, force: Boolean = false, removed: NotificationCard? = null, finishExit: Boolean = false) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val ids = requestedIds ?: manager.getAppWidgetIds(ComponentName(context, AodCardsWidgetProvider::class.java))
                if (ids.isEmpty()) {
                    rendered.evictAll()
                    return
                }
                val settings = SettingsRepository(context)
                val screenInteractive = NotificationListener.isScreenInteractive(context)
                val useFixedSurface = usesFixedSurface(context, settings)
                val hasAccess = CardState.hasAccess(context)
                val privacy = NotificationPrivacy.read(context)
                val snapshot = if (hasAccess) privacy.cards(NotificationListener.snapshot(), settings) else emptyList()
                val scale = WidgetRows.scaleFactor(settings.widgetScale)
                ids.forEach { widgetId ->
                    try {
                        val options = manager.getAppWidgetOptions(widgetId)
                        val hidden = screenInteractive && !settings.showWhenScreenOn
                        val cards = if (hidden) emptyList() else snapshot
                        val music = if (!hidden && settings.musicPillEnabled && hasAccess) privacy.music(CardState.value.music, settings) else null
                        val size = WidgetRenderer.sizeFor(options)
                        val width = size.first
                        val height = size.second
                        val (prepared, track) = WidgetRenderModel.prepare(cards, settings, music, context)
                        val key = WidgetUpdateKey.fromPrepared(context, prepared, track, settings, width, height, hasAccess)
                        val previous = rendered.get(widgetId)
                        // A full replacement clears secrets from the host on visibility changes.
                        if (!force && !finishExit && previous != null && (previous.exitTarget ?: previous.key) == key &&
                            previous.privacy == privacy && hidden == previous.hidden) {
                            val synced = previous.syncSlots(prepared.take(previous.slots.size).map { it.key })
                            if (synced !== previous) rendered.put(widgetId, synced)
                            return@forEach
                        }
                        val plan = WidgetRenderModel.build(cards, settings, music, width, height, context)
                        val slots = plan.cards.map { it.key }
                        val prior = previous?.takeIf {
                            it.canAnimate(key, finishExit) && useFixedSurface && !force && !hidden && !it.hidden && hasAccess && it.privacy == privacy &&
                                it.key.style == key.style && it.key.environment == key.environment &&
                                it.key.width == width && it.key.height == height &&
                                settings.animationDurationMs > 0 && android.animation.ValueAnimator.areAnimatorsEnabled()
                        }
                        // Only eligible removals can show outgoing pixels. Recheck
                        // policy and require the exact frame that was already on screen.
                        if (prior != null && removed != null && removed.key in prior.slots &&
                            removed.key !in slots && privacy.cards(listOf(removed), settings).singleOrNull() == removed) {
                            val before = cards + removed
                            val oldKey = WidgetUpdateKey.create(context, before, music, settings, width, height, hasAccess)
                            if (oldKey == prior.key) {
                                val oldPlan = WidgetRenderModel.build(before, settings, music, width, height, context)
                                val index = oldPlan.cards.indexOfFirst { it.key == removed.key }
                                if (index >= 0 && oldPlan.cards.map { it.key } == prior.slots) {
                                    val outgoing = WidgetRenderer.createLiveViews(context, settings, scale,
                                        width, height, screenInteractive, oldPlan, true, useSamsungBlur = true,
                                        animations = mapOf(index to R.animator.widget_card_exit), afterExit = plan)
                                    if (outgoing.layoutId == R.layout.widget_cards_blurred ||
                                        outgoing.layoutId == R.layout.widget_cards_blurred_tap_unlock) {
                                        val pending = prior.copy(exitTarget = key)
                                        val app = context.applicationContext
                                        if (runCatching { manager.updateAppWidget(widgetId, outgoing) }.isSuccess) {
                                            rendered.put(widgetId, pending)
                                            Log.d("AODCards", "Published card exit")
                                            handler.postDelayed({
                                                if (rendered.get(widgetId) === pending) {
                                                    try {
                                                        render(app, intArrayOf(widgetId), finishExit = true)
                                                    } finally {
                                                        // A failed publish must not suppress the next refresh.
                                                        if (rendered.get(widgetId) === pending) rendered.remove(widgetId)
                                                    }
                                                }
                                            }, exitDelayMs(settings.animationDurationMs, android.animation.ValueAnimator.getDurationScale()))
                                            return@forEach
                                        }
                                    }
                                }
                            }
                        }
                        val animations = mutableMapOf<Int, Int>()
                        if (prior != null) slots.forEachIndexed { index, id ->
                            if (prior.slots.getOrNull(index) != id && (!finishExit || id !in prior.slots)) {
                                animations[index] = if (id in prior.slots) R.animator.widget_card_enter
                                    else R.animator.widget_card_appear
                            }
                        }
                        val tops = mutableMapOf<String, Int>()
                        val slide = prior != null && !finishExit && slots.any { it !in prior.slots }
                        fun liveViews(blur: Boolean) = WidgetRenderer.createLiveViews(context, settings, scale,
                            width, height, screenInteractive, plan, useFixedSurface, useSamsungBlur = blur, animations = animations,
                            oldTops = if (slide) prior?.tops.orEmpty() else emptyMap(),
                            recordTop = { index, top -> tops[slots[index]] = top })
                        val views = liveViews(blur = true)
                        try {
                            manager.updateAppWidget(widgetId, views)
                            if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                                Log.d("AODCards", "Published ${context.resources.getResourceEntryName(views.layoutId)} " +
                                    "cards=${slots.size} animated=${animations.size}")
                            }
                        } catch (e: RuntimeException) {
                            if (views.layoutId != R.layout.widget_cards_blurred &&
                                views.layoutId != R.layout.widget_cards_blurred_tap_unlock) throw e
                            Log.w("AODCards", "Could not publish blurred widget $widgetId; using bitmap surface", e)
                            manager.updateAppWidget(widgetId, liveViews(false))
                        }
                        rendered.put(widgetId, Rendered(key, hidden, slots, tops, privacy))
                    } catch (e: Exception) {
                        Log.w("AODCards", "Could not render widget instance $widgetId", e)
                    }
                }
            } catch (e: Exception) {
                Log.w("AODCards", "Could not update notification widgets", e)
            }
        }

    }
}
