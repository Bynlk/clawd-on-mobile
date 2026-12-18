package dev.clawd.companion

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

private const val RELAY_HOST = "127.0.0.1"
private const val RELAY_PROTOCOL = "clawd-relay-v1"
private const val HEADER_LIMIT = 4096
private val headerName = Regex("[A-Za-z0-9-]+")

// Keep the route credential out of generated toString() output. This endpoint is
// only injected by the isolated test harness. The app has no relay configuration yet.
internal class LoopbackRelay(val port: Int, val pin: String, val route: String, val secret: String) {
    init {
        require(port in 1..65535 && Regex("[0-9a-f]{64}").matches(pin) &&
            Regex("[0-9a-f]{32}").matches(route) && Regex("[0-9a-f]{64}").matches(secret))
    }

    fun connect(raw: Socket, readTimeout: Int): SSLSocket {
        raw.connect(InetSocketAddress(RELAY_HOST, port), 3000)
        raw.soTimeout = readTimeout
        val outer = pinnedTls(raw, RELAY_HOST, port, pin)
        try {
            outer.startHandshake()
            val request = "GET /v1/dial/$route HTTP/1.1\r\nHost: $RELAY_HOST:$port\r\n" +
                "Connection: Upgrade\r\nUpgrade: $RELAY_PROTOCOL\r\nAuthorization: Bearer $secret\r\n\r\n"
            outer.outputStream.write(request.toByteArray(Charsets.US_ASCII))
            outer.outputStream.flush()
            requireRelayUpgrade(outer.inputStream)
            return outer
        } catch (e: Exception) {
            runCatching { outer.close() }
            throw e
        }
    }
}

internal fun requireRelayUpgrade(input: InputStream) {
    val bytes = ByteArrayOutputStream()
    var suffix = 0
    // Read exactly to the boundary. Any subsequent bytes belong to the inner TLS stream.
    while (suffix != 0x0d0a0d0a) {
        if (bytes.size() >= HEADER_LIMIT) throw IOException("Relay response headers too large")
        val byte = input.read()
        if (byte !in 32..126 && byte != 13 && byte != 10 && byte != 9) throw IOException("Invalid relay response")
        bytes.write(byte)
        suffix = (suffix shl 8) or byte
    }
    val lines = bytes.toString("US-ASCII").dropLast(4).split("\r\n")
    if (lines.first() != "HTTP/1.1 101 Switching Protocols") throw IOException("Relay did not upgrade")
    val headers = mutableMapOf<String, String>()
    for (line in lines.drop(1)) {
        val index = line.indexOf(':')
        if (index < 1 || !headerName.matches(line.substring(0, index)) || '\r' in line || '\n' in line) {
            throw IOException("Invalid relay response header")
        }
        val name = line.substring(0, index).lowercase()
        if (headers.put(name, line.substring(index + 1).trim()) != null) throw IOException("Duplicate relay header")
    }
    val switches = headers["connection"]?.split(',')?.any { it.trim().equals("upgrade", ignoreCase = true) }
    if (switches != true || headers["upgrade"] != RELAY_PROTOCOL || "content-length" in headers ||
        "transfer-encoding" in headers) throw IOException("Invalid relay upgrade")
}

internal fun pinnedTls(raw: Socket, host: String, port: Int, pin: String): SSLSocket {
    val trust = object : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            throw CertificateException()
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val leaf = chain.firstOrNull() ?: throw CertificateException()
            leaf.checkValidity()
            if (MessageDigest.getInstance("SHA-256").digest(leaf.encoded).hex() != pin) {
                throw CertificateException("pin")
            }
        }
    }
    val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    val socket = context.socketFactory.createSocket(raw, host, port, true) as SSLSocket
    socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
    return socket
}
