package com.pawnai.reader.core

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.After
import org.junit.Test

class KeysTest {
    private val quick = Cost(1024, 1, 1)
    private val pass = "correct horse battery".toCharArray()
    private val dir: File = Files.createTempDirectory("vault").toFile()

    private class FakeHardware : HardwareKey {
        private val key = Crypto.bytes(32)
        override fun seal(plain: ByteArray) = Crypto.seal(key, plain, ByteArray(0))
        override fun open(sealed: ByteArray) = Crypto.open(key, sealed, ByteArray(0))
    }

    @After fun clean() { dir.deleteRecursively() }

    @Test fun `argon2id matches the reference vector`() {
        // argon2 reference implementation, test.c: version 0x13, t=2, m=2^16, p=1.
        val out = Crypto.argon2("password".toCharArray(), "somesalt".toByteArray(), Cost(65536, 2, 1))
        assertThat(out.joinToString("") { "%02x".format(it) }).isEqualTo("09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7")
    }

    @Test fun `the passphrase and the device are both needed`() {
        val hw = FakeHardware()
        val (file, key) = KeyFile.create(pass, hw, quick)
        val again = KeyFile.parse(file.toJson())!!
        assertThat(again.open(pass, hw).raw).isEqualTo(key.raw)
        assertThatThrownBy { again.open("correct horse batterz".toCharArray(), hw) }.isInstanceOf(WrongSecret::class.java)
        assertThatThrownBy { again.open(pass, FakeHardware()) }.isInstanceOf(VaultBroken::class.java)
        assertThatThrownBy { again.open(pass, null) }.isInstanceOf(VaultBroken::class.java)
    }

    @Test fun `without a key store the passphrase is enough, and the file says so`() {
        val (file, key) = KeyFile.create(pass, null, quick)
        assertThat(file.hardware).isFalse()
        assertThat(KeyFile.parse(file.toJson())!!.open(pass, null).raw).isEqualTo(key.raw)
    }

    @Test fun `a cheaper cost cannot be forced on the key file`() {
        val (file, _) = KeyFile.create(pass, null, Cost(2048, 1, 1))
        val forged = KeyFile.parse(file.toJson().replace("\"m\":2048", "\"m\":1024"))!!
        assertThatThrownBy { forged.open(pass, null) }.isInstanceOf(WrongSecret::class.java)
        assertThat(KeyFile.parse("{\"v\":1,\"m\":99999999,\"t\":1,\"p\":1,\"salt\":\"\",\"key\":\"\"}")).isNull()
        assertThat(KeyFile.parse("junk")).isNull()
    }

