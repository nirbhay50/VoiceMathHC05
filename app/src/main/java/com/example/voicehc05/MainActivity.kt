package com.example.voicehc05

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.*
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.speech.*
import android.view.Gravity
import android.widget.*
import org.json.*
import java.io.OutputStream
import java.net.*
import java.util.*

class MainActivity : Activity() {
    private val GEMINI_API_KEY = "YOUR_GEMINI_API_KEY"
    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothSocket: BluetoothSocket? = null
    private var outputStream: OutputStream? = null
    private var pairedDevicesList: List<BluetoothDevice> = emptyList()
    private lateinit var deviceSpinner: Spinner
    private lateinit var statusText: TextView
    private lateinit var speechRecognizer: SpeechRecognizer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val title = TextView(this).apply { text = "Voice Math/Physics Solver"; textSize = 22f; setPadding(0, 0, 0, 32) }
        deviceSpinner = Spinner(this)
        val refreshBtn = Button(this).apply { text = "Refresh Paired Devices"; setOnClickListener { loadPairedDevices() } }
        val connectBtn = Button(this).apply { text = "Connect to HC-05"; setOnClickListener { connectSelectedDevice() } }
        val startBtn = Button(this).apply {
            text = "START (Speak Question)"; textSize = 18f
            setBackgroundColor(Color.parseColor("#1976D2")); setTextColor(Color.WHITE)
            setPadding(32, 32, 32, 32); setOnClickListener { startListening() }
        }
        statusText = TextView(this).apply {
            text = "1. Pair HC-05 in Phone Settings\n2. Select HC-05 & Tap Connect\n3. Tap START and speak"
            textSize = 16f; setPadding(0, 40, 0, 0)
        }
        root.addView(title); root.addView(deviceSpinner); root.addView(refreshBtn)
        root.addView(connectBtn); root.addView(startBtn); root.addView(statusText)
        setContentView(root)

        bluetoothAdapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
        requestAppPermissions()
        setupSpeechRecognizer()
    }

    private fun requestAppPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT); perms.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 101) else loadPairedDevices()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults); loadPairedDevices()
    }

    @SuppressLint("MissingPermission")
    private fun loadPairedDevices() {
        val bonded = bluetoothAdapter?.bondedDevices?.toList() ?: emptyList()
        pairedDevicesList = bonded
        val names = if (bonded.isEmpty()) listOf("No paired devices found") else bonded.map { "${it.name} (${it.address})" }
        deviceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
    }

    @SuppressLint("MissingPermission")
    private fun connectSelectedDevice() {
        val index = deviceSpinner.selectedItemPosition
        if (pairedDevicesList.isEmpty() || index !in pairedDevicesList.indices) {
            statusText.text = "Please pair HC-05 in Android Bluetooth Settings first."; return
        }
        val device = pairedDevicesList[index]
        statusText.text = "Connecting to ${device.name}..."
        Thread {
            try {
                bluetoothSocket?.close()
                val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                bluetoothAdapter?.cancelDiscovery()
                socket.connect()
                bluetoothSocket = socket; outputStream = socket.outputStream
                runOnUiThread { statusText.text = "Connected to ${device.name}!" }
            } catch (e: Exception) {
                runOnUiThread { statusText.text = "Connection failed: ${e.message}" }
            }
        }.start()
    }

    private fun setupSpeechRecognizer() {
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { statusText.text = "Listening... Speak your question now." }
            override fun onResults(results: Bundle?) {
                val question = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                statusText.text = "Q: $question\nSolving..."
                solveAndSend(question)
            }
            override fun onError(error: Int) { statusText.text = "Voice error ($error). Tap START to try again." }
            override fun onBeginningOfSpeech() {}; override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}; override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}; override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    private fun startListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
        }
        speechRecognizer.startListening(intent)
    }

    private fun solveAndSend(question: String) {
        Thread {
            try {
                val answer = askGeminiForNumber(question)
                var btStatus = "Sent to LCD!"
                try {
                    if (outputStream != null) {
                        outputStream?.write((answer + "\n").toByteArray(Charsets.UTF_8))
                        outputStream?.flush()
                    } else btStatus = "Not connected to HC-05"
                } catch (btErr: Exception) { btStatus = "BT Send Error: ${btErr.message}" }
                runOnUiThread { statusText.text = "Q: $question\nAns: $answer\n($btStatus)" }
            } catch (e: Exception) { runOnUiThread { statusText.text = "AI Error: ${e.message}" } }
        }.start()
    }

    private fun askGeminiForNumber(question: String): String {
        val url = URL("https://googleapis.com")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", GEMINI_API_KEY)
            doOutput = true
        }
        val prompt = "Solve this math or physics question. Output ONLY the final numerical value " +
                "(with short unit if applicable), maximum 16 characters, plain ASCII text only, " +
                "no words, no explanation, no symbols like sqrt or pi. Example: 42 or 9.8 m/s2. " +
                "Question: $question"
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().apply { put("text", prompt) }))
            }))
        }
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val responseText = conn.inputStream.bufferedReader().use { it.readText() }
        return JSONObject(responseText).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
            .getString("text").trim()
    }

    override fun onDestroy() { super.onDestroy(); speechRecognizer.destroy(); bluetoothSocket?.close() }
}
