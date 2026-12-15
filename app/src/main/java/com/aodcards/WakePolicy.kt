package com.aodcards

import android.app.Notification

internal object WakePolicy {
    fun shouldAlert(grouped: Boolean, summary: Boolean, behavior: Int,
        sound: Boolean, vibration: Boolean): Boolean {
        if (!sound && !vibration) return false
        if (!grouped) return true
        // Prefer the child unless only the summary is allowed to alert.
        return summary == (behavior == Notification.GROUP_ALERT_SUMMARY)
    }
}
