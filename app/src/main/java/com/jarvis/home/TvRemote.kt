package com.jarvis.home

import android.content.Context
import io.github.muntashirakon.adb.AdbPairingRequiredException
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Talks to the Android TV over your home WiFi, the same way a computer
 * running "adb" would. This uses the TV's modern "Wireless debugging"
 * (Developer Options), which needs a one-time pairing (see [pair]) before it
 * will let this phone connect at all - after that one-time step, normal
 * connecting and commands (openApp, wakeScreen, etc.) just work.
 */
class TvRemote(hostInput: String, private val macAddress: String?, context: Context) {

    private val manager = AdbKeyManager.getInstance(context)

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
     * [findPackage] below double-checks what's actually installed - but
     * only the very first time per TV per app, see [resolvedPackages]. */
    private val knownPackages = mapOf(
        "netflix" to listOf("com.netflix.ninja", "com.netflix.mediaclient"),
        "youtube" to listOf("com.google.android.youtube.tv", "com.google.android.youtube"),
        "disneyplus" to listOf("com.disney.disneyplus"),
        "primevideo" to listOf("com.amazon.avod.thirdpartyclient", "com.amazon.amazonvideo.livingroom"),
    )

    /** One-time pairing step. Open the TV's Developer Options > Wireless
     * debugging > "Pair device with pairing code" screen - it shows its own
     * IP address, a pairing port (different from the regular connect port),
     * and a 6-digit code. Enter those here once; after this succeeds, the
     * TV remembers this phone and regular connecting/commands just work. */
    @Throws(Exception::class)
    fun pair(pairHost: String, pairPort: Int, pairingCode: String) {
        manager.pair(pairHost.trim(), pairPort, pairingCode.trim())
    }

    /** Makes sure there's a live connection before running a command,
     * connecting fresh if needed. Throws [AdbPairingRequiredException] if
     * the TV doesn't recognise this phone yet - meaning [pair] hasn't been
     * done (or needs to be done again). */
    @Throws(IOException::class, InterruptedException::class, AdbPairingRequiredException::class)
    private fun ensureConnected() {
        if (manager.isConnected) return
        manager.connect(host, port)
    }

    /** Runs one shell command on the TV and returns its text output. A
     * short-lived, single-use stream per command is simpler and more
     * reliable than keeping one open the whole time the app is running -
     * this only costs a few milliseconds once the connection itself is
     * already up (see [ensureConnected]), since it reuses that same
     * connection instead of reconnecting from scratch. */
    @Throws(IOException::class)
    private fun shell(command: String): String {
        try {
            ensureConnected()
            val stream = manager.openStream("shell:$command")
            return try {
                stream.openInputStream().bufferedReader().readText()
            } finally {
                stream.close()
            }
        } catch (error: IOException) {
            throw error
        } catch (error: Exception) {
            throw IOException("Couldn't reach the TV", error)
        }
    }

    /** True if the TV answered at all, meaning it's reachable and paired. */
    fun isReachable(): Boolean = try {
        shell("echo ok").trim() == "ok"
    } catch (error: Exception) {
        false
    }

    /** Finds which of an app's possible package names is actually on the
     * TV, the slow way - by asking the TV to list every single package it
     * has installed and checking which of our candidates shows up. This
     * used to run before every single "open Netflix" command, which made
     * launching an app feel sluggish: listing hundreds of packages over
     * WiFi just to find one name takes a real, noticeable moment. Now it
     * only runs once per app per TV per time the app is open - see
     * [resolvedPackages] in [openApp]. */
    private fun findPackage(candidates: List<String>): String {
        val installed = shell("pm list packages")
        return candidates.firstOrNull { installed.contains(it) } ?: candidates.first()
    }

    fun openApp(appKey: String): Result<Unit> = runCatching {
        val candidates = knownPackages[appKey]
            ?: throw IllegalArgumentException("Unknown app: $appKey")
        val cacheKey = "$host:$appKey"
        val pkg = resolvedPackages.getOrPut(cacheKey) { findPackage(candidates) }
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

    fun volumeUp(): Result<Unit> = runCatching {
        shell("input keyevent KEYCODE_VOLUME_UP")
        Unit
    }

    fun volumeDown(): Result<Unit> = runCatching {
        shell("input keyevent KEYCODE_VOLUME_DOWN")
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

        /** Remembers which exact package name each app turned out to be,
         * per TV, for as long as the app stays open - so the slow "list
         * every package" lookup only ever runs once per app per TV, not on
         * every single tap or voice command. */
        private val resolvedPackages = ConcurrentHashMap<String, String>()
    }
}
