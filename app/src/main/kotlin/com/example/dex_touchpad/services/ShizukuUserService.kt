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
    private var libLoaded = false
    private var nativeLibDir: String? = null
    private var lastError: String? = null

    // Shizuku (API 13+) prefers this constructor and passes a Context for our package.
    // Must never throw: a crash here means Shizuku never calls onServiceConnected.
    constructor(context: Context) : this() {
        try {
            nativeLibDir = context.applicationInfo.nativeLibraryDir
            loadLibrary()
            createDevice()
        } catch (t: Throwable) {
            fail("init failed", t)
        }
    }

    private fun fail(msg: String, t: Throwable? = null) {
        lastError = if (t != null) "$msg: ${t.javaClass.simpleName}: ${t.message}" else msg
        Log.e(TAG, msg, t)
    }

    init {
        Log.i(TAG, "created, uid=${Process.myUid()}")
    }

    private fun loadLibrary() {
        if (libLoaded) return
        try {
            System.loadLibrary(LIB_NAME)
            libLoaded = true
            return
        } catch (t: Throwable) {
            Log.w(TAG, "System.loadLibrary failed, trying explicit path", t)
        }
        val f = nativeLibDir?.let { File(it, "lib$LIB_NAME.so") }
        if (f == null || !f.exists()) {
            fail("lib$LIB_NAME.so not found (dir=$nativeLibDir)")
            return
        }
        try {
            System.load(f.absolutePath)
            libLoaded = true
        } catch (t: Throwable) {
            fail("System.load(${f.absolutePath}) failed", t)
        }
    }

    private fun createDevice() {
        if (!libLoaded) return
        ready = try {
            MouseNative.nativeCreateUHid()
        } catch (t: Throwable) {
            fail("nativeCreateUHid failed", t)
            false
        }
        if (!ready && lastError == null) {
            lastError = "could not open /dev/uhid (uid=${Process.myUid()})"
        }
        if (ready) lastError = null
        Log.i(TAG, "UHid device created: $ready")
    }

    override fun isReady(): Boolean = synchronized(lock) {
        if (!libLoaded) loadLibrary()
        if (!ready) createDevice()
        ready
    }

    override fun getStatus(): String = synchronized(lock) {
        "uid=${Process.myUid()} lib=$libLoaded uhid=$ready" + (lastError?.let { " — $it" } ?: "")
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
