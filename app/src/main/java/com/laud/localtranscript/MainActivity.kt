package com.laud.localtranscript

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.laud.localtranscript.audio.MonoPcmInputStream
import com.laud.localtranscript.audio.PcmSource
import com.laud.localtranscript.dictation.SharedResource
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechStreamService

class MainActivity : AppCompatActivity() {

    private var model: Model? = null
    private var modelLease: SharedResource.Lease? = null
    private var speechService: SpeechStreamService? = null
    private var micStream: MonoPcmInputStream? = null
    private var sessionGen = 0       // id of the latest listening session
    private var discardUpToGen = 0   // results from sessions <= this were cleared and are dropped

    private val finalText = StringBuilder()   // committed sentences
    private var partialText = ""               // in-flight words (shown grey)

    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var scroll: ScrollView
    private lateinit var btnRecord: MaterialButton

    private val prefs by lazy { getSharedPreferences("transcript", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        status = findViewById(R.id.status)
        transcript = findViewById(R.id.transcript)
        scroll = findViewById(R.id.scroll)
        btnRecord = findViewById(R.id.btnRecord)

        finalText.append(prefs.getString("text", "") ?: "")
        render()

        btnRecord.setOnClickListener { if (speechService == null) start() else stop() }
        findViewById<MaterialButton>(R.id.btnCopy).setOnClickListener { copy() }
        findViewById<MaterialButton>(R.id.btnKeyboard).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<MaterialButton>(R.id.btnClear).setOnClickListener {
            // A stopped session may still deliver its last words; don't let them undo the Clear.
            discardUpToGen = if (speechService != null) sessionGen - 1 else sessionGen
            finalText.clear(); partialText = ""; save(); render()
        }

        LibVosk.setLogLevel(LogLevel.WARNINGS)
        loadModel()
        requestMicForKeyboard(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        requestMicForKeyboard(intent)
    }

    // The keyboard cannot ask for the microphone itself, so it opens the app to do it.
    private fun requestMicForKeyboard(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_REQUEST_MICROPHONE, false) != true) return
        if (TranscriptInputMethodService.micGranted(this)) return
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC_FOR_KEYBOARD)
    }

    // The model is shared with the keyboard, so both never hold a copy at once.
    private fun loadModel() {
        modelLease = ModelHolder.acquire(this,
            { m ->
                model = m
                status.text = "Ready — on-device, offline"
                btnRecord.isEnabled = true
            },
            { e -> status.text = "Model failed to load: ${e.message}" })
    }

    private fun start() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        val m = model ?: return
        try {
            val rec = Recognizer(m, SAMPLE_RATE)
            // Stereo capture + louder channel: a blocked/faulty mic can't silence the app.
            val stream = MonoPcmInputStream(pcmSourceFactory()).also { micStream = it }
            val listener = SessionListener(++sessionGen, rec)
            speechService = SpeechStreamService(rec, stream, SAMPLE_RATE).also { it.start(listener) }
            btnRecord.text = "Stop"
            status.text = "● Listening…"
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (e: Exception) {
            status.text = "Mic error: ${e.message}"
        }
    }

    private fun stop() {
        micStream?.close()         // ends the stream; the recognizer then delivers the last words
        micStream = null
        speechService = null
        btnRecord.text = "Start"
        status.text = "Ready — on-device, offline"
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun copy() {
        val text = finalText.toString().trim()
        if (text.isEmpty()) { toast("Nothing to copy yet"); return }
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Transcript", text))
        toast("Copied")
    }

    // --- Vosk callbacks, one listener per listening session ---
    private inner class SessionListener(private val gen: Int, private val recognizer: Recognizer) : RecognitionListener {
        private val discarded get() = gen <= discardUpToGen
        private val current get() = gen == sessionGen && speechService != null

        override fun onPartialResult(hypothesis: String) {
            if (discarded) return
            partialText = JSONObject(hypothesis).optString("partial")
            render()
        }

        override fun onResult(hypothesis: String) { if (!discarded) commit(hypothesis) }
        override fun onFinalResult(hypothesis: String) {
            if (!discarded) commit(hypothesis)
            recognizer.close() // the session is over; free its native decoder (~25 MB with the large model)
        }

        override fun onError(e: Exception) {
            if (!current) return
            status.text = "Error: ${e.message}"
            stop()
        }

        override fun onTimeout() { if (current) stop() }
    }

    private fun commit(json: String) {
        val text = JSONObject(json).optString("text").trim()
        partialText = ""
        if (text.isNotEmpty()) {
            if (finalText.isNotEmpty()) finalText.append(' ')
            finalText.append(text.replaceFirstChar { it.uppercase() }).append('.')
            save()
        }
        render()
    }

    private fun render() {
        val sb = SpannableStringBuilder(finalText)
        if (partialText.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append(' ')
            val s = sb.length
            sb.append(partialText)
            sb.setSpan(ForegroundColorSpan(0xFF888888.toInt()), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        transcript.text = sb
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun save() = prefs.edit().putString("text", finalText.toString()).apply()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        val granted = results.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when {
            code == REQ_MIC && granted -> start()
            code == REQ_MIC_FOR_KEYBOARD && granted -> status.text = getString(R.string.mic_allowed_for_keyboard)
            code == REQ_MIC || code == REQ_MIC_FOR_KEYBOARD -> status.text = "Microphone permission is required"
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        micStream?.close()
        speechService?.stop()
        model = null
        modelLease?.release()
    }

    companion object {
        val defaultPcmSourceFactory: () -> PcmSource = { AudioRecordPcmSource(SAMPLE_RATE.toInt()) }
        var pcmSourceFactory: () -> PcmSource = defaultPcmSourceFactory
        private const val SAMPLE_RATE = 16000f
        private const val REQ_MIC = 1
        private const val REQ_MIC_FOR_KEYBOARD = 2
        const val EXTRA_REQUEST_MICROPHONE = "request_microphone"
    }
}
