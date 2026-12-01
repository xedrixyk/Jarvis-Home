package com.jarvis.home

import android.app.Application

/**
 * Runs once when the app starts, before anything else. Nothing special to
 * set up here anymore - the TV-pairing identity (see [AdbKeyManager]) saves
 * itself to this app's own private storage the first time it's needed.
 */
class JarvisHomeApp : Application()
