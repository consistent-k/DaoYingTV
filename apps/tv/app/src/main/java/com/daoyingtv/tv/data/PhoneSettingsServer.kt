package com.daoyingtv.tv.data

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.BindException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONException
import org.json.JSONObject

internal const val PHONE_SETTINGS_MINUTES = 10L
private const val REQUEST_LIMIT = MAX_SOURCE_BYTES * 2
private const val HEADER_LIMIT = 8_192
private const val PHONE_SETTINGS_PORT = 51_237

internal fun inPhoneSettingsSubnet(local: Inet4Address, peer: InetAddress, prefix: Int): Boolean {
    if (peer !is Inet4Address || !peer.isSiteLocalAddress || prefix !in 1..32) return false
    val a = local.address
    val b = peer.address
    for (i in a.indices) {
        val bits = (prefix - 8 * i).coerceIn(0, 8)
        val mask = 0xff shl (8 - bits) and 0xff
        if (((a[i].toInt() xor b[i].toInt()) and mask) != 0) return false
    }
    return true
}

internal class PhoneSettingsPairing(private val random: SecureRandom = SecureRandom()) {
    val code = (10_000_000 + random.nextInt(90_000_000)).toString()
    val qrKey = secret()
    private var token: String? = null
    private var attempts = 0

    @Synchronized
    fun pair(proof: String): String? {
        if (token != null) return null
        if (!equal(qrKey, proof)) {
            if (attempts >= 8) return null
            attempts++
            if (!equal(code, proof)) return null
        }
        return secret().also { token = it }
    }

    @Synchronized
    fun authorized(bearer: String?): Boolean =
        token?.let { bearer != null && equal("Bearer " + it, bearer) } ?: false

    private fun secret(): String = ByteArray(24).also(random::nextBytes).joinToString("") {
        "%02x".format(Locale.ROOT, it.toInt() and 255)
    }

    private fun equal(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.US_ASCII), b.toByteArray(Charsets.UTF_8))
}

