package id.merapi.watch

import android.os.Bundle
import com.getcapacitor.BridgeActivity

class MainActivity : BridgeActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        registerPlugin(MonitoringPlugin::class.java)
        super.onCreate(savedInstanceState)
    }
}
