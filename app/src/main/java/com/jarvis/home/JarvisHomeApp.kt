package com.jarvis.home

import android.app.Application

/**
 * Runs once when the app starts, before anything else.
 *
 * The library that speaks ADB to the TV (dadb) keeps its secret key under
 * "~/.android/adbkey" so the TV recognises this phone every time, instead of
 * asking to be approved again on every connection. A phone has no real
 * "home folder" the way a desktop computer does, so this points "~" at a
 * folder this app is always allowed to write to, and dadb takes care of the
 * rest (making the folder, making the key the first time, reusing it after).
 */
class JarvisHomeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        System.setProperty("user.home", filesDir.absolutePath)
    }
}
