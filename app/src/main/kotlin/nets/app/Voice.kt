package nets.app

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import nets.core.Positions
import java.io.File
import kotlin.concurrent.thread

/** Listens for one sentence using the phone's own speech recogniser, which works offline. No sound leaves the phone, and nothing is added to the app's size. */
class Voice(private val context: Context, private val heard: (List<String>) -> Unit, private val partly: (String) -> Unit, private val trouble: (String, Boolean) -> Unit) : RecognitionListener {
    private var ears: SpeechRecognizer? = null
    private var last = ""
    val listening get() = ears != null

    /** [sound] is a recording to use instead of the microphone, for tests: 16 kHz, one channel, 16-bit. */
    fun start(sound: File? = null) {
        stop(); last = ""
        if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return trouble("This phone can't recognise speech offline, so voice isn't available.", false)
        ears = SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also { it.setRecognitionListener(this); it.startListening(ask(sound)) }
        if (sound != null) support(ask(null))
    }

    private fun ask(sound: File?) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM); putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5); putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        if (Build.VERSION.SDK_INT >= 33) {
            putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(Positions.names))
            if (sound != null) {
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, feed(sound))
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT); putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000); putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            }
        }
    }

    /** Logs which languages the phone can recognise offline, for tests. */
    private fun support(ask: Intent) {
        if (Build.VERSION.SDK_INT < 33) return
        ears?.checkRecognitionSupport(ask, context.mainExecutor, object : android.speech.RecognitionSupportCallback {
            override fun onSupportResult(s: android.speech.RecognitionSupport) { Log.i("NetShot", "speech installed ${s.installedOnDeviceLanguages}, pending ${s.pendingOnDeviceLanguages}, can get ${s.supportedOnDeviceLanguages.filter { it.startsWith("en") }}") }
            override fun onError(e: Int) { Log.w("NetShot", "speech support error $e") }
        })
    }

    /** The speech service can't open the app's files, so the recording is piped to it. */
    private fun feed(sound: File): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        thread { try { ParcelFileDescriptor.AutoCloseOutputStream(write).use { o ->
            // at speaking speed, as a microphone would
            for (part in sound.readBytes().asList().chunked(3200)) { o.write(part.toByteArray()); Thread.sleep(100) }
        } } catch (e: java.io.IOException) { Log.w("NetShot", "feeding", e) } }
        return read
    }

    /** Asks Android to fetch its English speech pack. Android does the download and may ask first. */
    fun fetch() { if (Build.VERSION.SDK_INT >= 33) SpeechRecognizer.createOnDeviceSpeechRecognizer(context).apply { triggerModelDownload(ask(null)) } }

    /** Stops because the app went out of sight. */
    fun cut() { if (listening) { stop(); trouble("Stopped listening.", false) } }

    fun stop() { ears?.destroy(); ears = null }

    override fun onResults(b: Bundle?) {
        // Pixels can send the words only while listening and then an empty final answer, so the last words heard count too
        val l = (texts(b) + listOf(last)).filter { it.isNotBlank() }.distinct()
        Log.i("NetShot", "speech final ${texts(b)}, last heard '$last'")
        stop()
        if (l.isEmpty()) trouble("Didn't catch that. Try again.", false) else heard(l)
    }
    override fun onPartialResults(b: Bundle?) { texts(b).firstOrNull { it.isNotBlank() }?.let { last = it; partly(it) } }
    private fun texts(b: Bundle?): List<String> = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().map { it.trim() }
    override fun onError(e: Int) {
        Log.w("NetShot", "speech error $e"); stop()
        when (e) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> trouble("Didn't catch that. Try again.", false)
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> trouble("Android needs its English speech pack first.", true)
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> trouble("This phone doesn't have offline English speech.", false)
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> trouble("Voice needs the microphone. Allow it in the phone's Settings, under Apps.", false)
            else -> trouble("The microphone or speech service is busy. Try again.", false)
        }
    }
    override fun onReadyForSpeech(b: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(v: Float) {}
    override fun onBufferReceived(b: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(t: Int, b: Bundle?) {}
}
