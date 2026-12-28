package roro.stellar.manager.util

import android.os.SystemProperties
import java.io.File
import java.net.NetworkInterface

object EnvironmentUtils {

    fun getWifiIpAddress(): String? =
        NetworkInterface.getNetworkInterfaces()?.asSequence()
            ?.filter { it.name.startsWith("wlan") && it.isUp && !it.isLoopback }
            ?.flatMap { it.inetAddresses.asSequence() }
            ?.firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address }
            ?.hostAddress

    fun isRooted(): Boolean =
        System.getenv("PATH")?.split(File.pathSeparatorChar)?.any { File("$it/su").exists() } == true

    /**
     * adbd 当前上报的 TCP 端口（Android 10 的 adb tcpip 会写入这里）。
     * 属性在部分系统上可能不可读，读取失败时返回 -1。
     */
    fun getAdbTcpPort(): Int = runCatching {
        SystemProperties.getInt("service.adb.tcp.port", -1)
            .takeIf { it != -1 }
            ?: SystemProperties.getInt("persist.adb.tcp.port", -1)
    }.getOrDefault(-1)
}
