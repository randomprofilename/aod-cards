package com.aodcards

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon

internal object NotificationIcons {
    // setSmallIcon(Int) can label a framework resource with the posting package.
    fun frameworkResource(icon: Icon?): Int? =
        icon?.takeIf { it.type == Icon.TYPE_RESOURCE && it.resId ushr 24 == 0x01 }?.resId

    fun loadFrameworkDrawable(context: Context, resId: Int): Drawable? =
        runCatching { context.resources.getDrawable(resId, context.theme) }.getOrNull()

    fun cardBackground(context: Context, color: Int): Drawable {
        val id = context.resources.getIdentifier("notification_icon_squircle", "drawable", "android")
        val native = if (id != 0) loadFrameworkDrawable(context, id) else null
        return native?.mutate()?.apply { setTint(color) }
            ?: AdaptiveIconDrawable(ColorDrawable(color), ColorDrawable(Color.TRANSPARENT))
    }

    fun cardIconInset(context: Context, size: Int): Int {
        val resources = context.resources
        val paddingId = resources.getIdentifier("notification_2025_icon_circle_padding", "dimen", "android")
        val sizeId = resources.getIdentifier("notification_2025_icon_circle_size", "dimen", "android")
        val paddingFraction = if (paddingId != 0 && sizeId != 0) {
            resources.getDimension(paddingId) / resources.getDimension(sizeId)
        } else 8f / 44f
        return (size * paddingFraction + .5f).toInt()
    }

    fun hasApplicationIcon(context: Context, packageName: String): Boolean = try {
        val flags = PackageManager.ApplicationInfoFlags.of(0)
        context.packageManager.getApplicationInfo(packageName, flags).icon != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun loadSmallIcon(context: Context, icon: Icon?): Drawable? {
        val frameworkId = frameworkResource(icon)
        return if (frameworkId != null) loadFrameworkDrawable(context, frameworkId)
        else runCatching { icon?.loadDrawable(context) }.getOrNull()
    }
}
