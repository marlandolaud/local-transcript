package com.laud.localtranscript

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.TextView
import com.laud.localtranscript.audio.MonoPcmInputStream
import com.laud.localtranscript.dictation.Blocker
import com.laud.localtranscript.dictation.DictationController
import com.laud.localtranscript.dictation.SharedResource
import com.laud.localtranscript.dictation.Stage
import com.laud.localtranscript.dictation.TextSink
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechStreamService

/**
 * Transcript as a voice keyboard. It declares a voice subtype, so a keyboard's microphone key switches to
 * it; words then stream into the field the user was typing in (in-flight words as composing text), and the
 * previous keyboard comes back once a take is stopped and its last words have landed.
 */
class TranscriptInputMethodService : InputMethodService() {

    private val field = object : TextSink {
        override fun setComposing(text: String) { currentInputConnection?.setComposingText(text, 1) }
        override fun commit(text: String) { currentInputConnection?.commitText(text, 1) }
        override fun textBeforeCursor(n: Int): String? = currentInputConnection?.getTextBeforeCursor(n, 0)?.toString()
    }
    private val dictation = DictationController(field)

    private var lease: SharedResource.Lease? = null
    private var model: Model? = null
    private var loadError: String? = null
    private var micStream: MonoPcmInputStream? = null
    private var notice: String? = null

    private var panel: View? = null
    private var status: TextView? = null
    private var record: ImageButton? = null

    private val main = Handler(Looper.getMainLooper())
    private val deleteRepeat = object : Runnable {
        override fun run() { deleteBack(); main.postDelayed(this, REPEAT_MS) }
    }

    override fun onCreate() {
        super.onCreate()
        lease = ModelHolder.acquire(this,
            { model = it; render() },
            { loadError = it.message ?: it.javaClass.simpleName; render() })
    }

    override fun onCreateInputView(): View {
        // The service's own theme is the platform's; the panel uses the app's Material colours.
        val themed = ContextThemeWrapper(this, R.style.Theme_LocalTranscript)
        val view = LayoutInflater.from(themed).inflate(R.layout.ime_dictation, null)
        status = view.findViewById(R.id.imeStatus)
        record = view.findViewById<ImageButton>(R.id.imeRecord).apply { setOnClickListener { act() } }
        view.findViewById<View>(R.id.imeKeyboard).setOnClickListener { abandon(); switchBack() }
        bindBackspace(view.findViewById(R.id.imeBackspace))
        panel = view
        render()
        return view
    }

