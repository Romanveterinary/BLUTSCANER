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
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

enum class ScanMode {
    WIFI,
    BLE
}

class MainActivity : AppCompatActivity() {

    private lateinit var heatmapView: HeatmapCanvasView
    private lateinit var btnMode: Button
    private lateinit var btnDevices: Button
    private lateinit var btnResetMap: Button
    private lateinit var btnSound: Button
    private lateinit var btnExit: Button
    private lateinit var btnCenterMap: Button
    private lateinit var btnCloseMenu: Button
    private lateinit var menuPanel: LinearLayout
    private lateinit var tvMenuTitle: TextView
    private lateinit var deviceListContainer: LinearLayout
    private lateinit var tvStepsInfo: TextView
    private lateinit var tvStatusSub: TextView
    private lateinit var tvStatusMain: TextView
    private lateinit var signalStrengthBar: ProgressBar

    private lateinit var pdrTracker: PdrTracker
    private lateinit var bleScanner: BleScanner
    private lateinit var wifiScanner: WifiScanner
    private lateinit var beepManager: ProximityBeepManager
    private val signalTracker = SignalTracker()

    private var currentMode: ScanMode = ScanMode.WIFI
    private var targetDeviceId: String? = null
    private var connectedWifiId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()

        pdrTracker = PdrTracker(this)
        bleScanner = BleScanner(this)
        wifiScanner = WifiScanner(this)
        beepManager = ProximityBeepManager()

        setupPdrCallbacks()
        setupScannerCallbacks()
        setupButtons()

        if (hasRequiredPermissions()) {
            startCurrentScanner()
        } else {
            requestRequiredPermissions()
        }

