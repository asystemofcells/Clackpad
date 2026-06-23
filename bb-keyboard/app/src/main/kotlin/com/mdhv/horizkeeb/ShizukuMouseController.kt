package com.mdhv.horizkeeb

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku

/**
 * Optional Shizuku-backed system pointer. When the user has Shizuku installed,
 * running, and authorised, cursor mode upgrades from the in-field caret trackpad
 * to a **real Android mouse pointer** that can move, click, scroll and pinch any
 * app — exactly the pointer you get when a physical mouse is connected.
 *
 * When Shizuku is unavailable this object stays inert ([ready] == false) and the
 * IME silently falls back to the InputConnection trackpad, so the single APK is
 * still Play-Store-safe (no restricted permission is ever requested here — the
 * injection runs in Shizuku's own shell/root process).
 */
object ShizukuMouseController {

    private const val REQ_CODE = 4231

    @Volatile private var service: IShizukuInput? = null
    @Volatile private var binding = false
    private var screenW = 0
    private var screenH = 0
    private var packageName: String = "com.mdhv.horizkeeb"

    val ready: Boolean get() = service != null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            binding = false
            service = if (binder != null && binder.pingBinder())
                IShizukuInput.Stub.asInterface(binder) else null
            if (screenW > 0) runCatching { service?.setScreenSize(screenW, screenH) }
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            service = null; binding = false
        }
    }

    private fun userServiceArgs() =
        Shizuku.UserServiceArgs(
            ComponentName(packageName, ShizukuInputService::class.java.name)
        ).daemon(false)
            .processNameSuffix("pointer")
            .version(1)

    /** True if Shizuku is installed and its binder is alive. */
    fun available(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** True once the user has granted this app Shizuku access. */
    fun hasPermission(): Boolean = runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Prompt the user for Shizuku permission (no-op if already granted). */
    fun requestPermission() {
        runCatching { if (!hasPermission()) Shizuku.requestPermission(REQ_CODE) }
    }

    fun setScreen(w: Int, h: Int) {
        screenW = w; screenH = h
        runCatching { service?.setScreenSize(w, h) }
    }

    /** Bind the user service if Shizuku is ready and we're permitted. */
    fun connect(context: Context) {
        packageName = context.packageName
        if (ready || binding) return
        if (!available() || !hasPermission()) return
        binding = true
        runCatching { Shizuku.bindUserService(userServiceArgs(), connection) }
            .onFailure { binding = false }
    }

    fun moveBy(dx: Float, dy: Float) { runCatching { service?.moveBy(dx, dy) } }
    fun click(secondary: Boolean) { runCatching { service?.click(secondary) } }
    fun scroll(dx: Float, dy: Float) { runCatching { service?.scroll(dx, dy) } }
    fun pinch(factor: Float) { runCatching { service?.pinch(factor) } }

    fun disconnect() {
        runCatching { if (ready) Shizuku.unbindUserService(userServiceArgs(), connection, true) }
        service = null; binding = false
    }
}
