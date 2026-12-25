package com.rpp320.barcode

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

/**
 * Handles Bluetooth SPP, USB OTG, and Wi-Fi TCP (:9100) communication with the Rongta RPP320.
 */
class PrinterConnectionManager(private val context: Context) {

    enum class TransportType { NONE, BLUETOOTH, USB, WIFI }

    data class BtPrinterItem(
        val name: String,
        val address: String,
        val isRpp320Match: Boolean,
        val device: BluetoothDevice
    )

    private var transport: TransportType = TransportType.NONE
    private var connectedLabel: String = ""

    // Bluetooth state
    private var btSocket: BluetoothSocket? = null
    private var btOutput: OutputStream? = null

    // USB state
    private var usbConnection: UsbDeviceConnection? = null
    private var usbInterface: UsbInterface? = null
    private var usbOutEndpoint: UsbEndpoint? = null

    // Wi-Fi TCP state
    private var tcpSocket: Socket? = null
    private var tcpOutput: OutputStream? = null

    private val ioLock = Any()

    fun isConnected(): Boolean = synchronized(ioLock) {
        when (transport) {
            TransportType.BLUETOOTH -> btSocket?.isConnected == true && btOutput != null
            TransportType.USB -> usbConnection != null && usbOutEndpoint != null
            TransportType.WIFI -> tcpSocket?.isConnected == true && tcpSocket?.isClosed == false && tcpOutput != null
            TransportType.NONE -> false
        }
    }

    fun getConnectionTitle(): String = synchronized(ioLock) {
        if (isConnected()) connectedLabel else "غير متصل بالطابعة"
    }

    fun getTransportType(): TransportType = synchronized(ioLock) { transport }

    @SuppressLint("MissingPermission")
    fun listPairedPrinters(): List<BtPrinterItem> {
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = btManager?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        val bonded = try {
            adapter.bondedDevices ?: emptySet()
        } catch (_: SecurityException) {
            emptySet()
        }
        return bonded.map { dev ->
            val rawName = try {
                dev.name?.takeIf { it.isNotBlank() } ?: "جهاز بلوتوث"
            } catch (_: SecurityException) {
                "جهاز بلوتوث"
            }
            val upper = rawName.uppercase()
            val isMatch = upper.contains("RPP320") ||
                upper.contains("RPP") ||
                upper.contains("RONGTA") ||
                upper.contains("RP3") ||
                upper.contains("PRINTER")
            BtPrinterItem(
                name = rawName,
                address = dev.address,
                isRpp320Match = isMatch,
                device = dev
            )
        }.sortedWith(compareByDescending<BtPrinterItem> { it.isRpp320Match }.thenBy { it.name })
    }

    @SuppressLint("MissingPermission")
    fun connectBluetooth(address: String): Result<String> = synchronized(ioLock) {
        disconnectInternal()
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
            ?: return Result.failure(IOException("البلوتوث غير متوفر على هذا الجهاز"))
        if (!adapter.isEnabled) {
            return Result.failure(IOException("يرجى تشغيل البلوتوث أولاً"))
        }

        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: Exception) {
            return Result.failure(IOException("عنوان البلوتوث غير صالح: $address"))
        }

        try {
            adapter.cancelDiscovery()
        } catch (_: Exception) {
        }

        val socket = openRfcommWithFallback(device)
            ?: return Result.failure(
                IOException("تعذر الاتصال بطابعة RPP320 — تأكد من تشغيلها واقترانها (الرمز 0000)")
            )

