package com.cocuk.takip

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity() {

    // Telegram Bilgileri
    private val telegramBotToken = "8821462056:AAFmoOg10jyn6d2XWx_R8tlCjg9w8swgx4w"
    private val telegramChatId = "1088064239"
    private val telegramCooldownMs = 10L * 60L * 1000L // 10 dakika
    private var lastTelegramSentTime: Long = 0

    private lateinit var dbHelper: DatabaseHelper
    private lateinit var notificationHelper: NotificationHelper
    private var childId: Long = -1
    private var childName: String = ""
    private var childBirthdate: String = ""

    // BLE (Deneyap Kart v2 - Nordic UART Service) Ayarları
    private val targetDeviceName = "CocukTakip_BLE"
    private val serviceUuid: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    private val txCharUuid: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
    private val cccdUuid: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var isScanning = false
    @Volatile
    private var isConnected = false
    private val handler = Handler(Looper.getMainLooper())
    private val bleBuffer = StringBuilder()

    private lateinit var tvChildInfo: TextView
    private lateinit var tvTemp: TextView
    private lateinit var tvPulse: TextView
    private lateinit var tvNormalRange: TextView
    private var tvPosition: TextView? = null
    private var tvBreath: TextView? = null
    private lateinit var etPeriod: EditText
    private lateinit var btnSetPeriod: Button
    private lateinit var btnDisconnect: Button

    private var updatePeriodSeconds = 10
    private var lastSavedTime: Long = 0
    private var activeAlertDialog: AlertDialog? = null

    private var minPulse = 80
    private var maxPulse = 120
    private var minTemp = 36.0f
    private var maxTemp = 37.5f

    private val PERMISSION_REQUEST_CODE = 100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        dbHelper = DatabaseHelper(this)
        notificationHelper = NotificationHelper(this)

        childId = intent.getLongExtra("CHILD_ID", -1)
        childName = intent.getStringExtra("CHILD_NAME") ?: "Çocuk"
        childBirthdate = intent.getStringExtra("CHILD_BIRTHDATE") ?: "01.01.2023"

        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = btManager.adapter

        initViews()
        calculateReferenceRanges()
        checkPermissionsAndConnect()
    }

    private fun initViews() {
        tvChildInfo = findViewById(R.id.tvChildInfo)
        tvTemp = findViewById(R.id.tvTemp)
        tvPulse = findViewById(R.id.tvPulse)
        tvNormalRange = findViewById(R.id.tvNormalRange)
        tvPosition = findViewById(R.id.tvPosition)
        tvBreath = findViewById(R.id.tvBreath)
        etPeriod = findViewById(R.id.etPeriod)
        btnSetPeriod = findViewById(R.id.btnSetPeriod)
        btnDisconnect = findViewById(R.id.btnDisconnect)

        tvChildInfo.text = "Takip Edilen: $childName"
        tvPosition?.text = "Uyku Pozisyonu: Bekleniyor..."
        tvBreath?.text = "Nefes Takibi: Sensör bekleniyor"

        btnSetPeriod.setOnClickListener {
            val pText = etPeriod.text.toString().trim()
            val value = pText.toIntOrNull()
            if (value != null && value > 0) {
                updatePeriodSeconds = value
                Toast.makeText(this, "Ölçüm periyodu $updatePeriodSeconds sn olarak güncellendi", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Lütfen geçerli bir sayı girin.", Toast.LENGTH_SHORT).show()
            }
        }

        btnDisconnect.setOnClickListener {
            notificationHelper.cancelRiskAlert()
            disconnectBluetooth()
            finish()
        }
    }

    private fun calculateReferenceRanges() {
        val ageMonths = calculateAgeInMonths(childBirthdate)
        when {
            ageMonths <= 3 -> {
                minPulse = 100; maxPulse = 160
                tvNormalRange.text = "Normal: 100-160 BPM | 36.5-37.5 °C (0-3 Ay)"
            }
            ageMonths in 4..12 -> {
                minPulse = 100; maxPulse = 150
                tvNormalRange.text = "Normal: 100-150 BPM | 36.5-37.5 °C (3-12 Ay)"
            }
            ageMonths in 13..36 -> {
                minPulse = 90; maxPulse = 140
                tvNormalRange.text = "Normal: 90-140 BPM | 36.5-37.5 °C (1-3 Yaş)"
            }
            ageMonths in 37..60 -> {
                minPulse = 80; maxPulse = 120
                tvNormalRange.text = "Normal: 80-120 BPM | 36.5-37.5 °C (3-5 Yaş)"
            }
            else -> {
                minPulse = 70; maxPulse = 110
                tvNormalRange.text = "Normal: 70-110 BPM | 36.5-37.5 °C (>5 Yaş)"
            }
        }
    }

    private fun calculateAgeInMonths(birthdateStr: String): Int {
        return try {
            val sdf = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
            val birthDate = sdf.parse(birthdateStr) ?: return 12
            val now = Calendar.getInstance()
            val birth = Calendar.getInstance().apply { time = birthDate }
            val diffMonths = (now.get(Calendar.YEAR) - birth.get(Calendar.YEAR)) * 12 +
                    now.get(Calendar.MONTH) - birth.get(Calendar.MONTH)
            if (diffMonths < 0) 0 else diffMonths
        } catch (e: Exception) {
            12
        }
    }

    private fun checkPermissionsAndConnect() {
        val permissionsNeeded = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                permissionsNeeded.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                permissionsNeeded.add(Manifest.permission.BLUETOOTH_SCAN)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                permissionsNeeded.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissionsNeeded.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (permissionsNeeded.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, permissionsNeeded.toTypedArray(), PERMISSION_REQUEST_CODE)
        } else {
            startBleScan()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            startBleScan()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            Toast.makeText(this, "Lütfen Bluetooth'u açın.", Toast.LENGTH_LONG).show()
            return
        }

        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            Toast.makeText(this, "BLE tarayıcı başlatılamadı.", Toast.LENGTH_LONG).show()
            return
        }

        if (isScanning) return
        isScanning = true
        Toast.makeText(this, "Deneyap Kart (BLE) aranıyor...", Toast.LENGTH_SHORT).show()

        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(serviceUuid))
            .build()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        // 12 saniye içinde bulunamazsa taramayı durdur
        handler.postDelayed({
            if (isScanning && !isConnected) {
                stopBleScan()
                Toast.makeText(this, "Deneyap Kart bulunamadı. Kartın açık olduğundan emin olun.", Toast.LENGTH_LONG).show()
            }
        }, 12000)

        scanner.startScan(listOf(filter), settings, scanCallback)
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScan() {
        if (!isScanning) return
        isScanning = false
        try {
            bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device: BluetoothDevice = result.device
            val name = device.name ?: ""
            if (name.contains(targetDeviceName, ignoreCase = true) ||
                result.scanRecord?.serviceUuids?.contains(ParcelUuid(serviceUuid)) == true
            ) {
                stopBleScan()
                connectToDevice(device)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToDevice(device: BluetoothDevice) {
        runOnUiThread {
            Toast.makeText(this, "Cihaza bağlanılıyor...", Toast.LENGTH_SHORT).show()
        }
        bluetoothGatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(this, false, gattCallback)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                isConnected = true
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Deneyap Kart (BLE) Bağlandı!", Toast.LENGTH_SHORT).show()
                }
                gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                isConnected = false
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "BLE Bağlantısı Kesildi.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                val service = gatt.getService(serviceUuid) ?: return
                val txChar = service.getCharacteristic(txCharUuid) ?: return

                gatt.setCharacteristicNotification(txChar, true)
                val descriptor = txChar.getDescriptor(cccdUuid)
                if (descriptor != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        gatt.writeDescriptor(descriptor)
                    }
                }
            }
        }

        // Android 12 ve altı
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid == txCharUuid) {
                handleIncomingBytes(characteristic.value)
            }
        }

        // Android 13 ve üstü
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid == txCharUuid) {
                handleIncomingBytes(value)
            }
        }
    }

    private fun handleIncomingBytes(bytes: ByteArray?) {
        if (bytes == null || bytes.isEmpty()) return
        val chunk = String(bytes, Charsets.UTF_8)
        synchronized(bleBuffer) {
            bleBuffer.append(chunk)
            var newlineIndex = bleBuffer.indexOf("\n")
            while (newlineIndex != -1) {
                val line = bleBuffer.substring(0, newlineIndex).trim()
                bleBuffer.delete(0, newlineIndex + 1)
                if (line.contains("T:") && line.contains("B:")) {
                    parseAndProcessData(line)
                }
                newlineIndex = bleBuffer.indexOf("\n")
            }
        }
    }

    private fun parseAndProcessData(data: String) {
        try {
            val map = mutableMapOf<String, String>()
            data.split(",").forEach { token ->
                val idx = token.indexOf(":")
                if (idx != -1) {
                    val key = token.substring(0, idx).trim().uppercase(Locale.ROOT)
                    val value = token.substring(idx + 1).trim()
                    map[key] = value
                }
            }

            val tempPart = map["T"]?.toFloatOrNull() ?: return
            val pulsePart = map["B"]?.toIntOrNull() ?: return
            val positionRaw = map["P"]?.uppercase(Locale.ROOT)
            val breathRaw = map["N"]?.uppercase(Locale.ROOT)

            runOnUiThread {
                tvTemp.text = String.format(Locale.getDefault(), "%.1f °C", tempPart)
                tvPulse.text = "$pulsePart BPM"

                // Uyku Pozisyonu (IMU)
                val positionText = when (positionRaw) {
                    "SIRTUSTU" -> "Sırtüstü"
                    "YUZUSTU" -> "Yüzüstü (RİSK!)"
                    "SOL_YAN" -> "Sol Yan"
                    "SAG_YAN" -> "Sağ Yan"
                    "HAREKETLI" -> "Hareketli / Uyanık"
                    else -> "Veri bekleniyor"
                }
                tvPosition?.text = "Uyku Pozisyonu: $positionText"

                // Nefes Takibi (Piezo - opsiyonel, bağlı değilken alarm vermez)
                val breathText = when (breathRaw) {
                    null, "", "YOK" -> "Sensör bekleniyor"
                    "OK", "NORMAL" -> "Düzenli Ritim"
                    "DURDU", "YOK_UYARI" -> "Ritim Algılanmadı!"
                    else -> breathRaw
                }
                tvBreath?.text = "Nefes Takibi: $breathText"

                val vitalRisk = tempPart > maxTemp || tempPart < minTemp || pulsePart > maxPulse || pulsePart < minPulse
                val positionRisk = positionRaw == "YUZUSTU"

                if (vitalRisk || positionRisk) {
                    val reasons = mutableListOf<String>()
                    if (vitalRisk) reasons.add("Riskli değer")
                    if (positionRisk) reasons.add("Yüzüstü uyku pozisyonu")

                    val alertTitle = "⚠️ ${reasons.joinToString(" + ")}! ($childName)"
                    val alertMsg = "Sıcaklık: $tempPart °C\nNabız: $pulsePart BPM\nPozisyon: $positionText\n\nLütfen çocuğu kontrol edin!"

                    showAcknowledgeDialog(alertTitle, alertMsg)
                    if (activeAlertDialog?.isShowing == true) {
                        notificationHelper.sendRiskAlert(alertTitle, alertMsg.replace("\n\n", " "))
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastTelegramSentTime >= telegramCooldownMs) {
                        lastTelegramSentTime = now
                        sendTelegramAlert("$alertTitle\n$alertMsg")
                    }
                }

                val currentTime = System.currentTimeMillis()
                if (currentTime - lastSavedTime >= updatePeriodSeconds * 1000L) {
                    dbHelper.addLog(childId, tempPart, pulsePart)
                    lastSavedTime = currentTime
                }
            }
        } catch (e: Exception) {
            // Hatalı veri satırını atla
        }
    }

    private fun showAcknowledgeDialog(title: String, message: String) {
        if (isFinishing || isDestroyed) return
        if (activeAlertDialog?.isShowing == true) {
            activeAlertDialog?.setMessage(message)
            return
        }

        activeAlertDialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton("Uyarıyı Aldım") { dialog, _ ->
                notificationHelper.cancelRiskAlert()
                dialog.dismiss()
                activeAlertDialog = null
            }
            .show()
    }

    private fun sendTelegramAlert(message: String) {
        Thread {
            try {
                val encodedText = URLEncoder.encode(message, "UTF-8")
                val urlString = "https://api.telegram.org/bot$telegramBotToken/sendMessage?chat_id=$telegramChatId&text=$encodedText"
                val url = URL(urlString)
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.responseCode
                conn.disconnect()
            } catch (e: Exception) {
                // İnternet yoksa veya hata olursa uygulama etkilenmeden sessizce devam eder
            }
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun disconnectBluetooth() {
        stopBleScan()
        isConnected = false
        try {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
            bluetoothGatt = null
        } catch (e: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        activeAlertDialog?.dismiss()
        disconnectBluetooth()
    }
}
