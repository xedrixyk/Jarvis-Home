package com.jarvis.home

import android.app.Application
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Runs once when the app starts, before anything else. The TV-pairing
 * identity (see [AdbKeyManager]) saves itself to this app's own private
 * storage the first time it's needed, so nothing special to set up for that.
 *
 * This also installs a safety net: if something crashes the app anywhere
 * (even on a background thread we don't directly control, such as inside
 * the pairing library), the crash's details get written to a file instead
 * of just vanishing. MainActivity checks for that file on the next launch
 * and shows what went wrong right on screen, so a crash is something we can
 * actually see and fix instead of a silent "app closed itself."
 */
class JarvisHomeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val writer = StringWriter()
                throwable.printStackTrace(PrintWriter(writer))
                File(filesDir, "last_crash.txt").writeText(writer.toString())
            } catch (ignored: Exception) {
                // If we can't even write the crash file, there's nothing more
                // to do here - fall through to the normal crash handling.
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }
}
