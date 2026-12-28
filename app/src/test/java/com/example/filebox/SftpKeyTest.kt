package com.example.filebox

import com.example.filebox.remote.RemoteConn
import com.example.filebox.remote.RemoteException
import com.example.filebox.remote.RemoteFsFactory
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class SftpKeyTest {

    private fun keyPem(type: Int): String {
        val kp = KeyPair.genKeyPair(JSch(), type, 2048)
        val out = ByteArrayOutputStream()
        kp.writePrivateKey(out)
        return out.toString("UTF-8")
    }

    private fun openError(key: String): String {
        val c = RemoteConn()
        c.id = "test"
        c.protocol = RemoteConn.PROTO_SFTP
        c.host = "127.0.0.1"
        c.port = 1
        c.privateKey = key
        return try {
            val fs = RemoteFsFactory.open(c)
            fs.close()
            ""
        } catch (e: RemoteException) {
            e.message ?: ""
        }
    }

    @Test
    fun validPrivateKeyReachesConnectStage() {
        val pem = keyPem(KeyPair.RSA)
        assertTrue(pem.contains("BEGIN RSA PRIVATE KEY"))
        val msg = openError(pem)
        // 私钥已被 JSch 接受，失败发生在连 127.0.0.1:1（拒绝连接），而不是密钥格式错误
        assertFalse("私钥应被接受: $msg", msg.contains("私钥格式无效"))
        assertTrue("应是连接阶段失败: $msg", msg.contains("无法连接") || msg.contains("连接超时") || msg.contains("服务器"))
    }

    @Test
    fun publicKeyAndGarbageAreRejectedWithChineseHints() {
        val pub = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA test@host"
        val pubMsg = openError(pub)
        assertTrue("公钥提示: $pubMsg", pubMsg.contains("公钥"))

        val badMsg = openError("not a private key")
        assertTrue("坏密钥提示: $badMsg", badMsg.contains("私钥格式无效"))
    }
}
