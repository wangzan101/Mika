package com.wangzan101.mika.peers.store

import com.wangzan101.mika.settings.AesGcmKeyCipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.spec.SecretKeySpec

class IdentityVaultTest {
    @get:Rule val tmp = TemporaryFolder()

    private val key = AesGcmKeyCipher { SecretKeySpec(ByteArray(32) { 1 }, "AES") }
    private val otherKey = AesGcmKeyCipher { SecretKeySpec(ByteArray(32) { 2 }, "AES") }

    private fun file() = File(tmp.root, "peer/identity-v1.bin")

    private fun ready(state: IdentityVault.State) = (state as IdentityVault.State.Ready).identity

    @Test
    fun `首次读取生成身份并加密落盘，重开后是同一个身份`() {
        val first = ready(IdentityVault(file(), key).load())
        assertTrue(file().exists())
        val again = ready(IdentityVault(file(), key).load())
        assertEquals(first.id, again.id)
        assertArrayEquals(first.publicKey, again.publicKey)
    }

    @Test
    fun `落盘内容是密文，不含私钥原文`() {
        val identity = ready(IdentityVault(file(), key).load())
        val stored = file().readBytes()
        val secret = identity.serializeSecret()
        assertFalse(stored.toList().windowed(secret.size).any { it == secret.toList() })
        assertArrayEquals(secret, key.decrypt(stored))
    }

    @Test
    fun `解不开时报身份不可用，不换新也不动原文件`() {
        val original = ready(IdentityVault(file(), key).load())
        val before = file().readBytes()

        val state = IdentityVault(file(), otherKey).load()

        assertTrue(state is IdentityVault.State.Unreadable)
        assertArrayEquals(before, file().readBytes())
        // 密钥恢复后仍是原来的身份
        assertEquals(original.id, ready(IdentityVault(file(), key).load()).id)
    }

    @Test
    fun `解不开的结果不缓存，下次读取可以恢复`() {
        ready(IdentityVault(file(), key).load())
        var useWrongKey = true
        val flaky = AesGcmKeyCipher { SecretKeySpec(ByteArray(32) { if (useWrongKey) 2 else 1 }, "AES") }
        val vault = IdentityVault(file(), flaky)
        assertTrue(vault.load() is IdentityVault.State.Unreadable)
        useWrongKey = false
        assertTrue(vault.load() is IdentityVault.State.Ready)
    }

    @Test
    fun `重置时旧文件改名留底，生成新身份`() {
        val old = ready(IdentityVault(file(), key).load())
        val vault = IdentityVault(file(), otherKey)
        assertTrue(vault.load() is IdentityVault.State.Unreadable)

        val fresh = vault.reset()

        assertNotEquals(old.id, fresh.id)
        assertEquals(fresh.id, ready(IdentityVault(file(), otherKey).load()).id)
        val kept = file().parentFile!!.listFiles()!!.filter { it.name.startsWith("identity-v1.bin.corrupt-") }
        assertEquals(1, kept.size)
        assertEquals(old.id, ready(IdentityVault(kept.single(), key).load()).id)
    }
}
