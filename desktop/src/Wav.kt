import java.io.File
import java.io.RandomAccessFile

/**
 * Minimal WAV reader/writer for the analysis tools: reads PCM 16-bit and
 * IEEE float 32-bit (mono or multi-channel, mixed down), writes 16-bit mono.
 */
object Wav {

    class WavData(val samples: DoubleArray, val sampleRate: Int) {
        val seconds: Double get() = samples.size.toDouble() / sampleRate
    }

    fun read(file: File): WavData {
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(12)
            raf.readFully(header)
            require(String(header, 0, 4) == "RIFF" && String(header, 8, 4) == "WAVE") {
                "not a RIFF/WAVE file: ${file.name}"
            }
            var format = 0
            var channels = 0
            var sampleRate = 0
            var bitsPerSample = 0
            var data: ByteArray? = null

            while (raf.filePointer < raf.length() - 8) {
                val id = ByteArray(4)
                val sizeBytes = ByteArray(4)
                raf.readFully(id)
                raf.readFully(sizeBytes)
                var size = leInt(sizeBytes)
                when (String(id)) {
                    "fmt " -> {
                        val fmt = ByteArray(size)
                        raf.readFully(fmt)
                        format = leShort(fmt, 0)
                        if (format == 0xFFFE && size >= 40) format = leShort(fmt, 24) // WAVE_FORMAT_EXTENSIBLE
                        channels = leShort(fmt, 2)
                        sampleRate = leInt(fmt, 4)
                        bitsPerSample = leShort(fmt, 14)
                    }
                    "data" -> {
                        val available = (raf.length() - raf.filePointer).toInt()
                        val take = minOf(size, available)
                        data = ByteArray(take)
                        raf.readFully(data!!)
                        if (take < size) raf.seek(raf.length())
                    }
                    else -> raf.seek(raf.filePointer + size + (size and 1)) // skip odd-byte padding too
                }
                if (size and 1 == 1 && String(id) != "data") size++ // word alignment
            }
            val d = data ?: error("no data chunk in ${file.name}")
            require(format == 1 || format == 3) { "unsupported WAV format tag $format (need PCM or float)" }
            require(channels >= 1) { "zero channels?" }

            val frameBytes = channels * (bitsPerSample / 8)
            require(frameBytes > 0 && d.size % frameBytes == 0) {
                "odd data size ${d.size} for $channels ch x $bitsPerSample bit"
            }
            val frames = d.size / frameBytes
            val out = DoubleArray(frames)
            for (i in 0 until frames) {
                var acc = 0.0
                for (c in 0 until channels) {
                    val off = i * frameBytes + c * (bitsPerSample / 8)
                    acc += when {
                        format == 1 && bitsPerSample == 16 ->
                            ((d[off].toInt() and 0xFF) or (d[off + 1].toInt() shl 8)).toShort() / 32768.0
                        format == 3 && bitsPerSample == 32 ->
                            Float.fromBits(
                                (d[off].toInt() and 0xFF) or
                                    ((d[off + 1].toInt() and 0xFF) shl 8) or
                                    ((d[off + 2].toInt() and 0xFF) shl 16) or
                                    (d[off + 3].toInt() shl 24)
                            ).toDouble()
                        else -> error("unsupported: format $format, $bitsPerSample bits")
                    }
                }
                out[i] = acc / channels
            }
            return WavData(out, sampleRate)
        }
    }

    fun write(file: File, samples: DoubleArray, sampleRate: Int) {
        val dataSize = samples.size * 2
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(0)
            raf.writeBytes("RIFF")
            raf.write(leBytes(36 + dataSize))
            raf.writeBytes("WAVE")
            raf.writeBytes("fmt ")
            raf.write(leBytes(16))
            raf.write(leShort2(1))            // PCM
            raf.write(leShort2(1))            // mono
            raf.write(leBytes(sampleRate))
            raf.write(leBytes(sampleRate * 2))
            raf.write(leShort2(2))            // block align
            raf.write(leShort2(16))            // bits
            raf.writeBytes("data")
            raf.write(leBytes(dataSize))
            for (s in samples) {
                val v = (s * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
                raf.write(v.toInt() and 0xFF)
                raf.write(v.toInt() shr 8 and 0xFF)
            }
        }
    }

    private fun leInt(b: ByteArray, off: Int = 0) = (b[off].toInt() and 0xFF) or
        ((b[off + 1].toInt() and 0xFF) shl 8) or
        ((b[off + 2].toInt() and 0xFF) shl 16) or
        (b[off + 3].toInt() shl 24)

    private fun leShort(b: ByteArray, off: Int) =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt()) shl 8)

    private fun leBytes(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    private fun leShort2(v: Int): ByteArray =
        byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
}
