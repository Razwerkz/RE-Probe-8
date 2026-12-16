package com.redline.reprobe8.plugin

/**
 * Permissions declared in the Android 17 manifest. Kept in the contract module
 * so Self-Diagnosis can audit every declared grant state and the app shell's plugin
 * registry shares the same names.
 */
object DeclaredPermissions {
    const val INTERNET = "android.permission.INTERNET"
    const val USE_LOOPBACK_INTERFACE = "android.permission.USE_LOOPBACK_INTERFACE"
    const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    const val ACCESS_NETWORK_STATE = "android.permission.ACCESS_NETWORK_STATE"
    const val ACCESS_WIFI_STATE = "android.permission.ACCESS_WIFI_STATE"
    const val BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
    const val BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
    const val ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val CAMERA = "android.permission.CAMERA"
    const val ACCESS_HID = "android.permission.ACCESS_HID"

    val ALL: List<String> = listOf(
        INTERNET,
        USE_LOOPBACK_INTERFACE,
        ACCESS_LOCAL_NETWORK,
        ACCESS_NETWORK_STATE,
        ACCESS_WIFI_STATE,
        BLUETOOTH_SCAN,
        BLUETOOTH_CONNECT,
        ACCESS_FINE_LOCATION,
        CAMERA,
        ACCESS_HID,
    )
}