    @Test fun `a new passphrase opens the same vault`() {
        val (_, key) = KeyFile.create(pass, null, quick)
        val next = KeyFile.seal(key, "another passphrase".toCharArray(), null, quick)
        assertThat(next.open("another passphrase".toCharArray(), null).raw).isEqualTo(key.raw)
        assertThatThrownBy { KeyFile.create("short".toCharArray(), null, quick) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun `too many wrong PINs forget the key`() {
        val (_, key) = KeyFile.create(pass, null, quick)
        val lock = PinLock("493817".toCharArray(), key, FakeHardware(), quick, tries = 5)
        repeat(4) { assertThatThrownBy { lock.open("000001".toCharArray()) }.isInstanceOf(WrongSecret::class.java) }
        assertThat(lock.open("493817".toCharArray()).raw).isEqualTo(key.raw)
        assertThat(lock.left).isEqualTo(5)
        repeat(5) { assertThatThrownBy { lock.open("000001".toCharArray()) }.isInstanceOf(WrongSecret::class.java) }
        assertThat(lock.alive).isFalse()
        assertThatThrownBy { lock.open("493817".toCharArray()) }.isInstanceOf(WrongSecret::class.java)
    }

    @Test fun `the number of tries can be changed and starts at ten`() {
        val (_, key) = KeyFile.create(pass, null, quick)
        val lock = PinLock("493817".toCharArray(), key, FakeHardware(), quick)
        fun wrong(n: Int) = repeat(n) { assertThatThrownBy { lock.open("000001".toCharArray()) }.isInstanceOf(WrongSecret::class.java) }
        wrong(9)
        assertThat(lock.left).isEqualTo(1)
        lock.forgive()
        assertThat(lock.left).isEqualTo(10)
        lock.tries = 3
        wrong(3)
        assertThat(lock.alive).isFalse()
        // Neither brings a forgotten key back.
        lock.tries = 20
        lock.forgive()
        assertThat(lock.left).isZero()
    }

    @Test fun `a finger opens the same vault, and nothing after forgetting`() {
        val (_, key) = KeyFile.create(pass, null, quick)
        val hw = FakeHardware()
        val lock = FingerLock(key, hw::seal)
        assertThat(lock.open(hw::open).raw).isEqualTo(key.raw)
        assertThatThrownBy { lock.open { throw IllegalStateException("no finger") } }.isInstanceOf(WrongSecret::class.java)
        assertThatThrownBy { lock.open { ByteArray(4) } }.isInstanceOf(WrongSecret::class.java)
        assertThat(lock.alive).isTrue()
        lock.forget()
        assertThatThrownBy { lock.open(hw::open) }.isInstanceOf(WrongSecret::class.java)
    }

    @Test fun `weak PINs are refused`() {
        for (p in listOf("12345", "123456", "987654", "111111", "121212", "12a456")) assertThat(PinLock.problem(p.toCharArray())).describedAs(p).isNotNull()
        assertThat(PinLock.problem("493817".toCharArray())).isNull()
    }

    @Test fun `the parts of the key differ`() {
        val key = VaultKey(ByteArray(32))
        assertThat(key.database).isNotEqualTo(key.files).hasSize(32)
    }

    // ── files ──

    private val data = ByteArray(300_000) { (it * 31 % 251).toByte() }

    @Test fun `files are sealed, seekable and tied to their item`() {
        val files = VaultFiles(dir, ByteArray(32) { 7 })
        val name = files.write("item-1", ByteArrayInputStream(data))
        assertThat(files.read("item-1", name)).isEqualTo(data)
        assertThat(String(files.file(name).readBytes(), Charsets.ISO_8859_1)).doesNotContain(String(data.copyOfRange(0, 32), Charsets.ISO_8859_1))
        files.channel("item-1", name).use { ch ->
            assertThat(ch.size()).isEqualTo(300_000L)
            ch.position(200_000)
            val buf = ByteBuffer.allocate(16)
            while (buf.hasRemaining() && ch.read(buf) >= 0) Unit
            assertThat(buf.array()).isEqualTo(data.copyOfRange(200_000, 200_016))
        }
        assertThatThrownBy { files.read("item-2", name) }.isInstanceOf(IOException::class.java)
    }

    @Test fun `a changed or shortened file is refused`() {
        val files = VaultFiles(dir, ByteArray(32) { 7 })
        val name = files.write("i", ByteArrayInputStream(data))
        val raw = files.file(name).readBytes()
        files.file(name).writeBytes(raw.copyOf().also { it[150_000] = (it[150_000] + 1).toByte() })
        assertThatThrownBy { files.read("i", name) }.isInstanceOf(IOException::class.java)
        files.file(name).writeBytes(raw.copyOf(1 shl 17))
        assertThatThrownBy { files.read("i", name) }.isInstanceOf(IOException::class.java)
    }

    @Test fun `a failed download leaves nothing`() {
        val files = VaultFiles(dir, ByteArray(32))
        val broken = object : java.io.InputStream() { var n = 0; override fun read(): Int = if (n++ < 100_000) 1 else throw IOException("cut") }
        assertThatThrownBy { files.write("i", broken) }.isInstanceOf(IOException::class.java)
        assertThat(dir.listFiles()).isEmpty()
        val name = files.write("i", ByteArrayInputStream(data))
        files.sweep(emptySet())
        assertThat(files.file(name).exists()).isFalse()
        assertThatThrownBy { files.file("../../x") }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
