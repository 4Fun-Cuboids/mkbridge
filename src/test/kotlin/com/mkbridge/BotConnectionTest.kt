package com.mkbridge

import com.google.gson.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.logging.Logger

class BotConnectionTest {
    @Test
    fun saysHelloAndReceivesMessages(@TempDir dir: Path) {
        val socket = dir.resolve("bridge.sock")
        val received = LinkedBlockingQueue<JsonObject>()
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
            server.bind(UnixDomainSocketAddress.of(socket))
            BotConnection(socket, Logger.getAnonymousLogger(), received::add).use { connection ->
                connection.start()
                server.accept().use { bot ->
                    val hello = Channels.newReader(bot, Charsets.UTF_8).buffered().readLine()
                    assertEquals("""{"type":"hello","protocol":1}""", hello)

                    val writer = Channels.newWriter(bot, Charsets.UTF_8)
                    writer.write("{\"type\":\"refresh\"}\n")
                    writer.flush()
                    assertEquals("refresh", received.poll(5, TimeUnit.SECONDS)?.get("type")?.asString)
                }
            }
        }
    }
}
