package com.mdhv.horizkeeb

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent

/**
 * Runs **inside the Shizuku process** (shell or root UID), which is allowed to
 * inject input events into other apps' windows. The IME binds to this over AIDL
 * and calls the trackpad primitives; the actual event injection happens here via
 * the hidden `InputManager.injectInputEvent` API (reflection — it is not in the
 * public SDK).
 *
 * Shizuku instantiates this class; the no-arg constructor is required.
 */
class ShizukuInputService : IShizukuInput.Stub {

    @Suppress("unused")
    constructor()

    // Current virtual pointer position (screen px) and screen bounds.
    private var px = 360f
    private var py = 760f
    private var screenW = 1080
    private var screenH = 2400
    private var pointerShown = false

    // Cached hidden-API handles.
    private val inputManager: Any? by lazy {
        runCatching {
            Class.forName("android.hardware.input.InputManager")
                .getMethod("getInstance").invoke(null)
        }.getOrNull()
    }
    private val injectMethod by lazy {
        runCatching {
            inputManager?.javaClass?.getMethod(
                "injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType
            )
        }.getOrNull()
    }

    private fun inject(ev: MotionEvent) {
        runCatching { injectMethod?.invoke(inputManager, ev, 0 /* ASYNC */) }
        ev.recycle()
    }

    private fun motion(
        action: Int, x: Float, y: Float, source: Int,
        buttonState: Int = 0, vScroll: Float = 0f, hScroll: Float = 0f
    ): MotionEvent {
        val now = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = if (source == InputDevice.SOURCE_MOUSE)
                MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER
        }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = x; this.y = y; pressure = 1f; size = 1f
            if (vScroll != 0f) setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
            if (hScroll != 0f) setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll)
        }
        return MotionEvent.obtain(
            now, now, action, 1,
            arrayOf(props), arrayOf(coords),
            0, buttonState, 1f, 1f, 0, 0, source, 0
        )
    }

    // ── IShizukuInput ───────────────────────────────────────────────────────

    override fun setScreenSize(w: Int, h: Int) {
        if (w > 0 && h > 0) { screenW = w; screenH = h }
        if (!pointerShown) { px = w / 2f; py = h / 2f }
    }

    override fun moveBy(dx: Float, dy: Float) {
        px = (px + dx).coerceIn(0f, screenW.toFloat())
        py = (py + dy).coerceIn(0f, screenH.toFloat())
        // Hover-move from a mouse source materialises / moves Android's pointer.
        inject(motion(MotionEvent.ACTION_HOVER_MOVE, px, py, InputDevice.SOURCE_MOUSE))
        pointerShown = true
    }

    override fun click(secondary: Boolean) {
        val src = InputDevice.SOURCE_MOUSE
        val btn = if (secondary) MotionEvent.BUTTON_SECONDARY else MotionEvent.BUTTON_PRIMARY
        inject(motion(MotionEvent.ACTION_DOWN, px, py, src, buttonState = btn))
        inject(motion(MotionEvent.ACTION_BUTTON_PRESS, px, py, src, buttonState = btn))
        inject(motion(MotionEvent.ACTION_BUTTON_RELEASE, px, py, src, buttonState = 0))
        inject(motion(MotionEvent.ACTION_UP, px, py, src, buttonState = 0))
    }

    override fun scroll(dx: Float, dy: Float) {
        // Mouse wheel scroll: positive vscroll scrolls up on most apps, so invert dy.
        inject(
            motion(
                MotionEvent.ACTION_SCROLL, px, py, InputDevice.SOURCE_MOUSE,
                vScroll = -dy / 120f, hScroll = dx / 120f
            )
        )
    }

    override fun pinch(factor: Float) {
        // Two-finger pinch on the touchscreen, centred on the pointer.
        val src = InputDevice.SOURCE_TOUCHSCREEN
        val now = SystemClock.uptimeMillis()
        val startGap = 120f
        val endGap = (startGap * factor).coerceIn(20f, 600f)
        fun two(action: Int, gap: Float): MotionEvent {
            val p0 = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val p1 = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val c0 = MotionEvent.PointerCoords().apply { x = px - gap; y = py; pressure = 1f; size = 1f }
            val c1 = MotionEvent.PointerCoords().apply { x = px + gap; y = py; pressure = 1f; size = 1f }
            return MotionEvent.obtain(
                now, SystemClock.uptimeMillis(), action, 2,
                arrayOf(p0, p1), arrayOf(c0, c1),
                0, 0, 1f, 1f, 0, 0, src, 0
            )
        }
        val ptrDown1 = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        val ptrUp1 = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        inject(two(MotionEvent.ACTION_DOWN, startGap))
        inject(two(ptrDown1, startGap))
        val steps = 6
        for (i in 1..steps) {
            val g = startGap + (endGap - startGap) * i / steps
            inject(two(MotionEvent.ACTION_MOVE, g))
        }
        inject(two(ptrUp1, endGap))
        inject(two(MotionEvent.ACTION_UP, endGap))
    }

    override fun destroy() {
        // Nothing to release; pointer fades on its own.
    }
}
