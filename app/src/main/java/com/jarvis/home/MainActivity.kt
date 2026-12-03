package com.jarvis.home

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.jarvis.home.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private var activeRecognizer: SpeechRecognizer? = null

    /** Whether the continuous "listen for 'Jarvis'" loop is meant to be
     * running right now. Checked before every restart of that loop, so
     * turning it off (or leaving the screen) actually stops it rather than
     * it quietly starting itself back up. */
    private var wakeWordActive = false

    private var pendingMicAction: (() -> Unit)? = null

    private val requestMicPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val action = pendingMicAction
        pendingMicAction = null
        if (granted) action?.invoke() else setStatus("I need the microphone to listen, sir.")
    }

    /** Runs [action] right away if the mic permission is already granted,
     * otherwise asks for it first and runs [action] once it's answered. */
    private fun ensureMicPermission(action: () -> Unit) {
        val hasPermission = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPermission) {
            action()
        } else {
            pendingMicAction = action
            requestMicPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = getSharedPreferences("jarvis_home", MODE_PRIVATE)

        binding.tvIpInput.setText(prefs.getString(PREF_IP, ""))
        binding.tvMacInput.setText(prefs.getString(PREF_MAC, ""))

        binding.saveButton.setOnClickListener { saveSettingsAndCheck() }
        binding.pairButton.setOnClickListener { onPairTapped() }
        binding.micButton.setOnClickListener { onMicTapped() }
        binding.wakeToggleButton.setOnClickListener { onWakeToggleTapped() }

        binding.netflixButton.setOnClickListener { runCommand(TvCommand.OpenApp("netflix", "Netflix")) }
        binding.youtubeButton.setOnClickListener { runCommand(TvCommand.OpenApp("youtube", "YouTube")) }
        binding.disneyButton.setOnClickListener { runCommand(TvCommand.OpenApp("disneyplus", "Disney Plus")) }
        binding.primeButton.setOnClickListener { runCommand(TvCommand.OpenApp("primevideo", "Prime Video")) }
        binding.powerOnButton.setOnClickListener { runCommand(TvCommand.TurnOn) }
        binding.powerOffButton.setOnClickListener { runCommand(TvCommand.TurnOff) }
        binding.volumeUpButton.setOnClickListener { runCommand(TvCommand.VolumeUp) }
        binding.volumeDownButton.setOnClickListener { runCommand(TvCommand.VolumeDown) }

        if (showCrashIfAny()) return
        if (currentTv() != null) checkConnection()
    }

    /** If the app crashed last time it ran, shows what went wrong right on
     * screen instead of silently reopening as if nothing happened, so it's
     * something that can be read and fixed rather than guessed at. Returns
     * true if a crash was shown (so normal startup is skipped this time). */
    private fun showCrashIfAny(): Boolean {
        val crashFile = File(filesDir, "last_crash.txt")
        if (!crashFile.exists()) return false
        val details = crashFile.readText()
        crashFile.delete()
        setStatus("The app crashed last time. Here's why:\n\n$details")
        return true
    }

    private fun currentTv(): TvRemote? {
        val ip = binding.tvIpInput.text?.toString()?.trim()
        if (ip.isNullOrEmpty()) return null
        val mac = binding.tvMacInput.text?.toString()?.trim()
        return TvRemote(ip, mac, applicationContext)
    }

    private fun saveSettingsAndCheck() {
        prefs.edit()
            .putString(PREF_IP, binding.tvIpInput.text?.toString()?.trim())
            .putString(PREF_MAC, binding.tvMacInput.text?.toString()?.trim())
            .apply()
        checkConnection()
    }

    private fun checkConnection() {
        val tv = currentTv() ?: return
        setStatus("Checking…")
        lifecycleScope.launch {
            val reachable = withContext(Dispatchers.IO) { tv.isReachable() }
            setStatus(
                if (reachable) "Connected to the TV, sir."
                else "Can't reach the TV. If this is the first time, check its screen " +
                    "for an \"Allow debugging\" prompt and accept it, then save again.",
            )
        }
    }

    private fun onPairTapped() {
        val ip = binding.tvIpInput.text?.toString()?.trim()?.substringBefore(':')
        val pairPort = binding.pairingPortInput.text?.toString()?.trim()?.toIntOrNull()
        val code = binding.pairingCodeInput.text?.toString()?.trim()
        if (ip.isNullOrEmpty()) {
            setStatus("Put the TV's IP address in the field above first, sir.")
            return
        }
        if (pairPort == null || code.isNullOrEmpty()) {
            setStatus("Enter the pairing port and the 6-digit code from the TV's screen, sir.")
            return
        }
        setStatus("Pairing…")
        val mac = binding.tvMacInput.text?.toString()?.trim()
        val tv = TvRemote(ip, mac, applicationContext)
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { tv.pair(ip, pairPort, code) }
            }
            setStatus(
                outcome.fold(
                    onSuccess = { "Paired! Now hit Save with the TV's regular IP and port, sir." },
                    onFailure = {
                        "Pairing failed, sir: ${it.javaClass.simpleName}: ${it.message}\n\n" +
                            "(Double check the port and code haven't expired - they reset fast.)"
                    },
                ),
            )
        }
    }

    private fun onMicTapped() {
        ensureMicPermission { startListening() }
    }

    /** Listens once for a single command, same as tapping the mic button.
     * [onFinished] (if given) runs exactly once, whether a command was
     * heard, nothing was understood, or an error cut it short - the wake
     * word loop uses this to pick back up listening for "Jarvis" afterward. */
    private fun startListening(onFinished: (() -> Unit)? = null) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("This phone can't do speech recognition, sir.")
            onFinished?.invoke()
            return
        }
        activeRecognizer?.destroy()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        activeRecognizer = recognizer
        // Once a partial guess already spells out a real command (e.g. "open
        // netflix"), there's no reason to keep waiting for the recognizer to
        // decide you've finished talking - that wait is the single biggest
        // thing making voice commands feel slow. This flag stops it from
        // also acting a second time when the final result comes in right
        // after.
        var handledAlready = false
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { setStatus(getString(R.string.listening)) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                if (!handledAlready) {
                    setStatus(getString(R.string.tap_and_speak))
                    onFinished?.invoke()
                }
            }
            override fun onResults(results: Bundle?) {
                if (handledAlready) return
                val heard = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                handledAlready = true
                handleHeardText(heard)
                onFinished?.invoke()
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (handledAlready) return
                val guess = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (guess.isNotBlank() && CommandParser.parse(guess) != null) {
                    handledAlready = true
                    recognizer.stopListening()
                    handleHeardText(guess)
                    onFinished?.invoke()
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        recognizer.startListening(intent)
    }

    private fun onWakeToggleTapped() {
        if (wakeWordActive) stopWakeWordListening() else ensureMicPermission { startWakeWordListening() }
    }

    private fun startWakeWordListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("This phone can't do speech recognition, sir.")
            return
        }
        wakeWordActive = true
        binding.wakeToggleButton.text = getString(R.string.stop_wake_listening)
        listenForWakeWord()
    }

    private fun stopWakeWordListening() {
        wakeWordActive = false
        activeRecognizer?.stopListening()
        activeRecognizer?.destroy()
        activeRecognizer = null
        binding.wakeToggleButton.text = getString(R.string.start_wake_listening)
        setStatus(getString(R.string.tap_and_speak))
    }

    /** One round of continuous listening, just for the word "Jarvis" (see
     * [WakeWord]). Restarts itself after every result or hiccup for as long
     * as [wakeWordActive] stays true, so this only ever runs while the app
     * is open and on screen - there's no background service keeping the mic
     * open once you leave. */
    private fun listenForWakeWord() {
        if (!wakeWordActive) return
        activeRecognizer?.destroy()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        activeRecognizer = recognizer
        setStatus(getString(R.string.wake_word_idle))
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                // Almost always just silence timing out while waiting for
                // "Jarvis" - completely normal, so just listen again.
                if (wakeWordActive) listenForWakeWord()
            }
            override fun onResults(results: Bundle?) {
                val heard = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                val remainder = WakeWord.strip(heard)
                when {
                    remainder == null -> if (wakeWordActive) listenForWakeWord()
                    remainder.isNotBlank() -> {
                        // Said in one breath, e.g. "Jarvis, open Netflix."
                        handleHeardText(remainder)
                        if (wakeWordActive) listenForWakeWord()
                    }
                    else -> {
                        // Just "Jarvis" on its own - listen once for the
                        // actual command, then go back to waiting for the
                        // wake word.
                        setStatus(getString(R.string.wake_word_heard))
                        startListening { if (wakeWordActive) listenForWakeWord() }
                    }
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        recognizer.startListening(intent)
    }

    private fun handleHeardText(heard: String) {
        binding.heardText.text = "“$heard”"
        val command = CommandParser.parse(heard)
        if (command == null) {
            setStatus("I didn't catch a command in that, sir.")
            return
        }
        runCommand(command)
    }

    private fun runCommand(command: TvCommand) {
        val tv = currentTv()
        if (tv == null) {
            setStatus("Set the TV's IP address first, sir.")
            return
        }
        setStatus("Working on it…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                when (command) {
                    is TvCommand.OpenApp -> tv.openApp(command.appKey).map { "Opening ${command.label}, sir." }
                    is TvCommand.TurnOn -> {
                        tv.wakeOnLan()
                        tv.wakeScreen().map { "Waking the TV up, sir." }
                    }
                    is TvCommand.TurnOff -> tv.sleepScreen().map { "Putting the TV to sleep, sir." }
                    is TvCommand.GoHome -> tv.goHome().map { "Done, sir." }
                    is TvCommand.VolumeUp -> tv.volumeUp().map { "Turning it up, sir." }
                    is TvCommand.VolumeDown -> tv.volumeDown().map { "Turning it down, sir." }
                }
            }
            setStatus(
                result.getOrElse {
                    "Couldn't reach the TV, sir. Make sure it's on and on the same WiFi."
                },
            )
        }
    }

    private fun setStatus(text: String) {
        binding.statusText.text = text
    }

    override fun onPause() {
        // The mic can't keep listening once the screen isn't showing this
        // app, so there's no point pretending the wake-word loop is still
        // running - stop it cleanly rather than let it error out on its own.
        if (wakeWordActive) stopWakeWordListening()
        super.onPause()
    }

    override fun onDestroy() {
        activeRecognizer?.destroy()
        super.onDestroy()
    }

    companion object {
        private const val PREF_IP = "tv_ip"
        private const val PREF_MAC = "tv_mac"
    }
}
