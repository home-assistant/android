package io.homeassistant.companion.android.settings

import android.view.MotionEvent

/** End an in-flight gesture when the lock appears. Its remaining events cannot start a new gesture. */
internal class SettingsTouchGuard(private val dispatch: (MotionEvent) -> Boolean) {
    private var down: MotionEvent? = null

    fun dispatch(event: MotionEvent, covered: Boolean): Boolean {
        if (covered || down == null && event.actionMasked != MotionEvent.ACTION_DOWN) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clear()
                down = MotionEvent.obtainNoHistory(event)
            }
            else -> {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    clear()
                }
            }
        }
        return dispatch(event)
    }

    fun clear() {
        down?.recycle()
        down = null
    }

    fun cancel(): Boolean {
        val event = down ?: return false
        down = null
        event.action = MotionEvent.ACTION_CANCEL
        return try {
            dispatch(event)
        } finally {
            event.recycle()
        }
    }
}
