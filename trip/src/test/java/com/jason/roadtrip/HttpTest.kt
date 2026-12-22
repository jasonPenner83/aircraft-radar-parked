package com.jason.roadtrip

import com.jason.roadtrip.net.Http
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread

class HttpTest {
    /** Answers one request with [reply], which gets the raw output stream. */
    private fun server(reply: (java.io.OutputStream) -> Unit): String {
        val s = ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            runCatching {
                s.accept().use { c ->
                    c.getInputStream().read(ByteArray(4096))
                    reply(c.getOutputStream())
                }
            }
            s.close()
        }
        return "http://127.0.0.1:${s.localPort}/"
    }

    @Test fun aServerThatDripsBytesIsGivenUpOn() {
        val url = server { o ->
            o.write("HTTP/1.1 200 OK\r\nContent-Length: 100000\r\n\r\n".toByteArray())
            while (true) { // a byte now and then keeps resetting the socket's own timeout
                o.write(65); o.flush(); Thread.sleep(100)
            }
        }
        val t = System.nanoTime()
        val e = assertThrows(IOException::class.java) { Http.bytes(url, readMs = 500, totalMs = 1500) }
        assertTrue(e.message!!.contains("too slow"))
        assertTrue((System.nanoTime() - t) / 1e9 < 4)
    }

    @Test fun answersAndErrorsComeThrough() {
        assertEquals("hi", Http.get(server { it.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi".toByteArray()) }))
        val bad = server { it.write("HTTP/1.1 429 Slow Down\r\nContent-Length: 4\r\n\r\nbusy".toByteArray()) }
        val e = assertThrows(Http.Status::class.java) { Http.get(bad) }
        assertEquals(429, e.code)
        assertEquals("busy", e.body)
    }
}
