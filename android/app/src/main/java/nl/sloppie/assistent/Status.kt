package nl.sloppie.assistent

import android.os.Handler
import android.os.Looper

/** Klein doorgeefluik zodat het scherm kan laten zien wat de service hoort en zegt. */
object Status {
    private val hoofd = Handler(Looper.getMainLooper())
    private val luisteraars = mutableSetOf<(String) -> Unit>()
    var laatste: String = "Uit"
        private set

    fun meld(tekst: String) {
        hoofd.post {
            laatste = tekst
            luisteraars.forEach { it(tekst) }
        }
    }

    fun volg(l: (String) -> Unit) { luisteraars += l; l(laatste) }
    fun stop(l: (String) -> Unit) { luisteraars -= l }
}
