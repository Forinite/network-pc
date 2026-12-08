package com.network.app

import java.awt.Toolkit
import javax.sound.sampled.*

/**
 * Microphone and speakers for calls on the PC. Calls run at 16 kHz mono; if the sound card won't open at 16 kHz it is opened at
 * 48 kHz and converted (every 3rd sample in, each sample 3 times out).
 */
object PcAudio : CallAudio {
    @Volatile private var mic: TargetDataLine? = null
    @Volatile private var spk: SourceDataLine? = null
    private var spkScale = 1

    private fun fmt(rate: Int) = AudioFormat(rate.toFloat(), 16, 1, true, false)
    private fun openMic(): Pair<TargetDataLine, Int>? {
        for (r in intArrayOf(16000, 48000)) try {
            val l = AudioSystem.getTargetDataLine(fmt(r)); l.open(fmt(r), r / 5); return l to r / 16000
        } catch (_: Exception) {}
        return null
    }

    override fun startMic(onFrame: (ShortArray) -> Unit): Boolean {
        stopMic()
        val (line, scale) = openMic() ?: return false
        line.start(); mic = line
        Thread({
            val raw = ByteArray(Mesh.FRAME * 2 * scale)
            try {
                while (mic === line) {
                    var n = 0
                    while (n < raw.size && mic === line) { val k = line.read(raw, n, raw.size - n); if (k <= 0) break; n += k }
                    if (mic !== line) break
                    val out = ShortArray(Mesh.FRAME) { i -> val j = i * scale * 2; ((raw[j + 1].toInt() shl 8) or (raw[j].toInt() and 0xFF)).toShort() }
                    onFrame(out)
                }
            } catch (_: Exception) {}
        }, "call-mic").apply { isDaemon = true; start() }
        return true
    }
    override fun stopMic() { val l = mic; mic = null; try { l?.stop(); l?.close() } catch (_: Exception) {} }

    override fun openSpeaker(): Boolean {
        for (r in intArrayOf(16000, 48000)) try {
            val l = AudioSystem.getSourceDataLine(fmt(r)); l.open(fmt(r), r / 4); l.start(); spk = l; spkScale = r / 16000; return true
        } catch (_: Exception) {}
        return false
    }
    override fun play(pcm: ShortArray) {
        val l = spk ?: return; val sc = spkScale
        val b = ByteArray(pcm.size * 2 * sc); var p = 0
        for (v in pcm) repeat(sc) { b[p++] = v.toByte(); b[p++] = (v.toInt() shr 8).toByte() }
        l.write(b, 0, b.size)
    }
    override fun closeSpeaker() { val l = spk; spk = null; try { l?.stop(); l?.close() } catch (_: Exception) {} }
}

/** Rings (a repeating beep) while a call is coming in, and shows a tray notification. */
object PcRing {
    @Volatile private var ringing = false
    private var shown: String? = null
    fun update(c: Mesh.Call?) {
        val key = c?.let { "${it.cid}:${it.state}" }
        if (key == shown) return; shown = key
        val ring = c != null && c.state == "incoming"
        if (ring && !ringing) {
            ringing = true
            Core.notify("Incoming call", "${c!!.peerName} is calling you on Network")
            Thread({ try { while (ringing) { Toolkit.getDefaultToolkit().beep(); Thread.sleep(350); Toolkit.getDefaultToolkit().beep(); Thread.sleep(1600) } } catch (_: Exception) {} }, "ring")
                .apply { isDaemon = true; start() }
        } else if (!ring) ringing = false
    }
}
