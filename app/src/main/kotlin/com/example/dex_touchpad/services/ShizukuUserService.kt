package com.example.dex_touchpad.services

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.example.dex_touchpad.IMouseControl
import java.io.File
import kotlin.math.abs
import kotlin.system.exitProcess

private const val TAG = "ShizukuUserService"
private const val LIB_NAME = "dextouchpad"
private const val BTN_LEFT = 272
private const val BTN_RIGHT = 273
private const val BTN_MIDDLE = 274
private const val SCROLL_UNITS_PER_TICK = 12f

/**
 * Runs inside a process started by Shizuku with shell (or root) UID, which can
 * open /dev/uhid. It loads libdextouchpad.so via JNI, creates a virtual mouse,
 * and is handed back to the app as an IMouseControl binder through
 * ServiceConnection.onServiceConnected.
 */
class ShizukuUserService() : IMouseControl.Stub() {

    private val lock = Any()
    private var ready = false
    private var restX = 0f
    private var restY = 0f
    private var restScroll = 0f

    // Shizuku (API 13+) prefers this constructor and passes a Context for our package.
    constructor(context: Context) : this() {
        loadLibrary(context.applicationInfo.nativeLibraryDir)
        createDevice()
    }

    private var libLoaded = false

    init {
        Log.i(TAG, "created, uid=${Process.myUid()}")
    }

    private fun loadLibrary(nativeLibDir: String?) {
        if (libLoaded) return
        try {
            System.loadLibrary(LIB_NAME)
            libLoaded = true
            return
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "System.loadLibrary failed, trying explicit path", e)
        }
        val f = nativeLibDir?.let { File(it, "lib$LIB_NAME.so") }
        if (f != null && f.exists()) {
            System.load(f.absolutePath)
            libLoaded = true
        } else {
            Log.e(TAG, "lib$LIB_NAME.so not found (dir=$nativeLibDir)")
        }
    }

    private fun createDevice() {
        if (!libLoaded) return
        ready = try {
            MouseNative.nativeCreateUHid()
        } catch (t: Throwable) {
            Log.e(TAG, "nativeCreateUHid failed", t)
            false
        }
        Log.i(TAG, "UHid device created: $ready")
    }

    override fun isReady(): Boolean = synchronized(lock) {
        if (!libLoaded) loadLibrary(null)
        if (!ready) createDevice()
        ready
    }

    override fun moveCursor(deltaX: Float, deltaY: Float) = synchronized(lock) {
        if (!ready) return@synchronized
        restX += deltaX
        restY += deltaY
        var dx = restX.toInt()
        var dy = restY.toInt()
        restX -= dx
        restY -= dy
        while (dx != 0 || dy != 0) {
            val sx = dx.coerceIn(-127, 127)
            val sy = dy.coerceIn(-127, 127)
            MouseNative.nativeUHidEvent(sx, sy)
            dx -= sx
            dy -= sy
        }
    }

    override fun sendClick(buttonCode: Int) = synchronized(lock) {
        if (!ready) return@synchronized
        val press: (Boolean) -> Unit = when (buttonCode) {
            BTN_RIGHT -> { p -> MouseNative.nativeUHidPressR(p) }
            BTN_MIDDLE -> { p -> MouseNative.nativeUHidPressM(p) }
            else -> { p -> MouseNative.nativeUHidPressL(p) }
        }
        press(true)
        SystemClock.sleep(15)
        press(false)
    }

    override fun sendScroll(verticalDelta: Float, horizontalDelta: Float) = synchronized(lock) {
        if (!ready) return@synchronized
        restScroll += verticalDelta
        val ticks = (restScroll / SCROLL_UNITS_PER_TICK).toInt()
        if (ticks != 0) {
            restScroll -= ticks * SCROLL_UNITS_PER_TICK
            var left = ticks
            while (left != 0) {
                val step = left.coerceIn(-127, 127)
                MouseNative.nativeUHidScroll(step)
                left -= step
            }
        }
        if (abs(restScroll) > SCROLL_UNITS_PER_TICK * 10) restScroll = 0f
    }

    override fun destroy() {
        Log.i(TAG, "destroy()")
        synchronized(lock) {
            if (ready) runCatching { MouseNative.nativeCloseUHid() }
            ready = false
        }
        exitProcess(0)
    }
}
