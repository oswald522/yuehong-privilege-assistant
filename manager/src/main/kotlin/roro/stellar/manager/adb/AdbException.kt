package roro.stellar.manager.adb

open class AdbException : Exception {

    constructor(cause: Throwable) : super(cause)
    constructor()
}

class AdbInvalidPairingCodeException : AdbException()

class AdbKeyException(cause: Throwable) : AdbException(cause)

/** 已连上 adbd，但在等待设备端「允许调试」确认时超时（常见于 Android 10 的 adb tcpip 通道）。 */
class AdbAuthTimeoutException(cause: Throwable) : AdbException(cause)

