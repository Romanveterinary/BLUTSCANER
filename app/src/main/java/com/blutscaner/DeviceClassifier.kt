package com.blutscaner

import android.bluetooth.le.ScanRecord
import android.os.ParcelUuid
import java.util.Locale

data class ClassifiedDevice(
    val icon: String,
    val label: String,
    val category: String
)

object DeviceClassifier {

    fun classifyBle(
        mac: String,
        rawName: String?,
        scanRecord: ScanRecord?
    ): ClassifiedDevice {
        val shortMac = mac.takeLast(5)
        val cleanName = rawName?.trim().orEmpty()

        // 1. Якщо є публічне ім'я — визначаємо категорію за ключовими словами
        if (cleanName.isNotEmpty()) {
            val lower = cleanName.lowercase(Locale.ROOT)
            val (icon, category) = when {
                containsAny(lower, "watch", "band", "miband", "amazfit", "garmin", "fitbit", "bip", "gts", "gtr", "whoop") ->
                    "⌚" to "Годинник"
                containsAny(lower, "airpods", "buds", "pods", "freebuds", "ear", "wh-", "wf-", "jbl", "bose", "beats", "headphone", "audio", "sennheiser", "marshall") ->
                    "🎧" to "Аудіо"
                containsAny(lower, "tv", "bravia", "webos", "tizen", "chromecast", "shield", "mi box", "firetv") ->
                    "📺" to "ТБ / Медіа"
                containsAny(lower, "tag", "tile", "chipolo", "smarttag", "airtag") ->
                    "📍" to "Трекер"
                containsAny(lower, "iphone", "ipad", "galaxy", "pixel", "redmi", "poco", "xiaomi", "oneplus", "phone") ->
                    "📱" to "Телефон"
                containsAny(lower, "macbook", "laptop", "desktop", "pc", "keyboard", "mouse", "mx ", "logi") ->
                    "💻" to "ПК / Периферія"
                containsAny(lower, "speaker", "homepod", "echo", "sonos", "soundbar") ->
                    "🔊" to "Колонка"
                else -> "🔵" to "Bluetooth"
            }
            return ClassifiedDevice(icon, "$cleanName ($shortMac)", category)
        }

        // 2. Перевірка BLE Service UUIDs
        val serviceUuids: List<ParcelUuid> = scanRecord?.serviceUuids.orEmpty()
        for (parcelUuid in serviceUuids) {
            val shortUuid = parcelUuid.uuid.toString().substring(4, 8).uppercase(Locale.ROOT)
            when (shortUuid) {
                "180D" -> return ClassifiedDevice("⌚", "Фітнес-браслет ($shortMac)", "Годинник")
                "1812" -> return ClassifiedDevice("⌨️", "Клавіатура/Миша ($shortMac)", "Периферія")
                "FE2C" -> return ClassifiedDevice("🎧", "Google Fast Pair ($shortMac)", "Аудіо/Android")
                "FEED" -> return ClassifiedDevice("📍", "Tile Трекер ($shortMac)", "Трекер")
                "FD5A" -> return ClassifiedDevice("📍", "Samsung SmartTag ($shortMac)", "Трекер")
                "FEAA" -> return ClassifiedDevice("📍", "BLE Маяк ($shortMac)", "Трекер")
                "FCF1" -> return ClassifiedDevice("📱", "Android Nearby ($shortMac)", "Телефон")
            }
        }

        // 3. Перевірка ManufacturerData (Company ID + тип пакета)
        val manufacturerData = scanRecord?.manufacturerSpecificData
        if (manufacturerData != null && manufacturerData.size() > 0) {
            for (i in 0 until manufacturerData.size()) {
                val companyId = manufacturerData.keyAt(i)
                val bytes = manufacturerData.valueAt(i)
                val firstByte = if (bytes != null && bytes.isNotEmpty()) bytes[0].toInt() and 0xFF else -1

                when (companyId) {
                    0x004C -> { // Apple Continuity
                        return when (firstByte) {
                            0x07 -> ClassifiedDevice("🎧", "Apple AirPods/Beats ($shortMac)", "Аудіо")
                            0x12 -> ClassifiedDevice("📍", "Apple AirTag/FindMy ($shortMac)", "Трекер")
                            0x10 -> ClassifiedDevice("📱", "Apple iPhone/Mac ($shortMac)", "Телефон")
                            0x05, 0x06 -> ClassifiedDevice("📺", "Apple TV / HomePod ($shortMac)", "ТБ / Медіа")
                            0x09 -> ClassifiedDevice("📱", "Apple AirPlay ($shortMac)", "Телефон")
                            else -> ClassifiedDevice("🍎", "Apple пристрій ($shortMac)", "Apple")
                        }
                    }
                    0x0075 -> return ClassifiedDevice("📱", "Samsung ($shortMac)", "Samsung")
                    0x0157, 0x038F -> return ClassifiedDevice("⌚", "Xiaomi / Mi Band ($shortMac)", "Годинник")
                    0x0087 -> return ClassifiedDevice("⌚", "Garmin ($shortMac)", "Годинник")
                    0x012D -> return ClassifiedDevice("🎧", "Sony Audio ($shortMac)", "Аудіо")
                    0x0006 -> return ClassifiedDevice("💻", "Windows PC ($shortMac)", "ПК")
                    0x00E0 -> return ClassifiedDevice("📱", "Google / Android ($shortMac)", "Телефон")
                    0x0059 -> return ClassifiedDevice("📍", "Nordic BLE ($shortMac)", "Трекер")
                    0x027D -> return ClassifiedDevice("⌚", "Huawei пристрій ($shortMac)", "Годинник/Телефон")
                }
            }
        }

        // 4. Невідомий пристрій без метаданих
        return ClassifiedDevice("❓", "Невідомий BLE ($shortMac)", "Невідомо")
    }

    fun classifyWifi(bssid: String, ssid: String?, isConnected: Boolean): ClassifiedDevice {
        val shortMac = bssid.takeLast(5)
        val name = if (ssid.isNullOrBlank()) "[Прихована Wi-Fi]" else ssid
        val icon = if (isConnected) "📶" else "📡"
        val suffix = if (isConnected) " · Підключено" else ""
        return ClassifiedDevice(icon, "$name$suffix ($shortMac)", "Wi-Fi")
    }

    private fun containsAny(text: String, vararg keywords: String): Boolean {
        return keywords.any { text.contains(it) }
    }
}
