package io.homeassistant.companion.android.util.compose.webview

import android.content.Context
import android.view.MotionEvent
import android.webkit.WebView

/**
 * A [WebView] that releases every touch when a gesture is cancelled.
 *
 * When the system takes over a gesture, for example a three finger screenshot, Compose replaces the
 * [MotionEvent.ACTION_CANCEL] it receives with one that only holds the pointer 0. Chromium only releases the
 * pointers present in the event, so the page would keep counting the other fingers as down until it is reloaded.
 */
internal class TouchCancellingWebView(context: Context) : WebView(context) {

    private var pointersDown = emptyList<Pointer>()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val pointersToCancel = pointersDown
        updatePointersDown(event)

        val missesPointers = pointersToCancel.any { event.findPointerIndex(it.properties.id) == -1 }
        if (event.actionMasked != MotionEvent.ACTION_CANCEL || !missesPointers) {
            return super.dispatchTouchEvent(event)
        }

        val cancelEvent = event.copyWithPointers(pointersToCancel)
        return try {
            super.dispatchTouchEvent(cancelEvent)
        } finally {
            cancelEvent.recycle()
        }
    }

    private fun updatePointersDown(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> pointersDown = event.pointers()

            MotionEvent.ACTION_POINTER_UP -> {
                val releasedPointerId = event.getPointerId(event.actionIndex)
                pointersDown = event.pointers().filter { it.properties.id != releasedPointerId }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pointersDown = emptyList()
        }
    }
}

private class Pointer(val properties: MotionEvent.PointerProperties, val coords: MotionEvent.PointerCoords)

private fun MotionEvent.pointers(): List<Pointer> = List(pointerCount) { index ->
    Pointer(
        properties = MotionEvent.PointerProperties().also { getPointerProperties(index, it) },
        coords = MotionEvent.PointerCoords().also { getPointerCoords(index, it) },
    )
}

private fun MotionEvent.copyWithPointers(pointers: List<Pointer>): MotionEvent = MotionEvent.obtain(
    downTime,
    eventTime,
    action,
    pointers.size,
    pointers.map { it.properties }.toTypedArray(),
    pointers.map { it.coords }.toTypedArray(),
    metaState,
    buttonState,
    xPrecision,
    yPrecision,
    deviceId,
    edgeFlags,
    source,
    flags,
)
