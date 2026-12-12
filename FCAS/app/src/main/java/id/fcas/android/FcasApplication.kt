package id.fcas.android

import android.app.Application

class FcasApplication : Application() {
    internal val session by lazy { FcasSession(this) }
}
