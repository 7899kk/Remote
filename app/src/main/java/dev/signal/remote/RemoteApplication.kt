package dev.signal.remote

import android.app.Application
import dev.signal.remote.service.ConnectionManager

class RemoteApplication : Application() {
    val connections by lazy { ConnectionManager(this) }
}