        return try {
            val out = socket.outputStream
            btSocket = socket
            btOutput = out
            transport = TransportType.BLUETOOTH
            val devName = try {
                device.name?.takeIf { it.isNotBlank() } ?: address
            } catch (_: SecurityException) {
                address
            }
            connectedLabel = "$devName (بلوتوث)"
            Result.success(connectedLabel)
        } catch (e: Exception) {
            try {
                socket.close()
            } catch (_: Exception) {
            }
            Result.failure(IOException("فشل فتح قناة الإرسال للطابعة: ${e.message}"))
        }
    }

    @SuppressLint("MissingPermission")
    private fun openRfcommWithFallback(device: BluetoothDevice): BluetoothSocket? {
        // 1. Standard secure SPP socket
        try {
            val s1 = device.createRfcommSocketToServiceRecord(SPP_UUID)
            s1.connect()
            return s1
        } catch (_: Exception) {
        }

        // 2. Insecure SPP socket (widely used by Rongta / mobile thermal BT 4.0 modules)
        try {
            val s2 = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            s2.connect()
            return s2
        } catch (_: Exception) {
        }

        // 3. Direct channel-1 RFCOMM fallback
        return try {
            val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            val s3 = m.invoke(device, 1) as BluetoothSocket
            s3.connect()
            s3
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Finds and connects to a USB printer (such as RPP320 connected via USB OTG).
     * Requests runtime USB permission automatically if not yet granted.
     */
    fun connectUsb(onPermissionResult: (Result<String>) -> Unit) {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
        if (usbManager == null) {
            onPermissionResult(Result.failure(IOException("منفذ USB OTG غير مدعوم على هذا الجهاز")))
            return
        }

        val candidate = findUsbPrinterDevice(usbManager)
        if (candidate == null) {
            onPermissionResult(
                Result.failure(IOException("لم يتم العثور على طابعة USB متصلة عبر كابل OTG"))
            )
            return
        }

        if (usbManager.hasPermission(candidate)) {
            onPermissionResult(openUsbDevice(usbManager, candidate))
            return
        }

        val action = "${context.packageName}.USB_PERMISSION"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == action) {
                    try {
                        context.unregisterReceiver(this)
                    } catch (_: Exception) {
                    }
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted && usbManager.hasPermission(candidate)) {
                        onPermissionResult(openUsbDevice(usbManager, candidate))
                    } else {
                        onPermissionResult(
                            Result.failure(IOException("لم يتم منح صلاحية الوصول لطابعة USB"))
                        )
                    }
                }
            }
        }

        val filter = IntentFilter(action)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }

        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName), flags)
        usbManager.requestPermission(candidate, pi)
    }

    private fun findUsbPrinterDevice(usbManager: UsbManager): UsbDevice? {
        val devices = usbManager.deviceList.values
        // Prefer explicit USB Printer class (7) first, then any device with a Bulk OUT endpoint
        return devices.firstOrNull { dev ->
            (0 until dev.interfaceCount).any { idx ->
                dev.getInterface(idx).interfaceClass == UsbConstants.USB_CLASS_PRINTER
            }
        } ?: devices.firstOrNull { dev ->
            findBulkOut(dev) != null
        }
    }

    private fun findBulkOut(device: UsbDevice): Pair<UsbInterface, UsbEndpoint>? {
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                    ep.direction == UsbConstants.USB_DIR_OUT
                ) {
                    return intf to ep
                }
            }
        }
        return null
    }

    private fun openUsbDevice(usbManager: UsbManager, device: UsbDevice): Result<String> =
        synchronized(ioLock) {
            disconnectInternal()
            val pair = findBulkOut(device)
                ?: return Result.failure(IOException("لم يتم العثور على منفذ إرسال بيانات في طابعة USB"))
            val conn = usbManager.openDevice(device)
                ?: return Result.failure(IOException("تعذر فتح اتصال USB مع الطابعة"))
            if (!conn.claimInterface(pair.first, true)) {
                conn.close()
                return Result.failure(IOException("تعذر حجز واجهة الطباعة عبر USB"))
            }
            usbConnection = conn
            usbInterface = pair.first
            usbOutEndpoint = pair.second
            transport = TransportType.USB
            val prodName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                device.productName?.takeIf { it.isNotBlank() } ?: "RPP320 USB"
            } else {
                "RPP320 USB"
            }
            connectedLabel = "$prodName (USB)"
            return Result.success(connectedLabel)
        }

    fun connectWifi(host: String, port: Int = 9100): Result<String> = synchronized(ioLock) {
        disconnectInternal()
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) {
            return Result.failure(IOException("يرجى إدخال عنوان IP للطابعة"))
        }
        return try {
            val sock = Socket()
            sock.connect(InetSocketAddress(cleanHost, port), 4000)
            sock.soTimeout = 6000
            tcpSocket = sock
            tcpOutput = sock.getOutputStream()
            transport = TransportType.WIFI
            connectedLabel = "$cleanHost:$port (Wi-Fi)"
            Result.success(connectedLabel)
        } catch (e: Exception) {
            Result.failure(IOException("تعذر الاتصال عبر الشبكة ($cleanHost:$port): ${e.message}"))
        }
    }

    /**
     * Writes raw command bytes safely in chunks to avoid overflowing Bluetooth/USB buffers.
     */
    @Throws(IOException::class)
    fun writeBytes(data: ByteArray) = synchronized(ioLock) {
        if (!isConnected()) {
            throw IOException("الطابعة غير متصلة")
        }
        try {
            when (transport) {
                TransportType.BLUETOOTH -> {
                    val out = btOutput ?: throw IOException("انقطع اتصال البلوتوث")
                    var offset = 0
                    val chunkSize = 512
                    while (offset < data.size) {
                        val len = minOf(chunkSize, data.size - offset)
                        out.write(data, offset, len)
                        offset += len
                        if (offset < data.size) {
                            out.flush()
                            Thread.sleep(12)
                        }
                    }
                    out.flush()
                }
                TransportType.USB -> {
                    val conn = usbConnection ?: throw IOException("انقطع اتصال USB")
                    val ep = usbOutEndpoint ?: throw IOException("منفذ USB غير جاهز")
                    var offset = 0
                    val chunkSize = 1024
                    while (offset < data.size) {
                        val len = minOf(chunkSize, data.size - offset)
                        val slice = if (offset == 0 && len == data.size) {
                            data
                        } else {
                            data.copyOfRange(offset, offset + len)
                        }
                        val transferred = conn.bulkTransfer(ep, slice, slice.size, 4000)
                        if (transferred < 0) {
                            throw IOException("فشل إرسال البيانات عبر USB")
                        }
                        offset += len
                    }
                }
                TransportType.WIFI -> {
                    val out = tcpOutput ?: throw IOException("انقطع اتصال الشبكة")
                    out.write(data)
                    out.flush()
                }
                TransportType.NONE -> throw IOException("الطابعة غير متصلة")
            }
        } catch (e: Exception) {
            disconnectInternal()
            throw IOException(e.message ?: "انقطع الاتصال بالطابعة أثناء الإرسال", e)
        }
    }

    fun disconnect() = synchronized(ioLock) {
        disconnectInternal()
    }

    private fun disconnectInternal() {
        try {
            btOutput?.close()
        } catch (_: Exception) {
        }
        try {
            btSocket?.close()
        } catch (_: Exception) {
        }
        btOutput = null
        btSocket = null

        try {
            usbInterface?.let { usbConnection?.releaseInterface(it) }
        } catch (_: Exception) {
        }
        try {
            usbConnection?.close()
        } catch (_: Exception) {
        }
        usbOutEndpoint = null
        usbInterface = null
        usbConnection = null

        try {
            tcpOutput?.close()
        } catch (_: Exception) {
        }
        try {
            tcpSocket?.close()
        } catch (_: Exception) {
        }
        tcpOutput = null
        tcpSocket = null

        transport = TransportType.NONE
        connectedLabel = ""
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