internal class PhoneSettingsServer(
    private val ip: Inet4Address,
    private val prefix: Int,
    private val assets: Map<String, Pair<String, ByteArray>>,
    preferredPort: Int = PHONE_SETTINGS_PORT,
    private val apply: (JSONObject?, () -> Boolean) -> JSONObject
) : Closeable {
    private val open = AtomicBoolean(true)
    private val expiresAt = System.nanoTime() + TimeUnit.MINUTES.toNanos(PHONE_SETTINGS_MINUTES)
    private val pairing = PhoneSettingsPairing()
    private val clients = Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
    private val workers = ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS, ArrayBlockingQueue(3))
    private val listener = try {
        bind(preferredPort)
    } catch (_: BindException) {
        bind(0)
    }

    private fun bind(port: Int) = ServerSocket().also {
        try {
            it.reuseAddress = true
            it.bind(InetSocketAddress(ip, port), 8)
            it.soTimeout = 1000
        } catch (e: IOException) {
            it.close()
            throw e
        }
    }

    private val host = requireNotNull(ip.hostAddress) + ":" + listener.localPort
    val address = "http://" + host
    val code get() = pairing.code
    val qrAddress get() = "$address/#pair=${pairing.qrKey}"
    val isOpen get() = open.get() && System.nanoTime() < expiresAt

    init {
        Thread({ accept() }, "DaoYingTV phone settings").apply { isDaemon = true; start() }
    }

    private fun accept() {
        try {
            while (isOpen) {
                val socket = try { listener.accept() } catch (_: SocketTimeoutException) { continue }
                if (!isOpen || !inPhoneSettingsSubnet(ip, socket.inetAddress, prefix)) {
                    socket.close()
                    continue
                }
                clients.add(socket)
                try {
                    workers.execute {
                        try { socket.use(::serve) } catch (_: IOException) { }
                        finally { clients.remove(socket) }
                    }
                } catch (_: RejectedExecutionException) {
                    clients.remove(socket)
                    socket.close()
                }
            }
        } catch (_: IOException) {
            // Closing the session also unblocks accept().
        } finally {
            close()
        }
    }

    override fun close() {
        if (!open.compareAndSet(true, false)) return
        runCatching { listener.close() }
        clients.forEach { runCatching { it.close() } }
        workers.shutdownNow()
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 2500
        try {
            val request = readRequest(BufferedInputStream(socket.getInputStream()))
            if (!isOpen || request.headers["host"] != host) throw Failure(403)
            val origin = request.headers["origin"]
            if (origin != null && origin != address) throw Failure(403)
            if (request.path.startsWith("/api/") &&
                request.headers["sec-fetch-site"]?.let { it != "same-origin" && it != "none" } == true) throw Failure(403)

            if (request.method == "GET") {
                val asset = assets[request.path]
                if (asset != null) {
                    send(socket, 200, asset.first, asset.second)
                    return
                }
            }
            val result = when {
                request.method == "POST" && request.path == "/api/pair" -> {
                    val proof = request.json().optString("proof")
                    if (proof.length > 64) throw Failure(400)
                    val token = pairing.pair(proof) ?: throw Failure(401, "配对码错误、已用过或尝试次数过多")
                    JSONObject().put("token", token)
                }
                request.method == "GET" && request.path == "/api/session" -> {
                    if (!pairing.authorized(request.headers["authorization"])) throw Failure(401, "请重新配对")
                    JSONObject().put("connected", true)
                }
                request.method == "GET" && request.path == "/api/settings" ||
                    request.method == "POST" && request.path == "/api/action" -> {
                    if (!pairing.authorized(request.headers["authorization"])) throw Failure(401, "请重新配对")
                    apply(if (request.method == "POST") request.json() else null) { isOpen }
                }
                else -> throw Failure(404)
            }
            sendJson(socket, 200, result)
        } catch (e: Failure) {
            sendJson(socket, e.status, JSONObject().put("error", e.message ?: "请求未通过验证"))
        } catch (_: JSONException) {
            sendJson(socket, 400, JSONObject().put("error", "请求格式不正确"))
        } catch (e: DaoYingException) {
            sendJson(socket, 400, JSONObject().put("error", e.message ?: "设置未保存"))
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: RuntimeException) {
            sendJson(socket, 500, JSONObject().put("error", "暂时无法完成设置"))
        }
    }

    private fun readRequest(input: InputStream): Request {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        fun line(remaining: Int): String {
            val text = StringBuilder()
            while (text.length < remaining) {
                if (System.nanoTime() >= deadline) throw Failure(400)
                val b = input.read()
                if (b == 13 && input.read() == 10) return text.toString()
                if (b !in 32..126) throw Failure(400)
                text.append(b.toChar())
            }
            throw Failure(400)
        }
        val leading = line(512)
        val start = leading.split(' ')
        if (start.size != 3 || start[0] !in setOf("GET", "POST") || !start[1].startsWith("/") ||
            start[2] !in setOf("HTTP/1.0", "HTTP/1.1")) throw Failure(400)
        val headers = LinkedHashMap<String, String>()
        var remaining = HEADER_LIMIT - leading.length - 2
        while (true) {
            val current = line(remaining)
            remaining -= current.length + 2
            if (current.isEmpty()) break
            val cut = current.indexOf(':')
            if (cut <= 0) throw Failure(400)
            val name = current.substring(0, cut).lowercase(Locale.ROOT)
            if (headers.put(name, current.substring(cut + 1).trim()) != null) throw Failure(400)
        }
        if ("transfer-encoding" in headers) throw Failure(400)
        val length = headers["content-length"]?.let { it.toIntOrNull() ?: throw Failure(400) } ?: 0
        if (length !in 0..REQUEST_LIMIT) throw Failure(413)
        if (start[0] == "GET" && length != 0) throw Failure(400)
        if (start[0] == "POST" && headers["content-type"]?.substringBefore(';')?.trim() != "application/json")
            throw Failure(415)
        // Validate the HTTP origin before consuming the body.
        if (headers["host"] != host || headers["origin"]?.let { it != address } == true) throw Failure(403)
        val body = ByteArray(length)
        var offset = 0
        while (offset < length) {
            if (System.nanoTime() >= deadline) throw Failure(400)
            val read = input.read(body, offset, length - offset)
            if (read < 0) throw Failure(400)
            offset += read
        }
        return Request(start[0], start[1], headers, body)
    }

    private fun sendJson(socket: Socket, status: Int, json: JSONObject) =
        send(socket, status, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))

    private fun send(socket: Socket, status: Int, type: String, bytes: ByteArray) {
        val reason = if (status == 200) "OK" else "Error"
        val headers = listOf(
            "HTTP/1.1 $status $reason", "Content-Type: $type", "Content-Length: ${bytes.size}", "Connection: close",
            "Cache-Control: no-store", "Referrer-Policy: no-referrer", "X-Content-Type-Options: nosniff",
            "Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"
        ).joinToString("\r\n") + "\r\n\r\n"
        socket.getOutputStream().apply { write(headers.toByteArray(Charsets.US_ASCII)); write(bytes); flush() }
    }

    private class Failure(val status: Int, message: String? = null) : IOException(message)
    private data class Request(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray) {
        fun json() = JSONObject(body.toString(Charsets.UTF_8))
    }
}
