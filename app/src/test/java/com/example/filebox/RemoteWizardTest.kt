package com.example.filebox

import com.example.filebox.remote.RemoteConn
import com.example.filebox.ui.RemoteInputParser
import com.example.filebox.ui.RemoteParsedInput
import com.example.filebox.ui.buildConnectionString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteWizardTest {

    private fun addr(raw: String): RemoteParsedInput.Address {
        val r = RemoteInputParser.parse(raw)
        assertTrue("应解析为地址: $raw -> $r", r is RemoteParsedInput.Address)
        return r as RemoteParsedInput.Address
    }

    @Test
    fun parseSchemeUrls() {
        addr("ftp://192.168.1.10").let {
            assertEquals(RemoteConn.PROTO_FTP, it.protocol)
            assertEquals("192.168.1.10", it.host)
            assertEquals(21, it.port)
            assertEquals("/", it.path)
            assertEquals(false, it.https)
            assertEquals(false, it.hasCredentials)
        }
        addr("sftp://u%40x:p%3Aw@nas.local:2222/srv/%E4%B8%AD%E6%96%87").let {
            assertEquals(RemoteConn.PROTO_SFTP, it.protocol)
            assertEquals("u@x", it.user)
            assertEquals("p:w", it.password)
            assertEquals("nas.local", it.host)
            assertEquals(2222, it.port)
            assertEquals("/srv/中文", it.path)
            assertEquals(true, it.hasCredentials)
        }
        addr("webdav://host/a b").let {
            assertEquals(RemoteConn.PROTO_WEBDAV, it.protocol)
            assertEquals(80, it.port)
            assertEquals(false, it.https)
            assertEquals("/a b", it.path)
        }
        addr("webdavs://host/dav").let {
            assertEquals(RemoteConn.PROTO_WEBDAV, it.protocol)
            assertEquals(443, it.port)
            assertEquals(true, it.https)
            assertEquals("/dav", it.path)
        }
        addr("https://host:8443/x").let {
            assertEquals(RemoteConn.PROTO_WEBDAV, it.protocol)
            assertEquals(8443, it.port)
            assertEquals(true, it.https)
        }
        addr("http://host/webdav").let {
            assertEquals(RemoteConn.PROTO_WEBDAV, it.protocol)
            assertEquals(80, it.port)
            assertEquals(false, it.https)
        }
        addr("ssh://root@host").let {
            assertEquals(RemoteConn.PROTO_SFTP, it.protocol)
            assertEquals("root", it.user)
            assertEquals(22, it.port)
            assertEquals(false, it.hasCredentials)
        }
    }

    @Test
    fun parseNoSchemeInputs() {
        addr("user:pass@192.168.1.10").let {
            assertEquals(null, it.protocol)
            assertEquals("user", it.user)
            assertEquals("pass", it.password)
            assertEquals("192.168.1.10", it.host)
            assertEquals(null, it.port)
            assertEquals(true, it.hasCredentials)
        }
        addr("user:pass@192.168.1.10:2121/pub/目录").let {
            assertEquals("192.168.1.10", it.host)
            assertEquals(2121, it.port)
            assertEquals("/pub/目录", it.path)
        }
        addr("192.168.1.10:2121").let {
            assertEquals("192.168.1.10", it.host)
            assertEquals(2121, it.port)
            assertEquals(null, it.protocol)
        }
        addr("nas.local").let {
            assertEquals("nas.local", it.host)
            assertEquals(null, it.port)
            assertEquals("/", it.path)
        }
        addr("[::1]:2222").let {
            assertEquals("::1", it.host)
            assertEquals(2222, it.port)
        }
        addr("::1").let {
            assertEquals("::1", it.host)
            assertEquals(null, it.port)
        }
    }

    @Test
    fun parseKeysAndInvalid() {
        val pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----"
        assertTrue(RemoteInputParser.parse(pem) is RemoteParsedInput.PrivateKey)
        val ssh = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA test@host"
        assertTrue(RemoteInputParser.parse(ssh) is RemoteParsedInput.PrivateKey)
        assertTrue(RemoteInputParser.parse("") is RemoteParsedInput.Invalid)
        assertTrue(RemoteInputParser.parse("   ") is RemoteParsedInput.Invalid)
        assertTrue(RemoteInputParser.parse("gopher://host") is RemoteParsedInput.Invalid)
        assertTrue(RemoteInputParser.parse("host:99999") is RemoteParsedInput.Invalid)
        assertTrue(RemoteInputParser.parse("host:abc") is RemoteParsedInput.Invalid)
        assertTrue(RemoteInputParser.parse("line1\nline2") is RemoteParsedInput.Invalid)
    }

    @Test
    fun connectionStringRoundTrip() {
        val c = RemoteConn()
        c.protocol = RemoteConn.PROTO_SFTP
        c.host = "192.168.1.10"
        c.port = 22
        c.user = "u@x"
        c.password = "p:w/中 文"
        c.path = "/srv/中文 目录"
        val s = buildConnectionString(c)
        assertEquals("sftp://u%40x:p%3Aw%2F%E4%B8%AD%20%E6%96%87@192.168.1.10:22/srv/%E4%B8%AD%E6%96%87%20%E7%9B%AE%E5%BD%95", s)
        val p = addr(s)
        assertEquals(RemoteConn.PROTO_SFTP, p.protocol)
        assertEquals(c.host, p.host)
        assertEquals(c.port, p.port)
        assertEquals(c.user, p.user)
        assertEquals(c.password, p.password)
        assertEquals(c.path, p.path)

        val d = RemoteConn()
        d.protocol = RemoteConn.PROTO_FTP
        d.host = "nas.local"
        d.port = 21
        d.path = "/"
        assertEquals("ftp://nas.local:21/", buildConnectionString(d))
        d.protocol = RemoteConn.PROTO_WEBDAV
        d.https = true
        d.port = 443
        d.user = "admin"
        d.password = "secret"
        d.path = "/dav"
        assertEquals("webdavs://admin:secret@nas.local:443/dav", buildConnectionString(d))
        val w = addr("webdavs://admin:secret@nas.local:443/dav")
        assertEquals(true, w.https)
        assertEquals(RemoteConn.PROTO_WEBDAV, w.protocol)
        assertEquals(443, w.port)
        assertEquals("/dav", w.path)
        assertEquals("admin", w.user)
        assertEquals("secret", w.password)
    }
}
