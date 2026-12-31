package com.ahmedmobile.pro

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var usbManager: UsbManager

    companion object {
        private const val ACTION_USB_PERMISSION = "com.ahmedmobile.pro.USB_PERMISSION"
    }

    private val chipMap = mapOf(
        0x0E8D to "MediaTek (MTK) — Smartphone / Keypad",
        0x1782 to "Spreadtrum / Unisoc (SPD) — Keypad / Smartphone",
        0x05C6 to "Qualcomm (EDL 9008 / Diag / ADB)",
        0x04E8 to "Samsung Mobile (Download / MTP / ADB)",
        0x18D1 to "Google / Android (ADB / Fastboot)",
        0x2717 to "Xiaomi (ADB / Fastboot / MTP)",
        0x22D9 to "OPPO / Realme",
        0x12D1 to "Huawei Technologies",
        0x0421 to "Nokia (HMD / Feature Phone)",
        0x1A86 to "CH340 Serial / RDA Interface",
        0x067B to "Prolific USB-to-Serial (Keypad UART)"
    )

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION,
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    notifyWebUsbChanged(intent.action ?: "")
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            databaseEnabled = true
        }
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.loadUrl("file:///android_asset/index.html")

        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(usbReceiver, filter)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(usbReceiver) } catch (_: Exception) {}
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    private fun notifyWebUsbChanged(event: String) {
        runOnUiThread {
            webView.evaluateJavascript("if(window.onAndroidUsbChanged){window.onAndroidUsbChanged('$event');}", null)
        }
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun isNativeApp(): Boolean = true

        @JavascriptInterface
        @Suppress("DEPRECATION")
        fun getAppVersion(): String {
            return try {
                val pInfo = packageManager.getPackageInfo(packageName, 0)
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pInfo.longVersionCode else pInfo.versionCode.toLong()
                JSONObject().apply {
                    put("versionName", pInfo.versionName ?: "1.0.0")
                    put("versionCode", code)
                    put("packageName", packageName)
                }.toString()
            } catch (e: Exception) {
                "{}"
            }
        }

        @JavascriptInterface
        fun shareReport(title: String, body: String) {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, body)
            }
            startActivity(Intent.createChooser(sendIntent, "Share Diagnostic Report"))
        }

        @JavascriptInterface
        fun scanUsbDevices(): String {
            val arr = JSONArray()
            for ((_, device) in usbManager.deviceList) {
                val vidHex = String.format("%04X", device.vendorId)
                val pidHex = String.format("%04X", device.productId)
                val hasPerm = usbManager.hasPermission(device)
                val serialSafe = if (hasPerm) {
                    try { device.serialNumber ?: "N/A" } catch (_: SecurityException) { "Protected" }
                } else {
                    "Permission Needed"
                }
                val obj = JSONObject().apply {
                    put("deviceName", device.deviceName)
                    put("vid", vidHex)
                    put("pid", pidHex)
                    put("manufacturer", device.manufacturerName ?: "Unknown")
                    put("product", device.productName ?: "USB Device")
                    put("chipsetGuess", chipMap[device.vendorId] ?: "Generic USB / OTG Device")
                    put("hasPermission", hasPerm)
                    put("interfaceCount", device.interfaceCount)
                    put("serialNumber", serialSafe)
                }
                arr.put(obj)
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun requestUsbPermission(deviceName: String): Boolean {
            val device = usbManager.deviceList[deviceName] ?: return false
            val intent = Intent(ACTION_USB_PERMISSION).apply { setPackage(packageName) }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getBroadcast(this@MainActivity, 0, intent, flags)
            usbManager.requestPermission(device, pi)
            return true
        }

        @JavascriptInterface
        fun probeUsbDevice(deviceName: String): String {
            val device: UsbDevice = usbManager.deviceList[deviceName]
                ?: return JSONObject().put("ok", false).put("error", "Device disconnected").toString()

            if (!usbManager.hasPermission(device)) {
                return JSONObject().put("ok", false).put("error", "USB permission not granted").toString()
            }

            val conn = usbManager.openDevice(device)
                ?: return JSONObject().put("ok", false).put("error", "Failed to open USB connection").toString()

            return try {
                val interfaces = JSONArray()
                for (i in 0 until device.interfaceCount) {
                    val intf = device.getInterface(i)
                    val modeGuess = when {
                        intf.interfaceClass == UsbConstants.USB_CLASS_COMM ||
                            intf.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA -> "Serial / Modem / MTK-SPD Port"
                        intf.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                            intf.interfaceSubclass == 0x42 && intf.interfaceProtocol == 0x01 -> "Android ADB Interface"
                        intf.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                            intf.interfaceSubclass == 0x42 && intf.interfaceProtocol == 0x03 -> "Android Fastboot Interface"
                        else -> "USB Class 0x${String.format("%02X", intf.interfaceClass)}"
                    }
                    interfaces.put(JSONObject().apply {
                        put("id", intf.id)
                        put("endpoints", intf.endpointCount)
                        put("modeGuess", modeGuess)
                    })
                }
                val serialSafe = try { conn.serial ?: "N/A" } catch (_: Exception) { "N/A" }
                JSONObject().apply {
                    put("ok", true)
                    put("serial", serialSafe)
                    put("product", device.productName ?: "Unknown")
                    put("manufacturer", device.manufacturerName ?: "Unknown")
                    put("chipsetGuess", chipMap[device.vendorId] ?: "Unknown Chipset")
                    put("interfaces", interfaces)
                }.toString()
            } finally {
                conn.close()
            }
        }
    }
}
