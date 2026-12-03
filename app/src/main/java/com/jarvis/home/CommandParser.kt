package com.jarvis.home

/** What a sentence should make the TV do. */
sealed class TvCommand {
    object TurnOn : TvCommand()
    object TurnOff : TvCommand()
    object GoHome : TvCommand()
    object VolumeUp : TvCommand()
    object VolumeDown : TvCommand()
    data class OpenApp(val appKey: String, val label: String) : TvCommand()
}

/**
 * Turns one spoken sentence into a [TvCommand], in English or Bahasa
 * Indonesia (so both you and your dad can just talk normally). Unknown
 * sentences return null rather than guessing.
 */
object CommandParser {

    private val turnOnWords = listOf(
        "turn on", "switch on", "wake up", "power on",
        "nyalakan", "hidupkan", "nyalain", "hidupin",
    )
    private val turnOffWords = listOf(
        "turn off", "switch off", "go to sleep", "power off", "sleep",
        "matikan", "matiin",
    )
    private val homeWords = listOf("go home", "home screen", "ke beranda", "ke home")

    private val volumeUpWords = listOf(
        "volume up", "turn up the volume", "turn it up", "louder", "turn the volume up",
        "volume naik", "kencangkan", "kencangin", "besarkan volume", "naikkan volume",
    )
    private val volumeDownWords = listOf(
        "volume down", "turn down the volume", "turn it down", "quieter", "softer",
        "turn the volume down", "kecilkan volume", "kecilin", "volume turun",
    )

    private val apps = listOf(
        Triple("netflix", "Netflix", listOf("netflix", "netflik", "netfliks")),
        Triple("youtube", "YouTube", listOf("youtube", "yutub", "you tube")),
        Triple("disneyplus", "Disney Plus",
            listOf("disney plus", "disney+", "disneyplus", "disni plus")),
        Triple("primevideo", "Prime Video",
            listOf("prime video", "amazon prime", "prime", "amazon")),
    )
    private val openWords = listOf(
        "open", "launch", "go to", "start", "play",
        "buka", "putar", "nonton",
    )

    fun parse(rawText: String): TvCommand? {
        val text = rawText.lowercase().trim()
        if (text.isEmpty()) return null

        for (app in apps) {
            val (key, label, aliases) = app
            val mentionsApp = aliases.any { text.contains(it) }
            if (mentionsApp) {
                // "open netflix," "nonton youtube," or just "netflix" on its
                // own (it's pretty clear what you mean either way)
                val looksLikeOpen = openWords.any { text.contains(it) } ||
                    text.split(" ").size <= 3
                if (looksLikeOpen) return TvCommand.OpenApp(key, label)
            }
        }

        if (volumeUpWords.any { text.contains(it) }) return TvCommand.VolumeUp
        if (volumeDownWords.any { text.contains(it) }) return TvCommand.VolumeDown
        if (turnOffWords.any { text.contains(it) }) return TvCommand.TurnOff
        if (turnOnWords.any { text.contains(it) }) return TvCommand.TurnOn
        if (homeWords.any { text.contains(it) }) return TvCommand.GoHome

        return null
    }
}

/**
 * Recognises "Jarvis" (plus the misheard spellings speech recognition tends
 * to produce) at the start of something you said, for wake-word listening.
 */
object WakeWord {

    private val aliases = listOf("jarvis", "jarfis", "jervis", "jarvish", "jarbis", "jarvi")

    /** Null if the wake word isn't there at all. Otherwise, whatever you said
     * right after it - which is often nothing, if you just said "Jarvis" on
     * its own and are about to follow up with the actual command. */
    fun strip(rawText: String): String? {
        val text = rawText.lowercase().trim()
        for (alias in aliases) {
            if (text == alias) return ""
            val withHey = "hey $alias"
            if (text == withHey) return ""
            if (text.startsWith("$withHey ")) return text.removePrefix("$withHey ").trim()
            if (text.startsWith("$alias ")) return text.removePrefix("$alias ").trim()
        }
        return null
    }
}
