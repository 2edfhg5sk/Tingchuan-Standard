package btm.m.auraplayer.playback

import org.junit.Assert.*
import org.junit.Test

class CastFormat71Test {
    @Test fun providerAliasesAndExtensionsDescribeRealContainers() {
        assertEquals("audio/mp4",localCastMime("audio/m4a",null))
        assertEquals("audio/aac",localCastMime("audio/aac",null))
        assertEquals("audio/aac",localCastMime(null,"mix.AAC"))
        assertEquals("audio/aiff",localCastMime("audio/x-aiff",null))
        assertEquals("audio/x-ms-wma",localCastMime(null,"track.WMA"))
        assertNull(localCastMime("video/mp4","track.m4a"))
        assertNull(localCastMime(null,"452"))
    }
    @Test fun distinguishesAacFromAlacAndNeverAssumesReceiverSupportsLossless() {
        val plain=CastCapabilities.parse("http-get:*:audio/x-m4a:*,http-get:*:audio/x-wav:*")
        val apple=CastCapabilities.parse("http-get:*:audio/mp4:DLNA.ORG_PN=ALAC")
        val aac=CastFormat.identify("audio/mp4a-latm","video/mp4","sample.m4a")!!
        val alac=CastFormat.identify("audio/alac","audio/mp4","sample.m4a")!!
        assertFalse(plain.alac)
        assertTrue(apple.alac)
        assertEquals("audio/mp4",aac.mime)
        assertFalse(aac.sendWave(CastEncoding.AUTO,plain))
        assertTrue(alac.sendWave(CastEncoding.AUTO,plain))
        assertFalse(alac.sendWave(CastEncoding.AUTO,apple))
        assertFalse(alac.sendWave(CastEncoding.ORIGINAL,plain))
        assertEquals("audio/aac",CastFormat.identify("audio/mp4a-latm",null,"sample.aac")?.mime)
        assertTrue(CastFormat.identify("audio/raw",null,"217")!!.sendWave(CastEncoding.AUTO,plain))
        assertFalse(CastFormat.identify("audio/raw","audio/x-wav","217")!!.sendWave(CastEncoding.AUTO,plain))
        assertTrue(CastFormat.identify("audio/raw","audio/x-wav","217")!!.sendWave(CastEncoding.WAVE,plain))
        assertNull(CastFormat.identify("video/avc",null,"sample.mp4"))
        assertFalse(CastCapabilities.parse("rtsp-rtp-udp:*:audio/alac:*,http-get:*:audio/*:*").known)
    }
    @Test fun oneCompatibleRetryCoversHighResolutionWave() {
        assertEquals(44100,compatibleRate(88200));assertEquals(44100,compatibleRate(176400))
        assertEquals(48000,compatibleRate(96000));assertEquals(48000,compatibleRate(192000))
        assertFalse(needsCompatibleRetry("audio/wav",16,44100,2))
        assertFalse(needsCompatibleRetry("audio/wav",16,48000,1))
        assertTrue(needsCompatibleRetry("audio/wav",24,44100,2))
        assertTrue(needsCompatibleRetry("audio/wav",16,48000,6))
        assertTrue(needsCompatibleRetry("audio/wav",16,96000,2))
        assertTrue(needsCompatibleRetry("audio/mp4",16,44100,2))
    }
    @Test fun convertsBigEndianPcmAndSaturatesFloatsInSmallBlocks() {
        fun samples(buf:java.nio.ByteBuffer,encoding:Int,channels:Int,bits:Int):ByteArray {
            val out=java.io.ByteArrayOutputStream();val scratch=ByteArray(6)
            WaveSamples.write(buf,encoding,channels,bits,scratch){out.write(scratch,0,it)}
            assertEquals(0,buf.remaining())
            return out.toByteArray()
        }
        val block=java.nio.ByteBuffer.wrap(byteArrayOf(0x7f,-1,-1,-128,0,0))
        assertArrayEquals(byteArrayOf(-1,-1,127,0,0,-128),samples(block,androidx.media3.common.C.ENCODING_PCM_24BIT_BIG_ENDIAN,2,24))
        val f=java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(-1.1f).putFloat(0f).putFloat(.5f).putFloat(2f)
        f.flip()
        assertArrayEquals(byteArrayOf(0,-128,0,0,0,64,-1,127),samples(f,androidx.media3.common.C.ENCODING_PCM_FLOAT,2,16))
        assertArrayEquals(ByteArray(4),samples(java.nio.ByteBuffer.wrap(ByteArray(12)),androidx.media3.common.C.ENCODING_PCM_16BIT,6,16))
    }
}
