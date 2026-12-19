package id.merapi.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class MonitoringService : Service() {
    companion object {
        const val ACTION_START = "id.merapi.watch.action.START"
        const val ACTION_STOP = "id.merapi.watch.action.STOP"
        const val EXTRA_RADIUS_KM = "radiusKm"
        const val EXTRA_MIN_MAGNITUDE = "minMagnitude"
        const val EXTRA_INTERVAL_MINUTES = "intervalMinutes"
        const val PREFS = "merapi_monitoring"
        const val KEY_RUNNING = "running"
        private const val KEY_RADIUS = "radius_km"
        private const val KEY_MIN_MAG = "min_magnitude"
        private const val KEY_INTERVAL = "interval_minutes"
        private const val KEY_SEEN = "seen_event_keys"
        private const val CHANNEL_ID = "merapi_monitoring_channel"
        private const val ALERT_CHANNEL_ID = "merapi_earthquake_alerts"
        private const val SERVICE_NOTIFICATION_ID = 7300
        private const val MERAPI_LAT = -7.5407
        private const val MERAPI_LON = 110.4457
    }

    private var scheduler: ScheduledExecutorService? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMonitoring()
            return START_NOT_STICKY
        }

        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (intent?.action == ACTION_START) {
            prefs.edit()
                .putInt(KEY_RADIUS, intent.getIntExtra(EXTRA_RADIUS_KM, 150))
                .putFloat(KEY_MIN_MAG, intent.getDoubleExtra(EXTRA_MIN_MAGNITUDE, 2.0).toFloat())
                .putInt(KEY_INTERVAL, intent.getIntExtra(EXTRA_INTERVAL_MINUTES, 5))
                .apply()
        }

        startAsForeground()
        prefs.edit().putBoolean(KEY_RUNNING, true).apply()
        if (scheduler == null || scheduler?.isShutdown == true) startPolling()
        return START_STICKY
    }

    private fun startAsForeground() {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(this, 7300, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Merapi Watch aktif")
            .setContentText("Memeriksa katalog gempa BMKG dan USGS secara berkala")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Pemantauan data publik sedang berjalan. Pemeriksaan dapat tertunda oleh mode hemat baterai, Doze, atau jaringan."))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(this, SERVICE_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(SERVICE_NOTIFICATION_ID, notification)
        }
    }

    private fun startPolling() {
        val interval = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_INTERVAL, 5).coerceIn(2, 30)
        scheduler = Executors.newSingleThreadScheduledExecutor()
        scheduler?.scheduleWithFixedDelay({
            try {
                checkEarthquakes()
            } catch (_: Exception) {
                // Kegagalan sumber tidak menghentikan layanan; percobaan berikutnya tetap dijalankan.
            }
        }, 0, interval.toLong(), TimeUnit.MINUTES)
    }

    private fun checkEarthquakes() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val radius = prefs.getInt(KEY_RADIUS, 150).toDouble()
        val minMagnitude = prefs.getFloat(KEY_MIN_MAG, 2.0f).toDouble()
        val seen = prefs.getStringSet(KEY_SEEN, emptySet())?.toMutableSet() ?: mutableSetOf()
        val discovered = mutableListOf<Quake>()

        // USGS: query katalog GeoJSON di sekitar koordinat Gunung Merapi.
        val start = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)))
        val encodedStart = URLEncoder.encode(start, "UTF-8")
        val usgsUrl = "https://earthquake.usgs.gov/fdsnws/event/1/query?format=geojson&latitude=$MERAPI_LAT&longitude=$MERAPI_LON&maxradiuskm=$radius&starttime=$encodedStart&orderby=time&limit=100"
        val usgs = fetchJson(usgsUrl)
        val features = usgs?.optJSONArray("features") ?: JSONArray()
        for (i in 0 until features.length()) {
            val feature = features.optJSONObject(i) ?: continue
            val props = feature.optJSONObject("properties") ?: continue
            val geometry = feature.optJSONObject("geometry") ?: continue
            val coords = geometry.optJSONArray("coordinates") ?: continue
            if (coords.length() < 2) continue
            val lon = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            val depth = coords.optDouble(2, Double.NaN)
            val mag = props.optDouble("mag", Double.NaN)
            if (lat.isNaN() || lon.isNaN() || mag.isNaN()) continue
            val distance = distanceKm(MERAPI_LAT, MERAPI_LON, lat, lon)
            if (distance <= radius) {
                discovered.add(Quake(
                    id = "USGS-${feature.optString("id")}",
                    source = "USGS",
                    magnitude = mag,
                    place = props.optString("place", "Lokasi tidak tersedia"),
                    distanceKm = distance,
                    timeMs = props.optLong("time", System.currentTimeMillis()),
                    depthKm = if (depth.isNaN()) null else depth
                ))
            }
        }

        // BMKG: endpoint publik terbaru; parser mencari object gempa dari struktur JSON bertingkat.
        val bmkg = fetchJson("https://www.bmkg.go.id/publik/gempa")
        val bmkgObject = findBMKGObject(bmkg)
        if (bmkgObject != null) {
            val mag = valueAsDouble(bmkgObject, "Magnitude")
            val lat = parseCoordinate(findValue(bmkgObject, "Lintang"), true)
            val lonValue = findValue(bmkgObject, "Bujur")
            val lon = parseCoordinate(lonValue, false)
            val coordsText = findValue(bmkgObject, "Coordinates")?.toString()
            var finalLat = lat
            var finalLon = lon
            if ((finalLat == null || finalLon == null) && coordsText != null && coordsText.contains(",")) {
                val parts = coordsText.split(",")
                finalLat = parseCoordinate(parts.getOrNull(0), true)
                finalLon = parseCoordinate(parts.getOrNull(1), false)
            }
            if (mag != null && finalLat != null && finalLon != null) {
                val distance = distanceKm(MERAPI_LAT, MERAPI_LON, finalLat, finalLon)
                if (distance <= radius) {
                    val dateTime = findValue(bmkgObject, "DateTime")?.toString()
                    val time = parseTime(dateTime) ?: System.currentTimeMillis()
                    discovered.add(Quake(
                        id = "BMKG-${time}-${mag}-${finalLat}-${finalLon}",
                        source = "BMKG",
                        magnitude = mag,
                        place = findValue(bmkgObject, "Wilayah")?.toString() ?: "Gempa terbaru BMKG",
                        distanceKm = distance,
                        timeMs = time,
                        depthKm = valueAsDouble(bmkgObject, "Kedalaman")
                    ))
                }
            }
        }

        val currentKeys = discovered.map { it.id }.toSet()
        if (seen.isEmpty()) {
            // Baseline awal: tidak membunyikan notifikasi untuk kejadian lama saat pengguna baru mengaktifkan fitur.
            seen.addAll(currentKeys)
        } else {
            discovered.forEach { quake ->
                if (!seen.contains(quake.id) && quake.magnitude >= minMagnitude) {
                    showEarthquakeAlert(quake)
                }
                seen.add(quake.id)
            }
        }
        // Simpan maksimal 150 ID terakhir agar preferences tidak tumbuh terus-menerus.
        val trimmed = seen.toList().takeLast(150).toSet()
        prefs.edit().putStringSet(KEY_SEEN, trimmed).apply()
        prefs.edit().putLong("last_successful_check", System.currentTimeMillis()).apply()
    }

    private fun fetchJson(urlText: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(urlText).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 12000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "MerapiWatch/1.0 (Android app)")
            }
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun findBMKGObject(value: Any?, depth: Int = 0): JSONObject? {
        if (value == null || depth > 10) return null
        when (value) {
            is JSONObject -> {
                val hasMag = value.has("Magnitude") || value.has("magnitude")
                val hasCoordinate = value.has("Lintang") || value.has("lintang") || value.has("Coordinates") || value.has("coordinates")
                if (hasMag && hasCoordinate) return value
                val keys = value.keys()
                while (keys.hasNext()) {
                    val found = findBMKGObject(value.opt(keys.next()), depth + 1)
                    if (found != null) return found
                }
            }
            is JSONArray -> {
                for (i in 0 until value.length()) {
                    val found = findBMKGObject(value.opt(i), depth + 1)
                    if (found != null) return found
                }
            }
        }
        return null
    }

    private fun findValue(obj: JSONObject, key: String): Any? {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val current = keys.next()
            if (current.equals(key, ignoreCase = true)) return obj.opt(current)
        }
        return null
    }

    private fun valueAsDouble(obj: JSONObject, key: String): Double? {
        val value = findValue(obj, key) ?: return null
        return value.toString().replace(',', '.').filter { it.isDigit() || it == '.' || it == '-' }.toDoubleOrNull()
    }

    private fun parseCoordinate(value: Any?, isLatitude: Boolean): Double? {
        if (value == null) return null
        val raw = value.toString().uppercase(Locale.ROOT).replace(',', '.')
        val number = Regex("-?\\d+(?:\\.\\d+)?").find(raw)?.value?.toDoubleOrNull() ?: return null
        if (isLatitude && (raw.contains("BT") || raw.contains("BB") || raw.contains("TIMUR") || raw.contains("BARAT"))) return null
        if (!isLatitude && (raw.contains("LS") || raw.contains("LU") || raw.contains("SELATAN") || raw.contains("UTARA"))) return null
        return when {
            raw.contains("LS") || Regex("\\bS\\b").containsMatchIn(raw) || raw.contains("SELATAN") || raw.contains("BB") || raw.contains("BARAT") -> -kotlin.math.abs(number)
            raw.contains("LU") || Regex("\\bN\\b").containsMatchIn(raw) || raw.contains("UTARA") || raw.contains("BT") || raw.contains("TIMUR") -> kotlin.math.abs(number)
            else -> number
        }
    }

    private fun parseTime(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        return try {
            val formats = listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ssXXX")
            for (pattern in formats) {
                try {
                    val parser = java.text.SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                    return parser.parse(value)?.time
                } catch (_: Exception) { }
            }
            null
        } catch (_: Exception) { null }
    }

    private fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val rad = Math.PI / 180.0
        val dLat = (lat2 - lat1) * rad
        val dLon = (lon2 - lon1) * rad
        val a = sin(dLat / 2) * sin(dLat / 2) + cos(lat1 * rad) * cos(lat2 * rad) * sin(dLon / 2) * sin(dLon / 2)
        return 6371.0 * 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
    }

    private fun showEarthquakeAlert(quake: Quake) {
        val openApp = packageManager.getLaunchIntentForPackage(packageName)
        val pending = openApp?.let { PendingIntent.getActivity(this, quake.id.hashCode(), it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        val text = "M ${"%.1f".format(Locale.US, quake.magnitude)} · ${"%.0f".format(Locale.US, quake.distanceKm)} km dari Merapi · ${quake.place}"
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Gempa baru dalam radius pantauan")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText("${quake.source}: $text. Informasi katalog, bukan pembacaan getaran mentah atau peringatan resmi."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        val id = (quake.id.hashCode() and 0x7fffffff).coerceAtLeast(1)
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(id, notification)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Layanan pemantauan", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Notifikasi permanen saat pemantauan latar belakang aktif"
            })
            manager.createNotificationChannel(NotificationChannel(ALERT_CHANNEL_ID, "Deteksi katalog gempa", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Pemberitahuan kejadian baru dalam radius pantauan Merapi"
            })
        }
    }

    private fun stopMonitoring() {
        scheduler?.shutdownNow()
        scheduler = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_RUNNING, false).apply()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Layanan foreground tetap berjalan saat task UI dihapus dari recent apps.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scheduler?.shutdownNow()
        scheduler = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private data class Quake(
        val id: String,
        val source: String,
        val magnitude: Double,
        val place: String,
        val distanceKm: Double,
        val timeMs: Long,
        val depthKm: Double?
    )
}
