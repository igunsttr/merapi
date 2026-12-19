package id.merapi.watch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences(MonitoringService.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(MonitoringService.KEY_RUNNING, false)) return
        val serviceIntent = Intent(context, MonitoringService::class.java).apply {
            action = MonitoringService.ACTION_START
            putExtra(MonitoringService.EXTRA_RADIUS_KM, prefs.getInt("radius_km", 150))
            putExtra(MonitoringService.EXTRA_MIN_MAGNITUDE, prefs.getFloat("min_magnitude", 2.0f).toDouble())
            putExtra(MonitoringService.EXTRA_INTERVAL_MINUTES, prefs.getInt("interval_minutes", 5))
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ContextCompat.startForegroundService(context, serviceIntent)
            else context.startService(serviceIntent)
        } catch (_: Exception) {
            // Android dapat menolak auto-start pada kondisi tertentu; pengguna dapat mengaktifkan ulang dari aplikasi.
        }
    }
}
