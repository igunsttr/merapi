package id.merapi.watch

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin

@CapacitorPlugin(name = "Monitoring")
class MonitoringPlugin : Plugin() {

    @PluginMethod
    fun requestNotifications(call: PluginCall) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7301)
        }
        call.resolve()
    }

    @PluginMethod
    fun start(call: PluginCall) {
        val radiusKm = (call.getInt("radiusKm") ?: 150).coerceIn(10, 500)
        val minMagnitude = (call.getDouble("minMagnitude") ?: 2.0).coerceIn(0.0, 9.9)
        val intervalMinutes = (call.getInt("intervalMinutes") ?: 5).coerceIn(2, 30)

        val intent = Intent(context, MonitoringService::class.java).apply {
            action = MonitoringService.ACTION_START
            putExtra(MonitoringService.EXTRA_RADIUS_KM, radiusKm)
            putExtra(MonitoringService.EXTRA_MIN_MAGNITUDE, minMagnitude)
            putExtra(MonitoringService.EXTRA_INTERVAL_MINUTES, intervalMinutes)
        }
        try {
            ContextCompat.startForegroundService(context, intent)
            call.resolve(JSObject().put("started", true))
        } catch (error: Exception) {
            call.reject("Tidak dapat memulai layanan pemantauan: ${error.message}", error)
        }
    }

    @PluginMethod
    fun stop(call: PluginCall) {
        val intent = Intent(context, MonitoringService::class.java).apply {
            action = MonitoringService.ACTION_STOP
        }
        context.startService(intent)
        call.resolve(JSObject().put("stopped", true))
    }

    @PluginMethod
    fun getStatus(call: PluginCall) {
        val running = context.getSharedPreferences(MonitoringService.PREFS, 0)
            .getBoolean(MonitoringService.KEY_RUNNING, false)
        call.resolve(JSObject().put("running", running))
    }
}
