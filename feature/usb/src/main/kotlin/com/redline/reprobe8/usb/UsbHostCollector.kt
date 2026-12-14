package com.redline.reprobe8.usb

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager

/**
 * Read-only mapper from Android USB host descriptors to the pure snapshot
 * models. It never opens a device, claims an interface, or sends a transfer.
 */
class UsbHostCollector(private val context: Context) {

    fun collect(): UsbHostSnapshot {
        val hostSupported = context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
        val devices = manager?.deviceList
            ?.values
            ?.map { device -> mapDevice(manager, device) }
            ?.sortedBy { it.deviceId }
            ?: emptyList()
        return UsbHostSnapshot(
            hostSupported = hostSupported,
            devices = devices,
            collectedAtEpochMs = System.currentTimeMillis(),
        )
    }

    private fun mapDevice(manager: UsbManager, device: UsbDevice): UsbDeviceDescriptor {
        val vendorId = device.vendorId
        val productId = device.productId
        val permissionsGranted = runCatching { manager.hasPermission(device) }.getOrDefault(false)
        val manufacturerName = runCatching { device.manufacturerName }.getOrNull()
        val productName = runCatching { device.productName }.getOrNull()
            ?: UsbIds.productName(vendorId, productId)
        val configurations = buildList {
            val configurationCount = runCatching { device.configurationCount }.getOrDefault(0)
            for (index in 0 until configurationCount) {
                val configuration = runCatching { device.getConfiguration(index) }.getOrNull() ?: continue
                add(mapConfiguration(configuration))
            }
        }
        return UsbDeviceDescriptor(
            deviceId = device.deviceId,
            vendorId = vendorId,
            productId = productId,
            vendorName = UsbIds.vendorName(vendorId),
            productName = productName,
            manufacturerName = manufacturerName,
            serialNumber = runCatching { device.serialNumber }.getOrNull(),
            version = runCatching { device.version }.getOrNull(),
            deviceClassName = UsbIds.className(device.deviceClass),
            permissionsGranted = permissionsGranted,
            configurations = configurations,
        )
    }

    private fun mapConfiguration(configuration: UsbConfiguration): UsbConfigurationDescriptor {
        val interfaces = buildList {
            val interfaceCount = runCatching { configuration.interfaceCount }.getOrDefault(0)
            for (index in 0 until interfaceCount) {
                val usbInterface = runCatching { configuration.getInterface(index) }.getOrNull() ?: continue
                add(mapInterface(usbInterface))
            }
        }
        return UsbConfigurationDescriptor(
            id = configuration.id,
            interfaces = interfaces,
        )
    }

    private fun mapInterface(usbInterface: UsbInterface): UsbInterfaceDescriptor {
        val endpoints = buildList {
            val endpointCount = runCatching { usbInterface.endpointCount }.getOrDefault(0)
            for (index in 0 until endpointCount) {
                val endpoint = runCatching { usbInterface.getEndpoint(index) }.getOrNull() ?: continue
                add(mapEndpoint(endpoint))
            }
        }
        return UsbInterfaceDescriptor(
            id = usbInterface.id,
            alternateSetting = usbInterface.alternateSetting,
            classCode = usbInterface.interfaceClass,
            subClass = usbInterface.interfaceSubclass,
            protocol = usbInterface.interfaceProtocol,
            className = UsbIds.className(usbInterface.interfaceClass),
            endpoints = endpoints,
        )
    }

    private fun mapEndpoint(endpoint: UsbEndpoint): UsbEndpointDescriptor = UsbEndpointDescriptor(
        address = endpoint.address,
        direction = UsbIds.endpointDirection(endpoint.address),
        type = UsbIds.endpointType(endpoint.attributes),
        maxPacketSize = endpoint.maxPacketSize,
        interval = endpoint.interval,
    )
}
