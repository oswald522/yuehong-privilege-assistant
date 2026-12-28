package roro.stellar.manager.adb

import android.content.Context
import android.provider.Settings
import android.util.Log
import roro.stellar.Stellar
import roro.stellar.manager.AppConstants
import roro.stellar.manager.StellarSettings
import roro.stellar.manager.compat.BuildUtils.atLeast30
import roro.stellar.manager.util.EnvironmentUtils
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Android 10（API 29）没有系统「无线调试」开关，也没有 mDNS 服务发现与 TLS 配对通道：
 * adbd 只能借助电脑执行一次 `adb tcpip <port>` 切换到明文 TCP 模式，之后本机即可
 * 直连 127.0.0.1:<port> 获得 shell 权限。
 *
 * 这里集中处理该兼容通道的端口发现、就绪判断与持久化设置，避免各处分别读取
 * `adb_wifi_enabled`（该设置项在 Android 10 上并不存在）。
 */
object AdbLegacyTransport {

    private const val TAG = AppConstants.TAG

    const val DEFAULT_TCPIP_PORT = 5555
    private const val PROBE_TIMEOUT_MS = 800
    private const val READY_PROBE_TIMEOUT_MS = 250

    /** Android 10 及更低版本使用 `adb tcpip` 通道；Android 11+ 使用系统无线调试。 */
    val isLegacy: Boolean
        get() = !atLeast30

    fun isUsbDebuggingEnabled(context: Context): Boolean = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
    }.getOrDefault(false)

    /** 用户在引导页填写的端口，默认 5555。 */
    fun configuredPort(): Int = StellarSettings.getPreferences()
        .getString(StellarSettings.LEGACY_TCPIP_PORT, null)
        ?.toIntOrNull()
        ?.takeIf { it in 1..65535 }
        ?: DEFAULT_TCPIP_PORT

    fun setConfiguredPort(port: Int) {
        if (port !in 1..65535) return
        StellarSettings.getPreferences().edit()
            .putString(StellarSettings.LEGACY_TCPIP_PORT, port.toString())
            .apply()
    }

    /** 是否把端口写入 `persist.adb.tcp.port`，让无线 ADB 在重启后依然可用。 */
    fun isPersistPortEnabled(): Boolean = StellarSettings.getPreferences()
        .getBoolean(StellarSettings.LEGACY_PERSIST_TCP_PORT, true)

    fun setPersistPortEnabled(enabled: Boolean) {
        StellarSettings.getPreferences().edit()
            .putBoolean(StellarSettings.LEGACY_PERSIST_TCP_PORT, enabled)
            .apply()
    }

    /** 端口是否真的在监听（明文 adb，Android 10 不做 TLS 握手）。 */
    fun isPortOpen(host: String, port: Int, timeoutMs: Int = PROBE_TIMEOUT_MS): Boolean {
        if (port !in 1..65535) return false
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    /** 依次尝试：adbd 已上报的端口 → 用户配置端口 → 5555 → 旧的随机端口设置。 */
    fun candidatePorts(): List<Int> {
        val ports = LinkedHashSet<Int>()
        val reported = EnvironmentUtils.getAdbTcpPort()
        if (reported in 1..65535) ports += reported
        ports += configuredPort()
        ports += DEFAULT_TCPIP_PORT
        StellarSettings.getPreferences()
            .getString(StellarSettings.TCPIP_PORT, "")
            ?.toIntOrNull()
            ?.takeIf { it in 1..65535 }
            ?.let { ports.add(it) }
        return ports.toList()
    }

    fun findListeningPort(host: String = "127.0.0.1"): Int? =
        candidatePorts().firstOrNull { port ->
            isPortOpen(host, port).also {
                if (it) Log.i(TAG, "发现可用的 ADB TCP 端口: $port")
            }
        }

    /**
     * 依次在本机回环地址与 WiFi 地址上寻找监听中的端口。
     * 少数 ROM 只把 adbd 绑定在 wlan 接口上，因此需要回退到 WiFi 地址。
     */
    fun findListeningEndpoint(): Pair<String, Int>? {
        val hosts = LinkedHashSet<String>().apply {
            add("127.0.0.1")
            runCatching { EnvironmentUtils.getWifiIpAddress() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { add(it) }
        }
        for (target in hosts) {
            val port = findListeningPort(target)
            if (port != null) return target to port
        }
        return null
    }

    /**
     * 无线（ADB）提权通道是否已就绪。
     *
     * - Android 11+：读取系统无线调试开关。
     * - Android 10：读取 adbd 上报的 TCP 端口、探测已配置端口，或检查 Stellar 服务是否已经运行。
     */
    fun isChannelReady(context: Context): Boolean {
        if (!isLegacy) {
            return runCatching {
                Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
            }.getOrDefault(false)
        }

        if (EnvironmentUtils.getAdbTcpPort() > 0) return true
        // 服务已在运行时无需探测端口，避免主线程上的 socket 等待。
        if (runCatching { Stellar.pingBinder() }.getOrDefault(false)) return true
        return isPortOpen("127.0.0.1", configuredPort(), READY_PROBE_TIMEOUT_MS)
    }

    /** 在 adb shell 中写入持久端口并回读，用于确认是否生效。 */
    fun persistTcpipPortCommand(port: Int): String =
        "setprop persist.adb.tcp.port $port; getprop persist.adb.tcp.port"
}
