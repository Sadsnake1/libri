package libri.core

import libri.core.audio.Adts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** ADTS headers made from an MP4 track's AudioSpecificConfig (core/audio/Adts). */
class AdtsTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun header(config: ByteArray, frameBytes: Int): ByteArray {
        val out = ByteArray(Adts.SIZE)
        Adts.of(config)!!.header(frameBytes, out)
        return out
    }

    @Test fun aacLcAt44100InStereo() {
        // Type 2, rate 4 (44,100), 2 channels; a frame of 100 bytes is 107 with its header.
        assertArrayEquals(bytes(0xFF, 0xF1, 0x50, 0x80, 0x0D, 0x7F, 0xFC), header(bytes(0x12, 0x10), 100))
    }

    @Test fun aLongFrameKeepsAllThirteenBitsOfItsLength() {
        // 6,000 bytes and the header: 6,007 = 0b1_0111_0111_0111.
        assertArrayEquals(bytes(0xFF, 0xF1, 0x50, 0x80 or 0x02, 0xEE, 0xFF, 0xFC), header(bytes(0x12, 0x10), 6000))
    }

    @Test fun monoAt22050() {
        // Type 2, rate 7 (22,050), 1 channel.
        assertArrayEquals(bytes(0xFF, 0xF1, 0x5C, 0x40, 0x01, 0x1F, 0xFC), header(bytes(0x13, 0x88), 1))
    }

    @Test fun sbrSignaledInTheConfigGivesTheCoreInTheHeader() {
        // Type 5 (SBR), core rate 7 (22,050), 2 channels, outer rate 4 (44,100), core type 2.
        assertArrayEquals(bytes(0xFF, 0xF1, 0x5C, 0x80, 0x01, 0x1F, 0xFC), header(bytes(0x2B, 0x92, 0x08, 0x00), 1))
    }

    @Test fun whatAdtsCannotSayGivesNoHeader() {
        assertNull("a rate written out, off the table", Adts.of(bytes(0x17, 0x80, 0xBB, 0x80, 0x10)))
        assertNull("channels from a program config", Adts.of(bytes(0x12, 0x00)))
        assertNull("a low-delay core (type 23)", Adts.of(bytes(0xBA, 0x10)))
        assertNull("a config cut short", Adts.of(bytes(0x12)))
        assertNull("no config", Adts.of(ByteArray(0)))
    }
}
