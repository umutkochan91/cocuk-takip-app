package com.cocuk.takip

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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

    // BLE Ayarları (Deneyap Kart v2 ile birebir aynı UUID'ler)
    private val targetDeviceName = "CocukTakip"
    private val serviceUuid: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    private val txCharUuid: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
    private val cccdUuid: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bleScanner: BluetoothLeScanner? = null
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
    private lateinit var etPeriod: EditText
    private lateinit var btnSetPeriod: Button
    private lateinit var btnDisconnect: Button

    private var baseRangeText = ""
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

        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = btManager.adapter

        childId = intent.getLongExtra("CHILD_ID", -1)
        childName = intent.getStringExtra("CHILD_NAME") ?: "Çocuk"
        childBirthdate = intent.getStringExtra("CHILD_BIRTHDATE") ?: "01.01.2023"

        initViews()
        calculateReferenceRanges()
        checkPermissionsAndConnect()
    }

    private fun initViews() {
        tvChildInfo = findViewById(R.id.tvChildInfo)
        tvTemp = findViewById(R.id.tvTemp)
        tvPulse = findViewById(R.id.tvPulse)
        tvNormalRange = findViewById(R.id.tvNormalRange)
        etPeriod = findViewById(R.id.etPeriod)
        btnSetPeriod = findViewById(R.id.btnSetPeriod)
        btnDisconnect = findViewById(R.id.btnDisconnect)

        tvChildInfo.text = "Takip Edilen: $childName"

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
        baseRangeText = when {
            ageMonths <= 3 -> {
                minPulse = 100; maxPulse = 160
                "Normal: 100-160 BPM | 36.5-37.5 °C (0-3 Ay)"
            }
            ageMonths in 4..12 -> {
                minPulse = 100; maxPulse = 150
                "Normal: 100-150 BPM | 36.5-37.5 °C (3-12 Ay)"
            }
            ageMonths in 13..36 -> {
                minPulse = 90; maxPulse = 140
                "Normal: 90-140 BPM | 36.5-37.5 °C (1-3 Yaş)"
            }
            ageMonths in 37..60 -> {
                minPulse = 80; maxPulse = 120
                "Normal: 80-120 BPM | 36.5-37.5 °C (3-5 Yaş)"
            }
            else -> {
                minPulse = 70; maxPulse = 110
                "Normal: 70-110 BPM | 36.5-37.5 °C (>5 Yaş)"
            }
        }
        tvNormalRange.text = baseRangeText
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

        bleScanner = adapter.bluetoothLeScanner
        if (bleScanner == null) {
            Toast.makeText(this, "Bu cihaz BLE taramayı desteklemiyor.", Toast.LENGTH_LONG).show()
            return
        }

        if (isScanning) return
        isScanning = true
        Toast.makeText(this, "$targetDeviceName (BLE) aranıyor...", Toast.LENGTH_SHORT).show()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        bleScanner?.startScan(null, settings, scanCallback)

        // 15 saniye içinde bulunamazsa taramayı durdur
        handler.postDelayed({
            if (isScanning && !isConnected) {
                stopBleScan()
                Toast.makeText(this, "$targetDeviceName bulunamadı. Kartın açık olduğundan emin olun.", Toast.LENGTH_LONG).show()
            }
        }, 15000)
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScan() {
        if (!isScanning) return
        isScanning = false
        try {
            bleScanner?.stopScan(scanCallback)
        } catch (_: Exception) {}
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val device = result?.device ?: return
            val name = result.scanRecord?.deviceName ?: device.name ?: return
            if (name.equals(targetDeviceName, ignoreCase = true) && !isConnected) {
                stopBleScan()
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "$targetDeviceName bulundu, bağlanılıyor...", Toast.LENGTH_SHORT).show()
                }
                bluetoothGatt = device.connectGatt(this@MainActivity, false, gattCallback)
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                isConnected = true
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "BLE Bağlandı ($targetDeviceName)!", Toast.LENGTH_SHORT).show()
                }
                // 20 byte sınırını aşmak için önce MTU talep et
                gatt.requestMtu(128)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                isConnected = false
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "BLE bağlantısı koptu.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            super.onMtuChanged(gatt, mtu, status)
            gatt.discoverServices()
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) return
            val service = gatt.getService(serviceUuid) ?: return
            val txChar
