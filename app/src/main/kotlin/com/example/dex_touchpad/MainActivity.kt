package com.example.dex_touchpad

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.util.Log
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.dex_touchpad.BuildConfig
import com.example.dex_touchpad.IMouseControl
import com.example.dex_touchpad.databinding.ActivityMainBinding
import com.example.dex_touchpad.services.ShizukuUserService
import com.example.dex_touchpad.services.TouchpadService
import rikka.shizuku.Shizuku
import rikka.shizuku.Shizuku.UserServiceArgs

private const val TAG = "MainActivity"
private const val SHIZUKU_REQUEST_CODE = 100
private const val PREFS_NAME = "dex_touchpad_prefs"
private const val PREF_SENSITIVITY = "sensitivity"
private const val DEFAULT_SENSITIVITY = 1.5f
private const val CONNECT_TIMEOUT_MS = 10_000L

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: SharedPreferences

    private var touchpadService: TouchpadService? = null
    private var mouseControl: IMouseControl? = null
    private var isUserServiceBound = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val connectTimeout = Runnable {
        if (mouseControl == null && isUserServiceBound) {
            updateStatus("Shizuku user service did not start within 10 s — tap Show logs")
        }
    }

    // Shizuku UserService — runs as shell/root UID and owns the virtual UHid mouse
    private val userServiceArgs = UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, ShizukuUserService::class.java.name)
    ).daemon(false)
        .processNameSuffix("user_service")
        .debuggable(false)
        .version(BuildConfig.VERSION_CODE)

    // The Shizuku user service binder *is* the IMouseControl implementation
    private val userServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.d(TAG, "Shizuku UserService connected")
            mainHandler.removeCallbacks(connectTimeout)
            if (service == null || !service.pingBinder()) {
                updateStatus("Error: invalid binder from Shizuku")
                return
            }
            val control = IMouseControl.Stub.asInterface(service)
            val ready = runCatching { control.isReady() }.getOrDefault(false)
            val detail = runCatching { control.status }.getOrElse { "status unavailable: ${it.message}" }
            setMouseControl(control)
            updateStatus(
                if (ready) "Connected — touchpad active"
                else "Connected, but the virtual mouse failed:\n$detail"
            )
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.d(TAG, "Shizuku UserService disconnected")
            isUserServiceBound = false
            setMouseControl(null)
            updateStatus("Service stopped — tap Reconnect")
        }
    }

    private fun setMouseControl(control: IMouseControl?) {
        mouseControl = control
        touchpadService?.setMouseControl(control)
        binding.touchpadView.mouseControlService = control
    }

    private val touchpadServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as TouchpadService.LocalBinder
            touchpadService = binder.getService()
            touchpadService?.setMouseControl(mouseControl)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            touchpadService = null
        }
    }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        Log.d(TAG, "Shizuku binder received")
        checkShizukuAndConnect()
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        Log.d(TAG, "Shizuku binder dead")
        updateStatus("Shizuku disconnected — restart Shizuku")
    }

    private val shizukuPermissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_REQUEST_CODE) {
                if (grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    bindUserService()
                } else {
                    updateStatus("Shizuku permission denied — grant it in the Shizuku app")
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        setupSensitivityControl()
        setupButtons()
        registerShizukuListeners()

        startForegroundService(Intent(this, TouchpadService::class.java))
        bindService(
            Intent(this, TouchpadService::class.java),
            touchpadServiceConnection,
            Context.BIND_AUTO_CREATE
        )

        updateStatus("Waiting for Shizuku...")
    }

    override fun onResume() {
        super.onResume()
        if (Shizuku.pingBinder()) {
            checkShizukuAndConnect()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(connectTimeout)
        unregisterShizukuListeners()
        if (isUserServiceBound) {
            try {
                Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true)
            } catch (e: Exception) {
                Log.w(TAG, "Error unbinding user service", e)
            }
            isUserServiceBound = false
        }
        try {
            unbindService(touchpadServiceConnection)
        } catch (e: Exception) {
            Log.w(TAG, "Error unbinding touchpad service", e)
        }
    }

    private fun registerShizukuListeners() {
        Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
        Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionResultListener)
    }

    private fun unregisterShizukuListeners() {
        Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
        Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionResultListener)
    }

    private fun checkShizukuAndConnect() {
        if (!Shizuku.pingBinder()) {
            updateStatus("Shizuku not running — start Shizuku first")
            return
        }
        if (Shizuku.isPreV11()) {
            updateStatus("Shizuku too old — update it")
            return
        }
        when {
            Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED -> {
                bindUserService()
            }
            Shizuku.shouldShowRequestPermissionRationale() -> {
                updateStatus("Open Shizuku app and grant permission to Dex Touchpad")
            }
            else -> {
                Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
            }
        }
    }

    private fun bindUserService() {
        if (isUserServiceBound) return
        try {
            updateStatus("Connecting via Shizuku...")
            Shizuku.bindUserService(userServiceArgs, userServiceConnection)
            isUserServiceBound = true
            mainHandler.removeCallbacks(connectTimeout)
            mainHandler.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to bind user service", e)
            updateStatus("Failed to connect: ${e.message}")
        }
    }

    private fun setupSensitivityControl() {
        val savedSensitivity = prefs.getFloat(PREF_SENSITIVITY, DEFAULT_SENSITIVITY)
        val seekbarProgress = ((savedSensitivity - 0.1f) / 4.9f * 100).toInt()
        binding.sensitivitySeekbar.progress = seekbarProgress
        binding.touchpadView.setSensitivity(savedSensitivity)

        binding.sensitivitySeekbar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val sensitivity = 0.1f + (progress / 100f) * 4.9f
                binding.touchpadView.setSensitivity(sensitivity)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun setupButtons() {
        binding.btnLeftClick.setOnClickListener {
            try {
                mouseControl?.sendClick(272)
            } catch (e: Exception) {
                Log.w(TAG, "Left click failed", e)
            }
        }
        binding.btnRightClick.setOnClickListener {
            try {
                mouseControl?.sendClick(273)
            } catch (e: Exception) {
                Log.w(TAG, "Right click failed", e)
            }
        }
        binding.btnReconnect.setOnClickListener {
            reconnect()
        }
        binding.btnLogs.setOnClickListener {
            showLogs()
        }
    }

    private fun reconnect() {
        setMouseControl(null)
        if (isUserServiceBound) {
            try {
                Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true)
            } catch (e: Exception) {
                Log.w(TAG, "Error unbinding", e)
            }
            isUserServiceBound = false
        }
        updateStatus("Reconnecting...")
        checkShizukuAndConnect()
    }

    /**
     * Reads recent logcat lines through Shizuku (shell UID can read all logs) and shows the
     * ones relevant to this app, so failures can be diagnosed without a computer.
     */
    private fun showLogs() {
        if (!Shizuku.pingBinder()) {
            Toast.makeText(this, "Shizuku is not running", Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            val text = try {
                val m = Shizuku::class.java.getDeclaredMethod(
                    "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
                )
                m.isAccessible = true
                val proc = m.invoke(null, arrayOf("logcat", "-d", "-t", "3000", "-v", "time"), null, null) as java.lang.Process
                val filter = Regex("shizuku|uhid|dextouchpad|dex_touchpad|MainActivity|AndroidRuntime|FATAL|linker", RegexOption.IGNORE_CASE)
                val lines = proc.inputStream.bufferedReader().readLines().filter { filter.containsMatchIn(it) }
                proc.waitFor()
                if (lines.isEmpty()) "No matching log lines." else lines.takeLast(150).joinToString("\n")
            } catch (t: Throwable) {
                "Could not read logs: ${t.javaClass.simpleName}: ${t.message}"
            }
            runOnUiThread { showLogDialog(text) }
        }.start()
    }

    private fun showLogDialog(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            setTextIsSelectable(true)
            textSize = 11f
            setPadding(32, 24, 32, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Logs")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Copy") { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("dex touchpad logs", text))
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun updateStatus(status: String) {
        runOnUiThread {
            binding.statusText.text = status
        }
    }
}
