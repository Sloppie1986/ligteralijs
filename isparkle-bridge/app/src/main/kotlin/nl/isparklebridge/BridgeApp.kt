package nl.isparklebridge

import android.app.Application

class BridgeApp : Application() {
    val bridge: Bridge by lazy { Bridge(this) }

    companion object {
        fun of(c: android.content.Context): Bridge = (c.applicationContext as BridgeApp).bridge
    }
}
