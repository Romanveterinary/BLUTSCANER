package com.blutscaner

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

enum class ScanMode {
    BLE,
    WIFI
}

class MainActivity : AppCompatActivity() {

    private lateinit var cameraPreview: PreviewView
    private lateinit var radarOverlay: RadarOverlayView
    private lateinit var btnMode: Button
    private lateinit var btnDevices: Button
    private lateinit var btnResetPeaks: Button
    private lateinit var btnSound: Button
    private lateinit var btnCloseMenu: Button
    private lateinit var menuPanel: LinearLayout
    private lateinit var tvMenuTitle: TextView
    private lateinit var deviceListContainer: LinearLayout
    private lateinit var tvDirectionHint: TextView
    private lateinit var tvSensorStatus: TextView
    private lateinit var tvStatusMain: TextView
    private lateinit var signalStrengthBar: ProgressBar

    private lateinit var orientationTracker: OrientationTracker
    private lateinit var bleScanner: BleScanner
    private lateinit var wifiScanner: WifiScanner
    private lateinit var beepManager: ProximityBeepManager
    private val signalTracker = SignalTracker()

    private var currentMode: ScanMode = ScanMode.BLE
    private var targetDeviceId: String? = null
    private var cameraStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()

        orientationTracker = OrientationTracker(this)
        bleScanner = BleScanner(this)
        wifiScanner = WifiScanner(this)
        beepManager = ProximityBeepManager()

        setupOrientationLoop()
        setupScannerCallbacks()
        setupButtons()

        if (hasRequiredPermissions()) {
            startCamera()
            startCurrentScanner()
        } else {
            requestRequiredPermissions()
        }

