package dev.clawd.companion

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

private const val RELAY_PROTOCOL = "clawd-relay-v1"
private const val HEADER_LIMIT = 4096
private val headerName = Regex("[A-Za-z0-9-]+")

internal class RelayIdentityFailure : IOException("Relay identity")

private val relayDnsLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
private val relayIPv6Literal = Regex("[A-Fa-f0-9:.]+")
internal val relayFingerprint = Regex("[0-9a-f]{64}")

private fun validRelayHost(host: String): Boolean {
    if (host.isEmpty() || host.length > 253) return false
    if (':' !in host) return host.split('.').all(relayDnsLabel::matches)
    return relayIPv6Literal.matches(host) &&
        runCatching { InetAddress.getByName(host) is Inet6Address }.getOrDefault(false)
}

// Credentials must never appear in diagnostic toString() output.
internal class RelayEndpoint(val host: String, val port: Int, val pin: String, val route: String, private val secret: String) {
    init { validate() }

    fun validate() {
        require(validRelayHost(host) && port in 1..65535 && relayFingerprint.matches(pin) &&
            Regex("[0-9a-f]{32}").matches(route) && relayFingerprint.matches(secret))
    }
    fun matches(other: RelayEndpoint?) = other != null && host == other.host && port == other.port &&
        pin == other.pin && route == other.route && secret == other.secret

    val authority: String get() = if (':' in host) "[$host]:$port" else "$host:$port"

    fun connect(raw: Socket, readTimeout: Int): SSLSocket {
        raw.connect(InetSocketAddress(host, port), 3000)
        raw.soTimeout = readTimeout
        val outer = pinnedTls(raw, host, port, pin)
        try {
            outer.startHandshake()
            val request = "GET /v1/dial/$route HTTP/1.1\r\nHost: $authority\r\n" +
                "Connection: Upgrade\r\nUpgrade: $RELAY_PROTOCOL\r\nAuthorization: Bearer $secret\r\n\r\n"
            outer.outputStream.write(request.toByteArray(Charsets.US_ASCII))
            outer.outputStream.flush()
            requireRelayUpgrade(outer.inputStream)
            return outer
        } catch (e: Exception) {
            runCatching { outer.close() }
            if (generateSequence<Throwable>(e) { it.cause }.any { it is CertificateException })
                throw RelayIdentityFailure()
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
