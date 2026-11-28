package com.sunwenqing.plainpad

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BinaryDetectionTest {

    @Test
    fun plainTextIsNotBinary() {
        assertFalse(EditorFileIO.isBinary("PlainPad 纯文本\n第二行".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun nulBytesAreBinary() {
        assertTrue(EditorFileIO.isBinary(byteArrayOf(0x50, 0x4B, 0x00, 0x04, 0x01)))
    }

    @Test
    fun controlHeavyDataIsBinary() {
        val data = ByteArray(100) { if (it % 2 == 0) 0x01 else 0x02 }
        assertTrue(EditorFileIO.isBinary(data))
    }

    @Test
    fun utf16WithBomIsText() {
        val data = byteArrayOf(
            0xFF.toByte(), 0xFE.toByte(),
            0x41, 0x00, 0x42, 0x00
        )
        assertFalse(EditorFileIO.isBinary(data))
    }

    @Test
    fun emptyIsNotBinary() {
        assertFalse(EditorFileIO.isBinary(ByteArray(0)))
    }
}
