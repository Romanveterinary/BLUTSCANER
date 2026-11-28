package com.blutscaner

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat

class BleScanner(private val context: Context) {

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter = bluetoothManager.adapter
    private var isScanning = false

    var onDeviceDetected: ((id: String, classified: ClassifiedDevice, rssi: Int) -> Unit)? = null
    var onError: ((message: String) -> Unit)? = null

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { handleResult(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            isScanning = false
            Log.e(TAG, "BLE scan failed with code=$errorCode")
            onError?.invoke("Помилка BLE сканування (код $errorCode)")
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleResult(result: ScanResult) {
        val device = result.device ?: return
        val mac = device.address ?: return
        val rssi = result.rssi
        if (rssi >= 0 || rssi < -110) return

        // На Android 12+ device.name вимагає BLUETOOTH_CONNECT, а scanRecord.deviceName — ні
        val recordName = result.scanRecord?.deviceName
        val btName = if (hasConnectPermission()) {
            try {
                device.name
            } catch (_: SecurityException) {
                null
            }
        } else {
            null
        }

        val rawName = if (!recordName.isNullOrBlank()) recordName else btName
        val classified = DeviceClassifier.classifyBle(mac, rawName, result.scanRecord)
        onDeviceDetected?.invoke(mac, classified, rssi)
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (isScanning) return
        if (!hasScanPermission()) {
            onError?.invoke("Немає дозволу на BLE сканування")
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            onError?.invoke("Увімкніть Bluetooth на телефоні")
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            onError?.invoke("BLE сканер недоступний")
            return
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0L)
            .build()

        try {
            scanner.startScan(null, settings, scanCallback)
            isScanning = true
        } catch (e: Exception) {
            isScanning = false
            Log.e(TAG, "Failed to start BLE scan", e)
            onError?.invoke("Не вдалося запустити BLE: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        if (!isScanning) return
        isScanning = false
        if (!hasScanPermission()) return
        try {
            bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping BLE scan", e)
        }
    }

    private fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    companion object {
        private const val TAG = "BleScanner"
    }
}
