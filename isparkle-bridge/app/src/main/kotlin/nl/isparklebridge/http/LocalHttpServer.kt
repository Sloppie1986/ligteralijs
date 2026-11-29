package nl.isparklebridge.http

import nl.isparklebridge.core.control.DesiredState
import nl.isparklebridge.core.control.LightController
import nl.isparklebridge.core.log.BridgeLog
import nl.isparklebridge.core.protocol.Effect
import nl.isparklebridge.core.protocol.LightColor
import nl.isparklebridge.core.protocol.LightSetting
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Optionele noodroute: kleine HTTP-server op het thuisnetwerk.
 * Elk verzoek moet de header "X-Bridge-Key: <sleutel>" meesturen.
 *   GET/POST /on, /off, /state, /set?brightness=10..100&mode=warm|multi&effect=vast|knipperen|…&state=on|off
 */
class LocalHttpServer(
    private val controller: LightController,
    private val log: BridgeLog,
) {
    @Volatile private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(2)

    @Volatile var statusText: String = "Uit"
        private set

    fun start(port: Int, key: String) {
        stop()
        if (key.length < 8) {
            statusText = "Niet gestart: sleutel moet minstens 8 tekens zijn"
            log.warn("HTTP-server niet gestart: sleutel ontbreekt of is te kort")
            return
        }
        try {
            val s = ServerSocket()
            s.reuseAddress = true
            s.bind(InetSocketAddress(port))
            server = s
            statusText = "Actief op poort $port"
            log.info("HTTP-server actief op poort $port")
            Thread({ acceptLoop(s, key) }, "isparkle-http").apply { isDaemon = true }.start()
        } catch (e: Exception) {
            statusText = "Fout: ${e.message}"
            log.warn("HTTP-server starten mislukt: ${e.message}")
        }
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        statusText = "Uit"
    }

    private fun acceptLoop(s: ServerSocket, key: String) {
        while (!s.isClosed) {
            val socket = try { s.accept() } catch (_: Exception) { break }
            pool.execute { runCatching { handle(socket, key) }; runCatching { socket.close() } }
        }
    }

    private fun handle(socket: Socket, key: String) {
        socket.soTimeout = 5_000
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
        val requestLine = reader.readLine() ?: return
        val headers = mutableMapOf<String, String>()
        var count = 0
        while (count++ < 50) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val parts = requestLine.split(" ")
        if (parts.size < 2) return respond(socket, 400, error("Ongeldig verzoek"))
        val target = parts[1]
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "").split('&').filter { it.contains('=') }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8").lowercase() to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        val given = headers["x-bridge-key"] ?: ""
        if (!MessageDigest.isEqual(given.toByteArray(), key.toByteArray())) {
            log.warn("HTTP: verzoek zonder geldige sleutel van ${socket.inetAddress.hostAddress}")
            return respond(socket, 401, error("Ongeldige of ontbrekende X-Bridge-Key"))
        }
        try {
            when (path) {
                "/on" -> controller.turnOn()
                "/off" -> controller.turnOff()
                "/state" -> Unit
                "/set" -> controller.update { cur -> applyQuery(cur, query) }
                else -> return respond(socket, 404, error("Onbekend pad $path"))
            }
        } catch (e: IllegalArgumentException) {
            return respond(socket, 400, error(e.message ?: "Ongeldige waarde"))
        }
        if (path != "/state") log.info("HTTP: $path ${if (query.isEmpty()) "" else query}")
        respond(socket, 200, stateJson())
    }

    private fun applyQuery(cur: DesiredState, q: Map<String, String>): DesiredState {
        var setting = cur.setting
        q["brightness"]?.let {
            val v = it.toIntOrNull() ?: throw IllegalArgumentException("brightness moet een getal zijn")
            setting = setting.copy(brightness = LightSetting.roundBrightness(v))
        }
        q["mode"]?.let { setting = setting.copy(color = LightColor.parse(it) ?: throw IllegalArgumentException("mode: warm of multi")) }
        q["effect"]?.let { setting = setting.copy(effect = Effect.parse(it) ?: throw IllegalArgumentException("Onbekend effect")) }
        val on = when (q["state"]?.lowercase()) {
            null, "on", "aan" -> true
            "off", "uit" -> false
            else -> throw IllegalArgumentException("state: on of off")
        }
        return DesiredState(on, setting)
    }

    private fun stateJson(): String {
        fun d(s: DesiredState?) = if (s == null) JSONObject.NULL else JSONObject()
            .put("aan", s.on).put("helderheid", s.setting.brightness)
            .put("kleur", s.setting.color.id).put("effect", s.setting.effect.id)
        return JSONObject()
            .put("gewenst", d(controller.desired.value))
            .put("bevestigd", d(controller.confirmed.value))
            .put("bluetooth", controller.status.value.link.code)
            .put("detail", controller.status.value.detail)
            .toString()
    }

    private fun error(msg: String) = JSONObject().put("fout", msg).toString()

    private fun respond(socket: Socket, code: Int, body: String) {
        val reason = when (code) { 200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; else -> "Not Found" }
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code $reason\r\nContent-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply { write(head.toByteArray(Charsets.US_ASCII)); write(bytes); flush() }
    }
}
