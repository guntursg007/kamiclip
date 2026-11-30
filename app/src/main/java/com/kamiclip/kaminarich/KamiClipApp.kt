package com.kamiclip.kaminarich

import android.app.Application

/** Holds the app context so [Lang] can resolve strings outside an Activity. */
class KamiClipApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Lang.init(this)
    }
}
