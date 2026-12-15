package com.mkbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.IOException
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.file.Path
import java.util.logging.Logger

// Raised on every change that an older plugin or bot couldn't understand.
private const val PROTOCOL_VERSION = 1
private const val RECONNECT_MILLIS = 5_000L

// Connection to CuboidsBot: one JSON message per line over a unix socket, reconnecting until closed.
class BotConnection(
    private val socket: Path,
    private val logger: Logger,
    private val onMessage: (JsonObject) -> Unit,
) : AutoCloseable {
    private val thread = Thread(::run, "MkBridge-Bot").apply { isDaemon = true }

    @Volatile
    private var channel: SocketChannel? = null

    @Volatile
    private var closed = false

    // Only touched on the connection thread.
    private var failureReported = false

    fun start() = thread.start()

    // While the bot is down, messages are dropped.
    fun send(message: JsonObject) {
        val current = channel ?: return
        val bytes = ByteBuffer.wrap("$message\n".toByteArray(Charsets.UTF_8))
        try {
            synchronized(this) {
                while (bytes.hasRemaining()) current.write(bytes)
            }
        } catch (_: IOException) {
            // The reading thread notices the broken connection and reconnects.
        }
    }

    override fun close() {
        closed = true
        channel?.close()
        thread.interrupt()
    }

    private fun run() {
        try {
            while (!closed) {
                try {
                    SocketChannel.open(UnixDomainSocketAddress.of(socket)).use(::serve)
                } catch (e: IOException) {
                    if (!closed) reportFailure(e)
                }
                Thread.sleep(RECONNECT_MILLIS)
            }
        } catch (_: InterruptedException) {
            // Closed while waiting to reconnect.
        }
    }

    private fun serve(opened: SocketChannel) {
        channel = opened
        failureReported = false
        logger.info("Połączono z CuboidsBot.")
        try {
            send(botMessage("hello") { addProperty("protocol", PROTOCOL_VERSION) })
            Channels.newReader(opened, Charsets.UTF_8).buffered().forEachLine(::receive)
        } finally {
            channel = null
        }
        if (!closed) logger.warning("CuboidsBot zakończył połączenie.")
    }

    // Retries come every few seconds, so one warning is enough until the bot is back.
    private fun reportFailure(e: IOException) {
        if (failureReported) return
        failureReported = true
        logger.warning("Brak połączenia z CuboidsBot ($socket): ${e.message ?: e.javaClass.simpleName}")
    }

    private fun receive(line: String) {
        val message = try {
            JsonParser.parseString(line) as? JsonObject
        } catch (_: JsonParseException) {
            null
        }
        if (message == null) {
            logger.warning("Błędna wiadomość od CuboidsBot: $line")
            return
        }
        onMessage(message)
    }
}

internal fun botMessage(type: String, fill: JsonObject.() -> Unit = {}): JsonObject =
    JsonObject().apply {
        addProperty("type", type)
        fill()
    }
