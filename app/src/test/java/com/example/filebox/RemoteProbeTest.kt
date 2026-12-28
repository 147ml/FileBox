package com.example.filebox

import com.example.filebox.remote.RemoteConn
import com.example.filebox.ui.RemoteProbe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

class RemoteProbeTest {

    private class TestServer(private val handler: (Socket) -> Unit) : Closeable {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        @Volatile private var running = true

        init {
            Thread {
                while (running) {
                    val s = try {
                        server.accept()
                    } catch (e: Exception) {
                        if (!running) break
                        continue
                    }
                    Thread {
                        try {
                            handler(s)
                        } catch (_: Exception) {
                        } finally {
                            runCatching { s.close() }
                        }
                    }.apply {
                        isDaemon = true
                        start()
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
        }

        override fun close() {
            running = false
            runCatching { server.close() }
        }
    }

    private fun banner(bytes: String): (Socket) -> Unit = { s ->
        s.getOutputStream().write(bytes.toByteArray(Charsets.US_ASCII))
        s.getOutputStream().flush()
    }

    private fun httpDav(code: Int): (Socket) -> Unit = { s ->
        s.soTimeout = 300
        val buf = ByteArray(4096)
        val n = try {
            s.getInputStream().read(buf)
        } catch (e: Exception) {
            -1
        }
        if (n > 0) {
            val head = String(buf, 0, n, Charsets.US_ASCII)
            if (head.startsWith("PROPFIND")) {
                val resp = "HTTP/1.1 $code Test\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                try {
                    s.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                    s.getOutputStream().flush()
                } catch (_: Exception) {
                }
            }
        }
    }

    @Test
    fun detectsSshAndFtpBannersOnExplicitPort() = runBlocking {
        TestServer(banner("SSH-2.0-OpenSSH_9.0\r\n")).use { srv ->
            val r = RemoteProbe.detect("127.0.0.1", srv.port)
            assertNotNull(r)
            assertEquals(RemoteConn.PROTO_SFTP, r!!.protocol)
            assertEquals(srv.port, r.port)
            assertTrue(r.needsAuth)
        }
        TestServer(banner("220 (vsFTPd 3.0)\r\n")).use { srv ->
            val r = RemoteProbe.detect("127.0.0.1", srv.port)
            assertNotNull(r)
            assertEquals(RemoteConn.PROTO_FTP, r!!.protocol)
            assertEquals(srv.port, r.port)
            assertTrue(r.needsAuth)
        }
    }

    @Test
    fun detectsWebdavByPropfindStatus() = runBlocking {
        TestServer(httpDav(207)).use { srv ->
            val r = RemoteProbe.detect("127.0.0.1", srv.port)
            assertNotNull(r)
            assertEquals(RemoteConn.PROTO_WEBDAV, r!!.protocol)
            assertEquals(srv.port, r.port)
            assertEquals(false, r.https)
            assertEquals(false, r.needsAuth)
        }
        TestServer(httpDav(401)).use { srv ->
            val r = RemoteProbe.detect("127.0.0.1", srv.port)
            assertNotNull(r)
            assertEquals(RemoteConn.PROTO_WEBDAV, r!!.protocol)
            assertEquals(true, r.needsAuth)
        }
    }

    @Test
    fun noServiceReturnsNull() = runBlocking {
        TestServer { s -> s.close() }.use { srv ->
            val r = RemoteProbe.detect("127.0.0.1", srv.port)
            assertNull(r)
        }
    }
}