        updateBottomUi()
    }

    private fun bindViews() {
        heatmapView = findViewById(R.id.heatmap_view)
        btnMode = findViewById(R.id.btn_mode)
        btnDevices = findViewById(R.id.btn_devices)
        btnResetMap = findViewById(R.id.btn_reset_map)
        btnSound = findViewById(R.id.btn_sound)
        btnExit = findViewById(R.id.btn_exit)
        btnCenterMap = findViewById(R.id.btn_center_map)
        btnCloseMenu = findViewById(R.id.btn_close_menu)
        menuPanel = findViewById(R.id.menu_panel)
        tvMenuTitle = findViewById(R.id.tv_menu_title)
        deviceListContainer = findViewById(R.id.device_list_container)
        tvStepsInfo = findViewById(R.id.tv_steps_info)
        tvStatusSub = findViewById(R.id.tv_status_sub)
        tvStatusMain = findViewById(R.id.tv_status_main)
        signalStrengthBar = findViewById(R.id.signal_strength_bar)
    }

    private fun setupPdrCallbacks() {
        pdrTracker.onPoseUpdated = { x, y, headingDeg, steps, stepped ->
            heatmapView.updateUserPose(x, y, headingDeg, stepped)
            if (stepped) {
                tvStepsInfo.text = "Кроків: $steps · 1 клітинка = 1 м"
            }
        }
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
                    if (classified.icon == "📶") {
                        connectedWifiId = id
                    }
                    onSignalReceived(id, classified, rssi)
                }
            }
        }
        wifiScanner.onStatusMessage = { msg ->
            runOnUiThread {
                tvStatusSub.text = msg
                tvStatusSub.setTextColor(Color.parseColor("#FFAB40"))
            }
        }
    }

    private fun setupButtons() {
        btnMode.setOnClickListener {
            val nextMode = if (currentMode == ScanMode.WIFI) ScanMode.BLE else ScanMode.WIFI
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

        btnResetMap.setOnClickListener {
            pdrTracker.resetOrigin()
            heatmapView.clearAll()
            signalTracker.resetPeaksOnly()
            tvStepsInfo.text = "Кроків: 0 · 1 клітинка = 1 м"
            updateBottomUi()
            Toast.makeText(this, "Нова карта — пройдіться по кімнаті", Toast.LENGTH_SHORT).show()
        }

        btnCenterMap.setOnClickListener {
            heatmapView.centerOnUser()
        }

        btnSound.setOnClickListener {
            val newState = !beepManager.isSoundEnabled()
            beepManager.setSoundEnabled(newState)
            btnSound.text = if (newState) "🔊" else "🔇"
            btnSound.setBackgroundColor(
                if (newState) Color.parseColor("#388E3C") else Color.parseColor("#616161")
            )
        }

        btnExit.setOnClickListener {
            pdrTracker.stop()
            stopAllScanners()
            beepManager.release()
            finishAffinity()
        }
    }

    private fun switchMode(newMode: ScanMode) {
        stopAllScanners()
        currentMode = newMode
        targetDeviceId = null
        connectedWifiId = null
        beepManager.stop()
        signalTracker.clearAll()
        pdrTracker.resetOrigin()
        heatmapView.clearAll()
        menuPanel.visibility = View.GONE
        tvStepsInfo.text = "Кроків: 0 · 1 клітинка = 1 м"

        if (currentMode == ScanMode.WIFI) {
            btnMode.text = "📶 Wi-Fi"
            btnMode.setBackgroundColor(Color.parseColor("#00897B"))
            tvStatusSub.text = "Пройдіться по квартирі — зафарбує сигнал вашого Wi-Fi"
            tvStatusSub.setTextColor(Color.parseColor("#B0BEC5"))
        } else {
            btnMode.text = "🔵 BLE"
            btnMode.setBackgroundColor(Color.parseColor("#1976D2"))
            tvStatusSub.text = "Пройдіться по кімнаті — маркери стануть у точках піку"
            tvStatusSub.setTextColor(Color.parseColor("#B0BEC5"))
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
        val ux = pdrTracker.xMeters
        val uy = pdrTracker.yMeters

        // 1. Теплова пляма (червона -> жовта -> фіолетова):
        //    - у режимі фокусу малюємо пляму обраного пристрою (Wi-Fi або BLE)
        //    - у режимі Wi-Fi без фокусу автоматично малюємо пляму підключеного роутера
        val shouldPaintHeat = when {
            isTargetMode -> isTarget
            currentMode == ScanMode.WIFI -> (id == connectedWifiId)
            else -> false
        }
        if (shouldPaintHeat) {
            heatmapView.addHeatSample(ux, uy, device.smoothedRssi)
        }

        // 2. Піковий маркер на 2D-карті в реальній точці маршруту (ux, uy)
        if (update.isNewPeak) {
            heatmapView.upsertMarker(
                id = id,
                title = displayTitle,
                peakRssi = device.peakRssi,
                colorInt = device.colorInt,
                x = ux,
                y = uy
            )
        }

        if (isTarget) {
            beepManager.updateRssi(device.smoothedRssi)
        }
        updateBottomUi()
    }

    private fun updateBottomUi() {
        val focusId = targetDeviceId ?: if (currentMode == ScanMode.WIFI) connectedWifiId else null
        val device = focusId?.let { signalTracker.getDevice(it) }

        if (device == null) {
            val count = signalTracker.getSortedDevices().size
            val modeLabel = if (currentMode == ScanMode.WIFI) "Wi-Fi" else "BLE"
            tvStatusMain.text = "2D Карта ($modeLabel) · Знайдено: $count"
            tvStatusMain.setTextColor(Color.WHITE)
            signalStrengthBar.progress = 0
            return
        }

        val trendText = when (device.trend) {
            SignalTrend.WARMER -> " · СИЛЬНІШЕ ↑"
            SignalTrend.COLDER -> " · СЛАБШЕ ↓"
            SignalTrend.STABLE -> ""
        }
        val title = getDisplayTitle(device)
        tvStatusMain.text = "$title\nЗараз: ${device.smoothedRssi} dBm | Пік: ${device.peakRssi} dBm$trendText"
        tvStatusMain.setTextColor(
            when {
                device.smoothedRssi >= -50 -> Color.parseColor("#FF5252") // Червоний — сильний
                device.smoothedRssi >= -68 -> Color.parseColor("#FFD600") // Жовтий — середній
                else -> Color.parseColor("#CE93D8")                        // Фіолетовий — слабкий
            }
        )

        val percent = ((device.smoothedRssi + 95) * 100 / 60).coerceIn(0, 100)
        signalStrengthBar.progress = percent
    }

    private fun openDeviceListMenu() {
        menuPanel.visibility = View.VISIBLE
        deviceListContainer.removeAllViews()

        val modeTitle = if (currentMode == ScanMode.WIFI) "Wi-Fi мережі" else "Bluetooth пристрої"
        tvMenuTitle.text = "$modeTitle (найближчі зверху):"

        if (targetDeviceId != null) {
            val exitTargetBtn = Button(this).apply {
                text = "❌ Скинути фокус (показати всі)"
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
                text = "Поки нічого не знайдено. Перевірте Wi-Fi / Bluetooth та Локацію."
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
                    setBackgroundColor(Color.parseColor("#262B36"))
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
        val actions = arrayOf("🔥 Теплова карта / Пошук цього пристрою", "✏️ Перейменувати")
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
        heatmapView.clearHeatmapOnly()
        heatmapView.keepOnlyMarker(device.id)
        heatmapView.addHeatSample(pdrTracker.xMeters, pdrTracker.yMeters, device.smoothedRssi)
        menuPanel.visibility = View.GONE
        beepManager.start(device.smoothedRssi)
        tvStatusSub.text = "Теплова карта для: ${getDisplayTitle(device)}"
        tvStatusSub.setTextColor(Color.parseColor("#80CBC4"))
        updateBottomUi()
    }

    private fun stopTargetMode() {
        targetDeviceId = null
        heatmapView.clearHeatmapOnly()
        beepManager.stop()
        tvStatusSub.text = if (currentMode == ScanMode.WIFI) {
            "Пройдіться по квартирі — зафарбує сигнал вашого Wi-Fi"
        } else {
            "Пройдіться по кімнаті — маркери стануть у точках піку"
        }
        tvStatusSub.setTextColor(Color.parseColor("#B0BEC5"))
        updateBottomUi()
    }

    private fun showRenameDialog(device: TrackedDevice) {
        val saved = getSavedCustomName(device.id)
        val input = EditText(this).apply {
            setText(saved ?: "")
            hint = "Наприклад: Домашній роутер / Браслет"
        }
        AlertDialog.Builder(this)
            .setTitle("Перейменувати (${device.id.takeLast(5)})")
            .setView(input)
            .setPositiveButton("Зберегти") { _, _ ->
                val newName = input.text.toString().trim()
                saveCustomName(device.id, newName)
                heatmapView.updateMarkerTitle(device.id, getDisplayTitle(device))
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
        if (currentMode == ScanMode.WIFI) {
            bleScanner.stop()
            wifiScanner.start()
        } else {
            wifiScanner.stop()
            bleScanner.start()
        }
    }

    private fun stopAllScanners() {
        bleScanner.stop()
        wifiScanner.stop()
    }

    override fun onResume() {
        super.onResume()
        pdrTracker.start()
        if (hasRequiredPermissions()) {
            startCurrentScanner()
        }
        if (targetDeviceId != null) {
            val rssi = signalTracker.getDevice(targetDeviceId!!)?.smoothedRssi ?: -100
            beepManager.start(rssi)
        }
    }

    override fun onPause() {
        super.onPause()
        pdrTracker.stop()
        stopAllScanners()
        beepManager.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        pdrTracker.stop()
        stopAllScanners()
        beepManager.release()
    }

    private fun hasRequiredPermissions(): Boolean {
        val loc = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val bt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return loc && bt
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            perms.add(Manifest.permission.ACTIVITY_RECOGNITION)
        }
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
            // Перезапускаємо крокомір, якщо користувач щойно надав ACTIVITY_RECOGNITION
            pdrTracker.stop()
            pdrTracker.start()
            if (hasRequiredPermissions()) {
                startCurrentScanner()
            } else {
                Toast.makeText(
                    this,
                    "Надайте дозволи Локації та Bluetooth для роботи сканера",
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