    // Android hides an input method's panel while a hardware keyboard is attached (a paired Bluetooth
    // keyboard, or an emulator's host keyboard). Dictation is not typing: if the user switched to the voice
    // keyboard, they want the mic.
    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    // Never take over the whole screen: the field being dictated into is the point.
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        notice = null
        render()
    }

    // A different editor must never receive the rest of a take meant for the last one.
    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        if (!restarting) abandon()
        super.onStartInput(attribute, restarting)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        abandon()
        main.removeCallbacks(deleteRepeat)
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        abandon()
        main.removeCallbacks(deleteRepeat)
        lease?.release()
        lease = null
        model = null
        super.onDestroy()
    }

    // ---- actions --------------------------------------------------------------------------------

    private fun blocker() = Blocker.of(micGranted(this), model != null)

    private fun act() {
        when (blocker()) {
            // An input method cannot ask for a permission itself, so the app is opened to do it.
            Blocker.Microphone -> openAppForMicrophone()
            Blocker.Model -> Unit
            Blocker.None -> when (dictation.stage) {
                Stage.Idle -> listen()
                Stage.Listening -> stop()
                Stage.Finishing -> Unit
            }
        }
    }

    private fun listen() {
        val m = model ?: return
        notice = null
        val id = dictation.start()
        var rec: Recognizer? = null
        try {
            rec = Recognizer(m, SAMPLE_RATE)
            // Stereo capture + louder channel, exactly as in the app: a blocked mic can't silence it.
            val stream = MonoPcmInputStream(MainActivity.pcmSourceFactory())
            SpeechStreamService(rec, stream, SAMPLE_RATE).start(TakeListener(id, rec))
            micStream = stream
        } catch (e: Exception) {
            rec?.close()
            dictation.fail(id)
            notice = getString(R.string.ime_mic_error, e.message)
        }
        render()
    }

    // Closing the mic ends the stream; the recognizer then delivers the last words as its final result.
    private fun stop() {
        if (!dictation.stop()) return
        closeMic()
        render()
    }

    private fun abandon() {
        dictation.abandon()
        closeMic()
        render()
    }

    private fun closeMic() {
        micStream?.close()
        micStream = null
    }

    private fun deleteBack() = sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)

    // Nothing here may leave the user in a voice keyboard with no way to type.
    private fun switchBack() {
        if (Build.VERSION.SDK_INT >= 28) {
            if (switchToPreviousInputMethod() || switchToNextInputMethod(false)) return
        } else {
            val token = window?.window?.attributes?.token
            @Suppress("DEPRECATION")
            if (token != null && imm().switchToLastInputMethod(token)) return
        }
        imm().showInputMethodPicker()
    }

    private fun imm() = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun openAppForMicrophone() {
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_REQUEST_MICROPHONE, true))
        requestHideSelf(0)
    }

    // ---- recognizer callbacks, one listener per take ---------------------------------------------

    private inner class TakeListener(private val id: Int, private val recognizer: Recognizer) : RecognitionListener {
        override fun onPartialResult(hypothesis: String) = dictation.onPartial(id, field(hypothesis, "partial"))
        override fun onResult(hypothesis: String) = dictation.onResult(id, field(hypothesis, "text"))

        override fun onFinalResult(hypothesis: String) {
            val stopped = dictation.onFinal(id, field(hypothesis, "text"))
            recognizer.close() // the take is over; free its native decoder
            render()
            if (stopped) switchBack()
        }

        override fun onError(e: Exception) {
            if (!dictation.fail(id)) return // an earlier take's error; the current one is fine
            closeMic()
            notice = getString(R.string.ime_mic_error, e.message)
            render()
        }

        override fun onTimeout() = onError(IllegalStateException("timed out"))

        private fun field(json: String, key: String) = JSONObject(json).optString(key)
    }

    // ---- view -----------------------------------------------------------------------------------

    private fun render() {
        val s = status ?: return
        val blocker = blocker()
        s.text = notice ?: when (blocker) {
            Blocker.Microphone -> getString(R.string.ime_needs_mic)
            Blocker.Model -> loadError?.let { getString(R.string.ime_model_failed, it) } ?: getString(R.string.ime_loading)
            Blocker.None -> when (dictation.stage) {
                Stage.Idle -> getString(R.string.ime_ready)
                Stage.Listening -> getString(R.string.ime_listening)
                Stage.Finishing -> getString(R.string.ime_finishing)
            }
        }
        val listening = dictation.stage == Stage.Listening
        record?.apply {
            setImageResource(if (listening) R.drawable.ic_ime_stop else R.drawable.ic_ime_mic)
            contentDescription = getString(if (listening) R.string.ime_stop else R.string.ime_speak)
            isEnabled = blocker != Blocker.Model && dictation.stage != Stage.Finishing
            alpha = if (isEnabled) 1f else 0.45f
        }
    }

    // Held down, backspace keeps deleting — one tap per character is no way to fix a word.
    @SuppressLint("ClickableViewAccessibility")
    private fun bindBackspace(key: View) {
        key.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.isPressed = true; deleteBack(); main.postDelayed(deleteRepeat, FIRST_REPEAT_MS) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; main.removeCallbacks(deleteRepeat) }
            }
            true
        }
        key.setOnClickListener { deleteBack() } // accessibility services click rather than touch
    }

    companion object {
        private const val SAMPLE_RATE = 16000f
        private const val FIRST_REPEAT_MS = 400L
        private const val REPEAT_MS = 55L

        val defaultMicGranted: (Context) -> Boolean = {
            it.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }
        /** Swappable so the on-device tests can show the no-permission path without revoking (which kills the app). */
        var micGranted: (Context) -> Boolean = defaultMicGranted
    }
}
