package com.blutscaner

import android.graphics.Color

enum class SignalTrend {
    WARMER,
    COLDER,
    STABLE
}

data class TrackedDevice(
    val id: String,
    var classified: ClassifiedDevice,
    val colorInt: Int,
    var lastRssi: Int = -100,
    var smoothedRssi: Int = -100,
    var previousSmoothedRssi: Int = -100,
    var peakRssi: Int = -100,
    var trend: SignalTrend = SignalTrend.STABLE,
    var lastSeenMs: Long = 0L,
    val rssiWindow: ArrayDeque<Int> = ArrayDeque()
)

data class SignalUpdate(
    val device: TrackedDevice,
    val isNewPeak: Boolean,
    val qualifiesForAr: Boolean
)

class SignalTracker {

    private val devices = LinkedHashMap<String, TrackedDevice>()

    private val palette = intArrayOf(
        Color.parseColor("#FF5252"),
        Color.parseColor("#00E676"),
        Color.parseColor("#448AFF"),
        Color.parseColor("#FFD740"),
        Color.parseColor("#18FFFF"),
        Color.parseColor("#E040FB"),
        Color.parseColor("#FF9100"),
        Color.parseColor("#69F0AE")
    )

    fun recordSignal(
        id: String,
        classified: ClassifiedDevice,
        rssi: Int,
        isTargetMode: Boolean,
        isTarget: Boolean
    ): SignalUpdate {
        val now = System.currentTimeMillis()
        val existing = devices[id]
        val device = if (existing != null) {
            // Оновлюємо класифікацію, якщо нова більш інформативна (не "❓")
            if (existing.classified.icon == "❓" && classified.icon != "❓") {
                existing.classified = classified
            } else if (classified.icon != "❓") {
                existing.classified = classified
            }
            existing
        } else {
            TrackedDevice(
                id = id,
                classified = classified,
                colorInt = colorForId(id)
            ).also { devices[id] = it }
        }

        device.lastRssi = rssi
        device.lastSeenMs = now

        // Медіанний фільтр по останніх 5 пакетах — ріже випадкові відскоки сигналу
        device.rssiWindow.addLast(rssi)
        if (device.rssiWindow.size > MEDIAN_WINDOW_SIZE) {
            device.rssiWindow.removeFirst()
        }
        val newSmoothed = median(device.rssiWindow)
        device.previousSmoothedRssi = device.smoothedRssi
        device.smoothedRssi = newSmoothed

        device.trend = when {
            device.previousSmoothedRssi == -100 -> SignalTrend.STABLE
            newSmoothed >= device.previousSmoothedRssi + 2 -> SignalTrend.WARMER
            newSmoothed <= device.previousSmoothedRssi - 2 -> SignalTrend.COLDER
            else -> SignalTrend.STABLE
        }

        // У режимі фокусу беремо ціль навіть зі слабким сигналом; у радарі відсікаємо далекий шум
        val qualifiesForAr = if (isTargetMode) {
            isTarget
        } else {
            newSmoothed >= AR_RSSI_THRESHOLD
        }

        // Гістерезис: переносимо пік тільки якщо побили попередній мінімум на +2 dBm (або це перший пік)
        val isNewPeak = if (qualifiesForAr) {
            if (device.peakRssi == -100 || newSmoothed >= device.peakRssi + PEAK_HYSTERESIS_DB) {
                device.peakRssi = newSmoothed
                true
            } else {
                false
            }
        } else {
            false
        }

        return SignalUpdate(device, isNewPeak, qualifiesForAr)
    }

    fun getDevice(id: String): TrackedDevice? = devices[id]

    fun getSortedDevices(): List<TrackedDevice> {
        return devices.values.sortedByDescending { it.smoothedRssi }
    }

    fun resetPeaksOnly() {
        devices.values.forEach {
            it.peakRssi = -100
            it.rssiWindow.clear()
            it.trend = SignalTrend.STABLE
        }
    }

    fun clearAll() {
        devices.clear()
    }

    private fun median(values: Collection<Int>): Int {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2
        }
    }

    private fun colorForId(id: String): Int {
        val positiveHash = id.hashCode() and 0x7fffffff
        return palette[positiveHash % palette.size]
    }

    companion object {
        const val AR_RSSI_THRESHOLD = -80
        private const val MEDIAN_WINDOW_SIZE = 5
        private const val PEAK_HYSTERESIS_DB = 2
    }
}