        updateBottomUi()
    }

    private fun bindViews() {
        cameraPreview = findViewById(R.id.camera_preview)
        radarOverlay = findViewById(R.id.radar_overlay)
        btnMode = findViewById(R.id.btn_mode)
        btnDevices = findViewById(R.id.btn_devices)
        btnResetPeaks = findViewById(R.id.btn_reset_peaks)
        btnSound = findViewById(R.id.btn_sound)
        btnCloseMenu = findViewById(R.id.btn_close_menu)
        menuPanel = findViewById(R.id.menu_panel)
        tvMenuTitle = findViewById(R.id.tv_menu_title)
        deviceListContainer = findViewById(R.id.device_list_container)
        tvDirectionHint = findViewById(R.id.tv_direction_hint)
        tvSensorStatus = findViewById(R.id.tv_sensor_status)
        tvStatusMain = findViewById(R.id.tv_status_main)
        signalStrengthBar = findViewById(R.id.signal_strength_bar)
    }

    private fun setupOrientationLoop() {
        if (!orientationTracker.isAvailable) {
            tvSensorStatus.text = "Гіроскоп/компас недоступний"
            tvSensorStatus.setTextColor(Color.parseColor("#FFAB40"))
            return
        }
        orientationTracker.onOrientationChanged = { az, pitch ->
            radarOverlay.updateCameraOrientation(az, pitch)
            tvSensorStatus.text = "Азимут: ${az.roundToInt()}° · Нахил: ${pitch.roundToInt()}°"
            renderDirectionHint()
        }
    }

    private fun startCamera() {
        if (cameraStarted) return
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            try {
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(cameraPreview.surfaceProvider)
                }
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                cameraStarted = true
            } catch (e: Exception) {
                Toast.makeText(this, "Помилка камери: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun setupScannerCallbacks() {
        bleScanner.onDeviceDetected = { id, classified, rssi ->
            runOnUiThread {
                if (currentMode == ScanMode.BLE) {
                    onSignalReceived(id, classified, rssi)
                }
            }
        }
        bleScanner.onError = { msg ->
            runOnUiThread {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }

        wifiScanner.onNetworkDetected = { id, classified, rssi ->
            runOnUiThread {
                if (currentMode == ScanMode.WIFI) {
                    onSignalReceived(id, classified, rssi)
                }
            }
        }
        wifiScanner.onStatusMessage = { msg ->
            runOnUiThread {
                tvSensorStatus.text = msg
                tvSensorStatus.setTextColor(Color.parseColor("#FFAB40"))
            }
        }
    }

    private fun setupButtons() {
        btnMode.setOnClickListener {
            val nextMode = if (currentMode == ScanMode.BLE) ScanMode.WIFI else ScanMode.BLE
            switchMode(nextMode)
        }

        btnDevices.setOnClickListener {
            if (menuPanel.visibility == View.VISIBLE) {
                menuPanel.visibility = View.GONE
            } else {
                openDeviceListMenu()
            }
        }

        btnCloseMenu.setOnClickListener {
            menuPanel.visibility = View.GONE
        }

        btnResetPeaks.setOnClickListener {
            radarOverlay.clearAll()
            signalTracker.resetPeaksOnly()
            tvDirectionHint.visibility = View.GONE
            updateBottomUi()
            Toast.makeText(this, "Піки та бульки скинуто", Toast.LENGTH_SHORT).show()
        }

        btnSound.setOnClickListener {
            val newState = !beepManager.isSoundEnabled()
            beepManager.setSoundEnabled(newState)
            btnSound.text = if (newState) "🔊" else "🔇"
            btnSound.setBackgroundColor(
                if (newState) Color.parseColor("#388E3C") else Color.parseColor("#616161")
            )
        }
    }

    private fun switchMode(newMode: ScanMode) {
        stopAllScanners()
        currentMode = newMode
        targetDeviceId = null
        beepManager.stop()
        radarOverlay.setTargetId(null)
        radarOverlay.clearAll()
        signalTracker.clearAll()
        menuPanel.visibility = View.GONE
        tvDirectionHint.visibility = View.GONE

        if (currentMode == ScanMode.BLE) {
            btnMode.text = "🔵 BLE"
            btnMode.setBackgroundColor(Color.parseColor("#1976D2"))
        } else {
            btnMode.text = "📶 Wi-Fi"
            btnMode.setBackgroundColor(Color.parseColor("#00897B"))
        }

        updateBottomUi()
        if (hasRequiredPermissions()) {
            startCurrentScanner()
        }
    }

    private fun onSignalReceived(id: String, classified: ClassifiedDevice, rssi: Int) {
        val isTargetMode = targetDeviceId != null
        val isTarget = (id == targetDeviceId)

        val update = signalTracker.recordSignal(
            id = id,
            classified = classified,
            rssi = rssi,
            isTargetMode = isTargetMode,
            isTarget = isTarget
        )

        val device = update.device
        val displayTitle = getDisplayTitle(device)

        if (update.isNewPeak || (update.qualifiesForAr && !radarOverlay.hasBubble(id))) {
            radarOverlay.placeOrMoveBubble(
                id = id,
                title = displayTitle,
                peakRssi = device.peakRssi,
                colorInt = device.colorInt,
                azimuthDeg = orientationTracker.azimuthDeg,
                pitchDeg = orientationTracker.pitchDeg
            )
        }

        if (isTarget) {
            beepManager.updateRssi(device.smoothedRssi)
            updateBottomUi()
            renderDirectionHint()
        } else if (!isTargetMode) {
            updateBottomUi()
        }
    }

    private fun renderDirectionHint() {
        if (targetDeviceId == null) {
            tvDirectionHint.visibility = View.GONE
            return
        }

        val hint = radarOverlay.getDirectionHintForTarget()
        val (text, colorHex) = when (hint) {
            DirectionHint.STRAIGHT -> "⬆ ПРЯМО ДО ПІКУ" to "#00E676"
            DirectionHint.LEFT -> "⬅ ПІК ЛІВОРУЧ" to "#FFD740"
            DirectionHint.RIGHT -> "➡ ПІК ПРАВОРУЧ" to "#FFD740"
            DirectionHint.BEHIND -> "↩ ПІК ПОЗАДУ — РОЗВЕРНІТЬСЯ" to "#FF5252"
            DirectionHint.NONE -> "" to "#FFFFFF"
        }

        if (text.isEmpty()) {
            tvDirectionHint.visibility = View.GONE
        } else {
            tvDirectionHint.visibility = View.VISIBLE
            tvDirectionHint.text = text
            tvDirectionHint.setTextColor(Color.parseColor(colorHex))
        }
    }

    private fun updateBottomUi() {
        val targetId = targetDeviceId
        if (targetId == null) {
            val count = signalTracker.getSortedDevices().size
            val modeLabel = if (currentMode == ScanMode.BLE) "BLE" else "Wi-Fi"
            tvStatusMain.text = "Радар ($modeLabel) · Знайдено: $count"
            tvStatusMain.setTextColor(Color.WHITE)
            signalStrengthBar.progress = 0
            return
        }

        val device = signalTracker.getDevice(targetId)
        if (device == null) {
            tvStatusMain.text = "Пошук цілі..."
            signalStrengthBar.progress = 0
            return
        }

        val trendText = when (device.trend) {
            SignalTrend.WARMER -> " · ТЕПЛІШЕ ↑"
            SignalTrend.COLDER -> " · ХОЛОДНІШЕ ↓"
            SignalTrend.STABLE -> ""
        }
        val title = getDisplayTitle(device)
        tvStatusMain.text = "$title\nЗараз: ${device.smoothedRssi} dBm | Пік: ${device.peakRssi} dBm$trendText"
        tvStatusMain.setTextColor(
            when (device.trend) {
                SignalTrend.WARMER -> Color.parseColor("#00E676")
                SignalTrend.COLDER -> Color.parseColor("#FF5252")
                SignalTrend.STABLE -> Color.WHITE
            }
        )

        val percent = ((device.smoothedRssi + 95) * 100 / 60).coerceIn(0, 100)
        signalStrengthBar.progress = percent
    }

    private fun openDeviceListMenu() {
        menuPanel.visibility = View.VISIBLE
        deviceListContainer.removeAllViews()

        val modeTitle = if (currentMode == ScanMode.BLE) "Bluetooth пристрої" else "Wi-Fi мережі"
        tvMenuTitle.text = "$modeTitle (найближчі зверху):"

        if (targetDeviceId != null) {
            val exitTargetBtn = Button(this).apply {
                text = "❌ Вийти з режиму пошуку (показати всі)"
                isAllCaps = false
                setBackgroundColor(Color.parseColor("#C62828"))
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, 14) }
                setOnClickListener {
                    stopTargetMode()
                    openDeviceListMenu()
                }
            }
            deviceListContainer.addView(exitTargetBtn)
        }

        val sorted = signalTracker.getSortedDevices()
        if (sorted.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Поки нічого не знайдено. Перевірте Bluetooth/Wi-Fi та GPS."
                setTextColor(Color.LTGRAY)
                textSize = 14f
                setPadding(8, 12, 8, 12)
            }
            deviceListContainer.addView(emptyTv)
            return
        }

        sorted.forEach { device ->
            val isTarget = (device.id == targetDeviceId)
            val title = getDisplayTitle(device)
            val peakPart = if (device.peakRssi > -100) " | Пік: ${device.peakRssi}" else ""

            val btn = Button(this).apply {
                text = (if (isTarget) "🎯 " else "") + "$title\nЗараз: ${device.smoothedRssi} dBm$peakPart"
                isAllCaps = false
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(24, 16, 24, 16)
                if (isTarget) {
                    setBackgroundColor(Color.parseColor("#2E7D32"))
                    setTextColor(Color.WHITE)
                } else {
                    setBackgroundColor(Color.parseColor("#262626"))
                    setTextColor(device.colorInt)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, 8) }

                setOnClickListener { showDeviceActionDialog(device) }
            }
            deviceListContainer.addView(btn)
        }
    }

    private fun showDeviceActionDialog(device: TrackedDevice) {
        val title = getDisplayTitle(device)
        val actions = arrayOf("🎯 Шукати цей пристрій", "✏️ Перейменувати")
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> startTargetMode(device)
                    1 -> showRenameDialog(device)
                }
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    private fun startTargetMode(device: TrackedDevice) {
        targetDeviceId = device.id
        radarOverlay.setTargetId(device.id)
        radarOverlay.keepOnly(device.id)
        menuPanel.visibility = View.GONE
        beepManager.start(device.smoothedRssi)
        updateBottomUi()
        renderDirectionHint()
        Toast.makeText(this, "Фокус: ${getDisplayTitle(device)}", Toast.LENGTH_SHORT).show()
    }

    private fun stopTargetMode() {
        targetDeviceId = null
        radarOverlay.setTargetId(null)
        beepManager.stop()
        tvDirectionHint.visibility = View.GONE
        updateBottomUi()
    }

    private fun showRenameDialog(device: TrackedDevice) {
        val saved = getSavedCustomName(device.id)
        val input = EditText(this).apply {
            setText(saved ?: "")
            hint = "Наприклад: Мій годинник"
        }
        AlertDialog.Builder(this)
            .setTitle("Перейменувати (${device.id.takeLast(5)})")
            .setView(input)
            .setPositiveButton("Зберегти") { _, _ ->
                val newName = input.text.toString().trim()
                saveCustomName(device.id, newName)
                radarOverlay.updateBubbleTitle(device.id, getDisplayTitle(device), device.peakRssi)
                openDeviceListMenu()
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    private fun getDisplayTitle(device: TrackedDevice): String {
        val custom = getSavedCustomName(device.id)
        return if (!custom.isNullOrBlank()) {
            "${device.classified.icon} $custom"
        } else {
            "${device.classified.icon} ${device.classified.label}"
        }
    }

    private fun getSavedCustomName(id: String): String? {
        val prefs = getSharedPreferences(PREFS_NAMES, Context.MODE_PRIVATE)
        return prefs.getString(id, null)
    }

    private fun saveCustomName(id: String, name: String) {
        val prefs = getSharedPreferences(PREFS_NAMES, Context.MODE_PRIVATE)
        if (name.isBlank()) {
            prefs.edit().remove(id).apply()
        } else {
            prefs.edit().putString(id, name).apply()
        }
    }

    private fun startCurrentScanner() {
        if (currentMode == ScanMode.BLE) {
            wifiScanner.stop()
            bleScanner.start()
        } else {
            bleScanner.stop()
            wifiScanner.start()
        }
    }

    private fun stopAllScanners() {
        bleScanner.stop()
        wifiScanner.stop()
    }

    override fun onResume() {
        super.onResume()
        orientationTracker.start()
        if (hasRequiredPermissions()) {
            startCamera()
            startCurrentScanner()
        }
        if (targetDeviceId != null) {
            val rssi = signalTracker.getDevice(targetDeviceId!!)?.smoothedRssi ?: -100
            beepManager.start(rssi)
        }
    }

    override fun onPause() {
        super.onPause()
        orientationTracker.stop()
        stopAllScanners()
        beepManager.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        orientationTracker.stop()
        stopAllScanners()
        beepManager.release()
    }

    private fun hasRequiredPermissions(): Boolean {
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val loc = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val bt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return cam && loc && bt
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), PERMISSION_REQ_CODE)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQ_CODE) {
            if (hasRequiredPermissions()) {
                startCamera()
                startCurrentScanner()
            } else {
                Toast.makeText(
                    this,
                    "Надайте дозволи Камери, Локації та Bluetooth для роботи сканера",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    companion object {
        private const val PERMISSION_REQ_CODE = 202
        private const val PREFS_NAMES = "BlutScanerDeviceNames"
    }
}
