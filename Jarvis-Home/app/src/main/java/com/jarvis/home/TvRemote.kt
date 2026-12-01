package com.jarvis.home

import dadb.Dadb
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Talks to the Android TV over your home WiFi, the same way a computer
 * running "adb" would. The TV must have Developer Options > Network
 * debugging turned on, and the very first time this connects, the TV will
 * show a prompt on screen asking you to allow it - tick "always allow from
 * this device" so you only have to do that once.
 */
class TvRemote(hostInput: String, private val macAddress: String?) {

    /** Newer TVs ("Wireless debugging" instead of the old "Network
     * debugging") show a different port every time it's turned on, so the
     * IP field accepts either a plain address ("192.168.1.42", using the
     * old default port) or "address:port" ("192.168.1.42:34403") copied
     * straight from the TV's Wireless debugging screen. */
    private val host: String
    private val port: Int

    init {
        val trimmed = hostInput.trim()
        val colonIndex = trimmed.lastIndexOf(':')
        if (colonIndex > 0) {
            host = trimmed.substring(0, colonIndex)
            port = trimmed.substring(colonIndex + 1).toIntOrNull() ?: ADB_PORT
        } else {
            host = trimmed
            port = ADB_PORT
        }
    }

    /** The well-known package name for each streaming app, on a typical
     * Android TV / Google TV box. Some manufacturers rename these slightly;
     * [findPackage] below double-checks what's actually installed. */
    private val knownPackages = mapOf(
        "netflix" to listOf("com.netflix.ninja", "com.netflix.mediaclient"),
        "youtube" to listOf("com.google.android.youtube.tv", "com.google.android.youtube"),
        "disneyplus" to listOf("com.disney.disneyplus"),
        "primevideo" to listOf("com.amazon.avod.thirdpartyclient", "com.amazon.amazonvideo.livingroom"),
    )

    /** Opens a fresh connection, runs one shell command, and closes it again.
     * A short-lived connection is simpler and more reliable than keeping one
     * open the whole time the app is running. */
    @Throws(IOException::class)
    private fun shell(command: String): String {
        Dadb.create(host, port).use { dadb ->
            val response = dadb.shell(command)
            return response.output
        }
    }

    /** True if the TV answered at all, meaning it's reachable and paired. */
    fun isReachable(): Boolean = try {
        shell("echo ok").trim() == "ok"
    } catch (error: Exception) {
        false
    }

    /** Finds which of an app's possible package names is actually on the TV. */
    private fun findPackage(candidates: List<String>): String? {
        val installed = shell("pm list packages")
        return candidates.firstOrNull { installed.contains(it) } ?: candidates.first()
    }

    fun openApp(appKey: String): Result<Unit> = runCatching {
        val candidates = knownPackages[appKey]
            ?: throw IllegalArgumentException("Unknown app: $appKey")
        val pkg = findPackage(candidates)
        shell("monkey -p $pkg -c android.intent.category.LAUNCHER 1")
        Unit
    }

    /** Wakes the screen if the TV is already on standby but reachable on the
     * network. This can't power on a TV that's fully, completely off -
     * see [wakeOnLan] for that. */
    fun wakeScreen(): Result<Unit> = runCatching {
        shell("input keyevent KEYCODE_WAKEUP")
        Unit
    }

    fun sleepScreen(): Result<Unit> = runCatching {
        shell("input keyevent KEYCODE_SLEEP")
        Unit
    }

    fun goHome(): Result<Unit> = runCatching {
        shell("input keyevent KEYCODE_HOME")
        Unit
    }

    /** Sends a "magic packet" that some Android TVs listen for even while
     * fully powered off, to turn themselves back on over WiFi. This only
     * works if the TV has a setting like "Quick start," "Networked
     * standby," or "Wake on LAN" turned on - most TVs call it something
     * slightly different, and some don't support it at all. If the MAC
     * address wasn't set up in the app, this does nothing. */
    fun wakeOnLan(): Result<Unit> = runCatching {
        val mac = macAddress?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@runCatching Unit
        val bytes = mac.split(":", "-").map { it.toInt(16).toByte() }
        require(bytes.size == 6) { "A MAC address has 6 pairs, like AA:BB:CC:DD:EE:FF" }
        val magicPacket = ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { i -> bytes[i % 6] }
        DatagramSocket().use { socket ->
            socket.broadcast = true
            val packet = DatagramPacket(
                magicPacket, magicPacket.size,
                InetAddress.getByName("255.255.255.255"), 9,
            )
            socket.send(packet)
        }
    }

    companion object {
        private const val ADB_PORT = 5555
    }
}
