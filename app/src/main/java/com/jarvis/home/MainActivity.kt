package com.jarvis.home

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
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
        if (granted) action?.invoke() else setStatus("I need the microphone to listen, sir.", StatusType.ERROR)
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

    /** The TVs saved so far, in the same order shown in the dropdown - the
     * last slot in that dropdown is always "+ Add new TV", which isn't one
     * of these. */
    private var profiles: List<TvProfile> = emptyList()

    /** The WiFi network of whichever saved TV is currently selected, or null
     * while the "+ Add new TV" slot is selected (meaning: whatever gets
     * saved next should be keyed to the WiFi you're on right now). */
    private var selectedProfileSsid: String? = null

    private var pendingLocationAction: (() -> Unit)? = null

    private val requestLocationPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val action = pendingLocationAction
        pendingLocationAction = null
        if (granted) {
            action?.invoke()
        } else {
            setStatus(
                "Can't tell which WiFi network this is without location access, sir - " +
                    "you can still pick the TV by hand below.",
                StatusType.ERROR,
            )
        }
    }

    /** Runs [action] right away if location access is already granted (this
     * is what Android requires to read the current WiFi network's name),
     * otherwise asks for it first and runs [action] once it's answered. */
    private fun ensureLocationPermission(action: () -> Unit) {
        val hasPermission = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPermission) {
            action()
        } else {
            pendingLocationAction = action
            requestLocationPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    /** The WiFi network name this phone is currently connected to, or null
     * if that can't be told right now (no permission, not on WiFi, etc). */
    @Suppress("DEPRECATION")
    private fun currentSsid(): String? {
        val wifiManager = applicationContext
            .getSystemService(WIFI_SERVICE) as? WifiManager ?: return null
        val ssid = wifiManager.connectionInfo?.ssid?.trim('"')
        return ssid?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = getSharedPreferences("jarvis_home", MODE_PRIVATE)

        binding.tvIpInput.setText(prefs.getString(PREF_IP, ""))
        binding.tvMacInput.setText(prefs.getString(PREF_MAC, ""))

        binding.tvProfileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                onProfileSelected(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val migratedSsid = migrateLegacySingleTvIfNeeded()
        reloadProfilesIntoSpinner(selectSsid = migratedSsid ?: currentSsid())

        binding.saveButton.setOnClickListener { saveSettingsAndCheck() }
        binding.forgetButton.setOnClickListener { forgetSelectedTv() }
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
    }

    override fun onResume() {
        super.onResume()
        // Someone may have walked into a different room (or house) with a
        // saved TV since this screen was last open - catch up automatically
        // rather than making them pick it by hand every time.
        if (profiles.isNotEmpty()) ensureLocationPermission { autoSelectByWifi() }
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
        setStatus("The app crashed last time. Here's why:\n\n$details", StatusType.ERROR)
        return true
    }

    private fun currentTv(): TvRemote? {
        val ip = binding.tvIpInput.text?.toString()?.trim()
        if (ip.isNullOrEmpty()) return null
        val mac = binding.tvMacInput.text?.toString()?.trim()
        return TvRemote(ip, mac, applicationContext)
    }

    private fun saveSettingsAndCheck() {
        val ip = binding.tvIpInput.text?.toString()?.trim().orEmpty()
        if (ip.isEmpty()) {
            setStatus("Enter the TV's IP address first, sir.", StatusType.ERROR)
            return
        }
        val mac = binding.tvMacInput.text?.toString()?.trim()
        val label = binding.tvLabelInput.text?.toString()?.trim().orEmpty().ifBlank { "My TV" }

        // Editing an already-saved TV keeps its existing WiFi network, even
        // if you're tweaking it from somewhere else right now. Adding a new
        // one keys it to whichever network this phone is on at this moment
        // - which only makes sense if you're actually on that TV's WiFi.
        val ssid = selectedProfileSsid ?: currentSsid()
        if (ssid == null) {
            setStatus(
                "Couldn't tell which WiFi network this is, sir - connect to the TV's WiFi " +
                    "first (and allow location access) so it can be told apart from your others.",
                StatusType.ERROR,
            )
            return
        }

        TvProfileStore.upsert(this, TvProfile(label, ssid, ip, mac?.takeIf { it.isNotBlank() }))
        prefs.edit().putString(PREF_IP, ip).putString(PREF_MAC, mac).apply()
        selectedProfileSsid = ssid
        reloadProfilesIntoSpinner(selectSsid = ssid)
        checkConnection()
    }

    private fun forgetSelectedTv() {
        val ssid = selectedProfileSsid
        if (ssid == null) {
            setStatus("Nothing selected to forget, sir.", StatusType.ERROR)
            return
        }
        TvProfileStore.remove(this, ssid)
        reloadProfilesIntoSpinner(selectSsid = null)
        setStatus("Forgot that TV, sir.", StatusType.SUCCESS)
    }

    /** One-time move for anyone who already had a single TV saved before
     * saved-TVs-by-WiFi existed: turns that into the first entry in the new
     * list instead of silently losing it. Returns the WiFi network it was
     * filed under, so the caller can select it right away. */
    private fun migrateLegacySingleTvIfNeeded(): String? {
        if (TvProfileStore.load(this).isNotEmpty()) return null
        val ip = prefs.getString(PREF_IP, null)?.trim()
        if (ip.isNullOrEmpty()) return null
        val mac = prefs.getString(PREF_MAC, null)
        val ssid = currentSsid() ?: "default"
        TvProfileStore.upsert(this, TvProfile("My TV", ssid, ip, mac?.takeIf { it.isNotBlank() }))
        return ssid
    }

    /** Refills the dropdown from what's saved, and selects [selectSsid] if
     * given and still there - otherwise lands on "+ Add new TV". */
    private fun reloadProfilesIntoSpinner(selectSsid: String?) {
        profiles = TvProfileStore.load(this)
        val labels = profiles.map { "${it.label} (${it.ssid})" } + ADD_NEW_TV_LABEL
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.tvProfileSpinner.adapter = adapter
        val index = selectSsid?.let { ssid -> profiles.indexOfFirst { it.ssid == ssid } } ?: -1
        binding.tvProfileSpinner.setSelection(if (index >= 0) index else profiles.size)
    }

    private fun onProfileSelected(position: Int) {
        if (position < profiles.size) {
            val profile = profiles[position]
            selectedProfileSsid = profile.ssid
            binding.tvLabelInput.setText(profile.label)
            binding.tvIpInput.setText(profile.ip)
            binding.tvMacInput.setText(profile.mac.orEmpty())
            prefs.edit().putString(PREF_IP, profile.ip).putString(PREF_MAC, profile.mac).apply()
            checkConnection()
        } else {
            // "+ Add new TV"
            selectedProfileSsid = null
            binding.tvLabelInput.setText("")
            binding.tvIpInput.setText("")
            binding.tvMacInput.setText("")
            setStatus("Enter the new TV's details and tap Save, sir.", StatusType.IDLE)
        }
    }

    /** If the WiFi network this phone is on right now matches one of the
     * saved TVs and it isn't already selected, switches to it. Does
     * nothing if it can't tell what network this is, or nothing matches. */
    private fun autoSelectByWifi() {
        val ssid = currentSsid() ?: return
        val index = profiles.indexOfFirst { it.ssid == ssid }
        if (index >= 0 && binding.tvProfileSpinner.selectedItemPosition != index) {
            binding.tvProfileSpinner.setSelection(index)
        }
    }

    private fun checkConnection() {
        val tv = currentTv() ?: return
        setStatus("Checking…", StatusType.WORKING)
        lifecycleScope.launch {
            val reachable = withContext(Dispatchers.IO) { tv.isReachable() }
            if (reachable) {
                setStatus("Connected to the TV, sir.", StatusType.SUCCESS)
            } else {
                setStatus(
                    "Can't reach the TV. If this is the first time, check its screen " +
                        "for an \"Allow debugging\" prompt and accept it, then save again.",
                    StatusType.ERROR,
                )
            }
        }
    }

    private fun onPairTapped() {
        val ip = binding.tvIpInput.text?.toString()?.trim()?.substringBefore(':')
        val pairPort = binding.pairingPortInput.text?.toString()?.trim()?.toIntOrNull()
        val code = binding.pairingCodeInput.text?.toString()?.trim()
        if (ip.isNullOrEmpty()) {
            setStatus("Put the TV's IP address in the field above first, sir.", StatusType.ERROR)
            return
        }
        if (pairPort == null || code.isNullOrEmpty()) {
            setStatus("Enter the pairing port and the 6-digit code from the TV's screen, sir.", StatusType.ERROR)
            return
        }
        setStatus("Pairing…", StatusType.WORKING)
        val mac = binding.tvMacInput.text?.toString()?.trim()
        val tv = TvRemote(ip, mac, applicationContext)
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { tv.pair(ip, pairPort, code) }
            }
            outcome.fold(
                onSuccess = {
                    setStatus("Paired! Now hit Save with the TV's regular IP and port, sir.", StatusType.SUCCESS)
                },
                onFailure = {
                    setStatus(
                        "Pairing failed, sir: ${it.javaClass.simpleName}: ${it.message}\n\n" +
                            "(Double check the port and code haven't expired - they reset fast.)",
                        StatusType.ERROR,
                    )
                },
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
            setStatus("This phone can't do speech recognition, sir.", StatusType.ERROR)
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
            override fun onReadyForSpeech(params: Bundle?) {
                setStatus(getString(R.string.listening), StatusType.WORKING)
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                if (!handledAlready) {
                    setStatus(getString(R.string.tap_and_speak), StatusType.IDLE)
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
            setStatus("This phone can't do speech recognition, sir.", StatusType.ERROR)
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
        setStatus(getString(R.string.tap_and_speak), StatusType.IDLE)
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
        setStatus(getString(R.string.wake_word_idle), StatusType.WORKING)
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
                        setStatus(getString(R.string.wake_word_heard), StatusType.SUCCESS)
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
            setStatus("I didn't catch a command in that, sir.", StatusType.ERROR)
            return
        }
        runCommand(command)
    }

    private fun runCommand(command: TvCommand) {
        val tv = currentTv()
        if (tv == null) {
            setStatus("Set the TV's IP address first, sir.", StatusType.ERROR)
            return
        }
        setStatus("Working on it…", StatusType.WORKING)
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
            result.fold(
                onSuccess = { setStatus(it, StatusType.SUCCESS) },
                onFailure = {
                    setStatus(
                        "Couldn't reach the TV, sir. Make sure it's on and on the same WiFi.",
                        StatusType.ERROR,
                    )
                },
            )
        }
    }

    /** How a status message should look, so it reads at a glance instead of
     * needing to be read closely: a blue spinner while something's in
     * flight, green for good news, red/orange for something that needs
     * attention, and the plain neutral color the rest of the time. */
    private enum class StatusType { IDLE, WORKING, SUCCESS, ERROR }

    private fun setStatus(text: String, type: StatusType = StatusType.IDLE) {
        binding.statusText.text = text
        binding.statusText.setTextColor(
            ContextCompat.getColor(
                this,
                when (type) {
                    StatusType.IDLE -> R.color.text_secondary
                    StatusType.WORKING -> R.color.status_working
                    StatusType.SUCCESS -> R.color.status_success
                    StatusType.ERROR -> R.color.status_error
                },
            ),
        )
        binding.statusProgress.visibility = if (type == StatusType.WORKING) View.VISIBLE else View.GONE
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
        private const val ADD_NEW_TV_LABEL = "+ Add new TV"
    }
}
