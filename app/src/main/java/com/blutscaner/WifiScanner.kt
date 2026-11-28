package com.blutscaner

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

class WifiScanner(private val context: Context) {

    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val handler = Handler(Looper.getMainLooper())
    private var isRunning = false
    private var receiverRegistered = false

    var onNetworkDetected: ((id: String, classified: ClassifiedDevice, rssi: Int) -> Unit)? = null
    var onStatusMessage: ((message: String) -> Unit)? = null

    private val scanReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context, intent: Intent) {
            if (!hasLocationPermission()) return
            val results = try {
                wifiManager.scanResults
            } catch (_: SecurityException) {
                emptyList()
            }
            @Suppress("DEPRECATION")
            val connectedBssid = try {
                wifiManager.connectionInfo?.bssid
            } catch (_: Exception) {
                null
            }

            results.forEach { res ->
                val bssid = res.BSSID ?: return@forEach
                @Suppress("DEPRECATION")
                val ssid = res.SSID
                val isConnected = bssid.equals(connectedBssid, ignoreCase = true)
                val classified = DeviceClassifier.classifyWifi(bssid, ssid, isConnected)
                onNetworkDetected?.invoke(bssid, classified, res.level)
            }
        }
    }

    // Швидке опитування поточного підключеного Wi-Fi (без throttling!) — раз на секунду
    private val connectedPollRunnable = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            if (!isRunning) return
            if (hasLocationPermission()) {
                try {
                    @Suppress("DEPRECATION")
                    val info = wifiManager.connectionInfo
                    val bssid = info?.bssid
                    val rssi = info?.rssi ?: -127
                    if (!bssid.isNullOrBlank() && bssid != "02:00:00:00:00:00" && rssi > -110 && rssi < 0) {
                        val rawSsid = info.ssid?.removeSurrounding("\"")
                        val ssid = if (rawSsid == "<unknown ssid>") null else rawSsid
                        val classified = DeviceClassifier.classifyWifi(bssid, ssid, isConnected = true)
                        onNetworkDetected?.invoke(bssid, classified, rssi)
                    }
                } catch (_: Exception) {
                }
            }
            handler.postDelayed(this, CONNECTED_POLL_MS)
        }
    }

    // Періодичний повний скан усіх Wi-Fi мереж (кожні 6 секунд)
    private val fullScanRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            triggerFullScan()
            handler.postDelayed(this, FULL_SCAN_INTERVAL_MS)
        }
    }

    fun start() {
        if (isRunning) return
        if (!hasLocationPermission()) {
            onStatusMessage?.invoke("Потрібен дозвіл на Локацію для Wi-Fi")
            return
        }
        isRunning = true

        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                context,
                scanReceiver,
                IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
                ContextCompat.RECEIVER_EXPORTED
            )
            receiverRegistered = true
        }

        handler.post(connectedPollRunnable)
        handler.post(fullScanRunnable)
    }

    fun stop() {
        isRunning = false
        handler.removeCallbacks(connectedPollRunnable)
        handler.removeCallbacks(fullScanRunnable)
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(scanReceiver)
            } catch (_: IllegalArgumentException) {
            }
            receiverRegistered = false
        }
    }

    private fun triggerFullScan() {
        try {
            @Suppress("DEPRECATION")
            val accepted = wifiManager.startScan()
            if (!accepted) {
                onStatusMessage?.invoke("Wi-Fi ліміт Android: вимкніть Wi-Fi scan throttling у Параметрах розробника")
            }
        } catch (_: Exception) {
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val CONNECTED_POLL_MS = 1000L
        private const val FULL_SCAN_INTERVAL_MS = 6000L
    }
}
