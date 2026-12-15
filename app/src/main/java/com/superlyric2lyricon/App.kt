/*
 * Copyright 2026 SuperLyric2Lyricon Contributors
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.superlyric2lyricon

import android.app.Application
import android.util.Log

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Log.i("S2LApp", "SuperLyric2Lyricon initialized")
    }
}
