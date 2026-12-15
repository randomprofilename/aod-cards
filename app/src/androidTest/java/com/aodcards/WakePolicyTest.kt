package com.aodcards

import android.app.Notification

internal fun checkWakePolicy() {
    fun alerts(summary: Boolean, behavior: Int) =
        WakePolicy.shouldAlert(true, summary, behavior, sound = true, vibration = false)
    check(alerts(true, Notification.GROUP_ALERT_SUMMARY))
    check(!alerts(false, Notification.GROUP_ALERT_SUMMARY))
    check(!alerts(true, Notification.GROUP_ALERT_CHILDREN))
    check(alerts(false, Notification.GROUP_ALERT_CHILDREN))
    check(alerts(false, Notification.GROUP_ALERT_ALL))
    check(!alerts(true, Notification.GROUP_ALERT_ALL))
    check(!WakePolicy.shouldAlert(false, false, Notification.GROUP_ALERT_ALL, false, false))
    check(WakePolicy.shouldAlert(false, false, Notification.GROUP_ALERT_ALL, false, true))
}
