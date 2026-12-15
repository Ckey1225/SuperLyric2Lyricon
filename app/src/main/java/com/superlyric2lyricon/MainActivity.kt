/*
 * Copyright 2026 SuperLyric2Lyricon Contributors
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.superlyric2lyricon

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.hchen.superlyricapi.SuperLyric
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var tvBridgeState: TextView
    private lateinit var tvSuperLyricState: TextView
    private lateinit var tvLyriconState: TextView
    private lateinit var tvSong: TextView
    private lateinit var tvLine: TextView
    private lateinit var tvPosition: TextView
    private lateinit var btnToggle: Button
    private lateinit var btnExport: Button
    private lateinit var btnClear: Button
    private lateinit var swLog: MaterialSwitch
    private lateinit var tvLog: TextView
    private lateinit var logScroll: ScrollView

    private val handler = Handler(Looper.getMainLooper())
    private var lastLogText = ""

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { startBridgeService() }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            val text = BridgeManager.logsSnapshot().joinToString("\n")
            contentResolver.openOutputStream(uri)?.use { os ->
                os.write(text.toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, R.string.toast_exported, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.toast_export_failed, e.message), Toast.LENGTH_SHORT).show()
        }
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshUi()
            handler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvBridgeState = findViewById(R.id.tvBridgeState)
        tvSuperLyricState = findViewById(R.id.tvSuperLyricState)
        tvLyriconState = findViewById(R.id.tvLyriconState)
        tvSong = findViewById(R.id.tvSong)
        tvLine = findViewById(R.id.tvLine)
        tvPosition = findViewById(R.id.tvPosition)
        btnToggle = findViewById(R.id.btnToggle)
        btnExport = findViewById(R.id.btnExport)
        btnClear = findViewById(R.id.btnClear)
        swLog = findViewById(R.id.swLog)
        tvLog = findViewById(R.id.tvLog)
        logScroll = findViewById(R.id.logScroll)

        swLog.isChecked = BridgeManager.loggingEnabled
        swLog.setOnCheckedChangeListener { _, checked ->
            BridgeManager.loggingEnabled = checked
        }

        btnToggle.setOnClickListener {
            if (BridgeManager.isRunning) {
                stopBridgeService()
            } else {
                ensureNotificationPermissionAndStart()
            }
        }

        btnExport.setOnClickListener {
            val logs = BridgeManager.logsSnapshot()
            if (logs.isEmpty()) {
                Toast.makeText(this, R.string.toast_no_logs, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            exportLauncher.launch("superlyric2lyricon_log_$timestamp.txt")
        }

        btnClear.setOnClickListener {
            BridgeManager.clearLogs()
            lastLogText = ""
            tvLog.text = ""
        }
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refreshRunnable)
        handler.post(refreshRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshRunnable)
    }

    private fun ensureNotificationPermissionAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startBridgeService()
        }
    }

    private fun startBridgeService() {
        val intent = Intent(this, BridgeService::class.java).apply {
            action = BridgeService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopBridgeService() {
        val intent = Intent(this, BridgeService::class.java).apply {
            action = BridgeService.ACTION_STOP
        }
        startService(intent)
    }

    private fun refreshUi() {
        val state = BridgeManager.uiState()
        tvBridgeState.text = getString(
            if (state.running) R.string.status_running else R.string.status_stopped
        )
        tvBridgeState.setTextColor(
            ContextCompat.getColor(this, if (state.running) android.R.color.holo_green_dark else android.R.color.darker_gray)
        )

        tvSuperLyricState.text = superLyricStatusText(state.superLyricStatus, state.superLyricRegistered)
        tvSuperLyricState.setTextColor(
            ContextCompat.getColor(
                this,
                when (state.superLyricStatus) {
                    SuperLyric.ServiceStatus.V5 -> android.R.color.holo_green_dark
                    SuperLyric.ServiceStatus.V4 -> android.R.color.holo_orange_dark
                    SuperLyric.ServiceStatus.LEGACY -> android.R.color.holo_orange_dark
                    SuperLyric.ServiceStatus.DENIED -> android.R.color.holo_red_dark
                    SuperLyric.ServiceStatus.UNAVAILABLE -> android.R.color.darker_gray
                }
            )
        )

        tvLyriconState.text = when (state.lyriconState) {
            BridgeManager.LyriconState.CONNECTED -> getString(R.string.status_connected)
            BridgeManager.LyriconState.CONNECTING -> "连接中…"
            BridgeManager.LyriconState.DISCONNECTED -> "已断开"
            BridgeManager.LyriconState.IDLE -> getString(R.string.status_none)
        }
        tvLyriconState.setTextColor(
            ContextCompat.getColor(
                this,
                if (state.lyriconState == BridgeManager.LyriconState.CONNECTED) android.R.color.holo_green_dark
                else android.R.color.holo_orange_dark
            )
        )

        tvSong.text = if (state.songTitle.isNullOrBlank()) {
            getString(R.string.status_none)
        } else {
            val artist = state.songArtist?.takeIf { it.isNotBlank() }?.let { " - $it" } ?: ""
            "${state.songTitle}$artist  (${state.lineCount} 行)"
        }
        tvLine.text = state.currentLine?.takeIf { it.isNotBlank() } ?: getString(R.string.status_none)
        val pos = state.positionMs.coerceAtLeast(0L)
        val minutes = pos / 60_000
        val seconds = (pos % 60_000) / 1000
        val millis = pos % 1000
        tvPosition.text = String.format(Locale.US, "%02d:%02d.%03d  %s", minutes, seconds, millis, if (state.playing) "▶" else "⏸")

        btnToggle.text = getString(if (state.running) R.string.btn_stop else R.string.btn_start)

        val logText = BridgeManager.logsSnapshot().joinToString("\n")
        if (logText != lastLogText) {
            lastLogText = logText
            tvLog.text = logText
            logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun superLyricStatusText(status: SuperLyric.ServiceStatus, registered: Boolean): String = when (status) {
        SuperLyric.ServiceStatus.V5 -> if (registered) "V5 正常" else "V5 未订阅"
        SuperLyric.ServiceStatus.V4 -> if (registered) "V4 已连接" else "V4 未订阅"
        SuperLyric.ServiceStatus.LEGACY -> "旧版 3.x（请升级 5.0）"
        SuperLyric.ServiceStatus.DENIED -> "已拒绝：请在 SuperLyric 授权本 App"
        SuperLyric.ServiceStatus.UNAVAILABLE -> "不可用：请启用 SuperLyric 5.0 模块"
    }
}
