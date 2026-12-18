package com.cocuk.takip

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.InputStream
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

    private var btSocket: BluetoothSocket? = null
    @Volatile
    private var isConnected = false
    private val uuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private lateinit var tvChildInfo: TextView
    private lateinit var tvTemp: TextView
    private lateinit var tvPulse: TextView
    private lateinit var tvNormalRange: TextView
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
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissionsNeeded.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (permissionsNeeded.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, permissionsNeeded.toTypedArray(), PERMISSION_REQUEST_CODE)
        } else {
            connectBluetooth()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            connectBluetooth()
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectBluetooth() {
        Thread {
            try {
                val adapter = BluetoothAdapter.getDefaultAdapter()
                if (adapter == null || !adapter.isEnabled) {
                    runOnUiThread {
                        Toast.makeText(this, "Lütfen Bluetooth'u açın.", Toast.LENGTH_LONG).show()
                    }
                    return@Thread
                }

                val pairedDevices: Set<BluetoothDevice>? = adapter.bondedDevices
                val hc05Device = pairedDevices?.firstOrNull {
                    it.name != null && it.name.contains("HC-05", ignoreCase = true)
                }

                if (hc05Device == null) {
                    runOnUiThread {
                        Toast.makeText(this, "Eşleşmiş HC-05 bulunamadı. Önce telefon ayarlarından HC-05'i eşleştirin.", Toast.LENGTH_LONG).show()
                    }
                    return@Thread
                }

                btSocket = hc05Device.createRfcommSocketToServiceRecord(uuid)
                btSocket?.connect()
                isConnected = true
                runOnUiThread {
                    Toast.makeText(this, "HC-05 Bağlandı!", Toast.LENGTH_SHORT).show()
                }
                listenData()
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "HC-05 Bağlantı Hatası: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun listenData() {
        val buffer = ByteArray(1024)
        val sb = StringBuilder()
        val inputStream: InputStream? = btSocket?.inputStream

        Thread {
            while (isConnected) {
                try {
                    val bytes = inputStream?.read(buffer) ?: 0
                    if (bytes > 0) {
                        sb.append(String(buffer, 0, bytes))
                        var newlineIndex = sb.indexOf("\n")
                        while (newlineIndex != -1) {
                            val line = sb.substring(0, newlineIndex).trim()
                            sb.delete(0, newlineIndex + 1)
                            if (line.contains("T:") && line.contains("B:")) {
                                parseAndProcessData(line)
                            }
                            newlineIndex = sb.indexOf("\n")
                        }
                    }
                } catch (e: Exception) {
                    isConnected = false
                    break
                }
            }
        }.start()
    }

    private fun parseAndProcessData(data: String) {
        try {
            val parts = data.split(",")
            val tempPart = parts[0].substringAfter("T:").trim().toFloat()
            val pulsePart = parts[1].substringAfter("B:").trim().toInt()

            runOnUiThread {
                tvTemp.text = String.format(Locale.getDefault(), "%.1f °C", tempPart)
                tvPulse.text = "$pulsePart BPM"

                if (tempPart > maxTemp || tempPart < minTemp || pulsePart > maxPulse || pulsePart < minPulse) {
                    val alertTitle = "⚠️ Riskli Değer Algılandı! ($childName)"
                    val alertMsg = "Sıcaklık: $tempPart °C\nNabız: $pulsePart BPM\n\nLütfen çocuğu kontrol edin!"

                    // Onaylanana kadar ekrandan/bildirimden gitmeyen uyarı
                    showAcknowledgeDialog(alertTitle, alertMsg)
                    if (activeAlertDialog?.isShowing == true) {
                        notificationHelper.sendRiskAlert(alertTitle, alertMsg.replace("\n\n", " "))
                    }

                    // 10 dakikada en fazla 1 kez Telegram mesajı gönder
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

    private fun disconnectBluetooth() {
        isConnected = false
        try {
            btSocket?.close()
        } catch (e: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        activeAlertDialog?.dismiss()
        disconnectBluetooth()
    }
}
