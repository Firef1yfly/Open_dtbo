package top.yukonga.miuix.demo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.demo.device.DeviceInfo
import top.yukonga.miuix.demo.device.DeviceInfoCollector

/** App-wide singleton holding device info, collected once per app process. */
object AppState {
    var deviceInfo: DeviceInfo? = null
        private set

    suspend fun ensureDeviceInfo(appVersion: String): DeviceInfo {
        deviceInfo?.let { return it }
        val fresh = withContext(Dispatchers.IO) { DeviceInfoCollector.collect(appVersion) }
        deviceInfo = fresh
        return fresh
    }
}
