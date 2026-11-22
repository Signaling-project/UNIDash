package com.example.unidash

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Runs two real engines against each other over UDP on this computer, so signaling,
 * RTP flow, timeouts and hang-up are exercised. Only the sound hardware is replaced:
 * a tone generator stands in for the microphone and a counter for the speaker.
 */
class VoipEngineTest {

    private class TestAudio(private val micWorks: Boolean = true) : VoipAudioDevice {
        val samplesPlayed = AtomicInteger()

        override fun beginCall(speakerOn: Boolean) = Unit
        override fun setSpeaker(on: Boolean) = Unit
        override fun endCall() = Unit

        override fun openMicrophone(): VoipMicrophone? = if (!micWorks) null else object : VoipMicrophone {
            override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
                Thread.sleep(20)
                for (i in offset until offset + size) buffer[i] = (i * 40).toShort()
                return size
            }

            override fun close() = Unit
        }

        override fun openSpeaker(): VoipSpeaker = object : VoipSpeaker {
            override fun write(buffer: ShortArray, size: Int) {
                samplesPlayed.addAndGet(size)
            }

            override fun close() = Unit
        }
    }

    private class Recorder : VoipEngine.Listener {
        val states = CopyOnWriteArrayList<Pair<VoipEngine.State, String>>()
        @Volatile var incoming: String? = null

        override fun onStateChanged(state: VoipEngine.State, info: String) {
            states += state to info
        }

        override fun onIncomingCall(from: String) {
            incoming = from
        }

        override fun onLog(line: String) = Unit

        val current get() = states.lastOrNull()?.first ?: VoipEngine.State.IDLE
        val lastInfo get() = states.lastOrNull()?.second.orEmpty()
        fun reached(state: VoipEngine.State) = states.any { it.first == state }
    }

    private val fastTiming = VoipEngine.Timing(
        retransmitMs = 100,
        maxRetransmitMs = 200,
        noResponseMs = 800,
        ringMs = 3_000,
        connectMs = 1_500,
        mediaLossMs = 700,
        mediaCheckMs = 100
    )

    private val engines = mutableListOf<VoipEngine>()

    private fun freePort(): Int = DatagramSocket(0).use { it.localPort }

    private fun engine(
        recorder: Recorder,
        audio: VoipAudioDevice = TestAudio(),
        sipPort: Int = freePort()
    ): Pair<VoipEngine, Int> {
        val created = VoipEngine(
            userName = "test",
            listener = recorder,
            audio = audio,
            callbackExecutor = Executor { it.run() },
            sipPort = sipPort,
            rtpPort = freePort(),
            timing = fastTiming
        )
        created.start()
        engines += created
        return created to sipPort
    }

    private fun waitFor(timeoutMs: Long = 4_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }

    @After
    fun tearDown() = engines.forEach { it.shutdown() }

    @Test
    fun fullCall_connectsOnlyAfterRealAudio_andBothSidesEnd() {
        val callerEvents = Recorder()
        val calleeEvents = Recorder()
        val callerAudio = TestAudio()
        val calleeAudio = TestAudio()
        val (caller, _) = engine(callerEvents, callerAudio)
        val (callee, calleePort) = engine(calleeEvents, calleeAudio)
        Thread.sleep(100)

        caller.call(LOCALHOST, calleePort)

        assertTrue(waitFor { calleeEvents.current == VoipEngine.State.RINGING })
        assertNotNull(calleeEvents.incoming)
        assertEquals(VoipEngine.State.CALLING, callerEvents.current)
        assertFalse(callerEvents.reached(VoipEngine.State.IN_CALL))

        callee.answer()

        assertTrue(waitFor { callerEvents.current == VoipEngine.State.IN_CALL })
        assertTrue(waitFor { calleeEvents.current == VoipEngine.State.IN_CALL })
        assertTrue(callerEvents.reached(VoipEngine.State.CONNECTING))
        assertTrue(calleeEvents.reached(VoipEngine.State.CONNECTING))
        assertTrue("caller heard audio", waitFor { callerAudio.samplesPlayed.get() > 0 })
        assertTrue("callee heard audio", waitFor { calleeAudio.samplesPlayed.get() > 0 })

        caller.hangUp()

        assertTrue(waitFor { callerEvents.current == VoipEngine.State.IDLE })
        assertTrue(waitFor { calleeEvents.current == VoipEngine.State.IDLE })
        assertEquals("Call ended by the other side", calleeEvents.lastInfo)
    }

    @Test
    fun unreachableDestination_timesOutWithoutConnecting() {
        val events = Recorder()
        val (caller, _) = engine(events)
        // A bound socket that never replies behaves like a silent device.
        DatagramSocket(0).use { silent ->
            Thread.sleep(50)
            caller.call(LOCALHOST, silent.localPort)
            assertTrue(waitFor { events.reached(VoipEngine.State.CALLING) })
            assertTrue(waitFor { events.current == VoipEngine.State.IDLE })
        }
        assertTrue(events.lastInfo, events.lastInfo.startsWith("No response"))
        assertFalse(events.reached(VoipEngine.State.CONNECTING))
        assertFalse(events.reached(VoipEngine.State.IN_CALL))
    }

    @Test
    fun invite_isRetransmittedWhenUnanswered() {
        val events = Recorder()
        val (caller, _) = engine(events)
        DatagramSocket(0).use { silent ->
            silent.soTimeout = 1000
            Thread.sleep(50)
            caller.call(LOCALHOST, silent.localPort)

            var invites = 0
            val buffer = ByteArray(2048)
            repeat(2) {
                val packet = DatagramPacket(buffer, buffer.size)
                silent.receive(packet)
                if (String(packet.data, 0, packet.length).startsWith("INVITE ")) invites++
            }
            assertEquals(2, invites)
        }
    }

    @Test
    fun declinedCall_endsOnBothSides() {
        val callerEvents = Recorder()
        val calleeEvents = Recorder()
        val (caller, _) = engine(callerEvents)
        val (callee, calleePort) = engine(calleeEvents)
        Thread.sleep(100)

        caller.call(LOCALHOST, calleePort)
        assertTrue(waitFor { calleeEvents.current == VoipEngine.State.RINGING })
        callee.decline()

        assertTrue(waitFor { callerEvents.lastInfo == "Call declined" })
        assertEquals(VoipEngine.State.IDLE, callerEvents.current)
        assertFalse(callerEvents.reached(VoipEngine.State.IN_CALL))
    }

    @Test
    fun cancelledCall_stopsRingingOnCallee() {
        val callerEvents = Recorder()
        val calleeEvents = Recorder()
        val (caller, _) = engine(callerEvents)
        val (_, calleePort) = engine(calleeEvents)
        Thread.sleep(100)

        caller.call(LOCALHOST, calleePort)
        assertTrue(waitFor { calleeEvents.current == VoipEngine.State.RINGING })
        caller.hangUp()

        assertTrue(waitFor { calleeEvents.lastInfo == "The caller cancelled" })
        assertEquals(VoipEngine.State.IDLE, calleeEvents.current)
    }

    /** A raw UDP peer that accepts the call, sends [rtpPackets] packets, then goes silent. */
    private fun answerThenGoSilent(peer: DatagramSocket, rtpPackets: Int) {
        val buffer = ByteArray(4096)
        val packet = DatagramPacket(buffer, buffer.size)
        peer.soTimeout = 2000
        peer.receive(packet)
        val invite = String(packet.data, 0, packet.length)
        fun header(name: String) = invite.lineSequence()
            .first { it.startsWith("$name:", ignoreCase = true) }.substringAfter(':').trim()
        val callerRtpPort = invite.lineSequence().first { it.startsWith("m=audio ") }
            .split(" ")[1].toInt()

        val sdp = "v=0\r\nc=IN IP4 $LOCALHOST\r\nt=0 0\r\nm=audio ${peer.localPort} RTP/AVP 0\r\n"
        val ok = "SIP/2.0 200 OK\r\nVia: ${header("Via")}\r\nFrom: ${header("From")}\r\n" +
                "To: ${header("To")};tag=peer\r\nCall-ID: ${header("Call-ID")}\r\n" +
                "CSeq: ${header("CSeq")}\r\nContent-Type: application/sdp\r\n" +
                "Content-Length: ${sdp.length}\r\n\r\n$sdp"
        val okBytes = ok.toByteArray()
        peer.send(DatagramPacket(okBytes, okBytes.size, packet.address, packet.port))

        val rtp = ByteArray(172).also { it[0] = 0x80.toByte() }
        repeat(rtpPackets) {
            peer.send(DatagramPacket(rtp, rtp.size, packet.address, callerRtpPort))
            Thread.sleep(20)
        }
    }

    @Test
    fun audioStoppingMidCall_isDetectedAsConnectionLost() {
        val events = Recorder()
        val (caller, _) = engine(events)
        DatagramSocket(0).use { peer ->
            Thread.sleep(50)
            caller.call(LOCALHOST, peer.localPort)
            answerThenGoSilent(peer, rtpPackets = 5)

            assertTrue(waitFor { events.reached(VoipEngine.State.IN_CALL) })
            assertTrue(waitFor { events.current == VoipEngine.State.IDLE })
        }
        assertTrue(events.lastInfo, events.lastInfo.startsWith("Connection lost"))
    }

    @Test
    fun answeredCallWithoutAudio_neverReportsConnected() {
        val events = Recorder()
        val (caller, _) = engine(events)
        DatagramSocket(0).use { peer ->
            Thread.sleep(50)
            caller.call(LOCALHOST, peer.localPort)
            answerThenGoSilent(peer, rtpPackets = 0)

            assertTrue(waitFor { events.reached(VoipEngine.State.CONNECTING) })
            assertTrue(waitFor { events.current == VoipEngine.State.IDLE })
        }
        assertFalse(events.reached(VoipEngine.State.IN_CALL))
        assertTrue(events.lastInfo, events.lastInfo.startsWith("Connection failed"))
    }

    @Test
    fun brokenMicrophone_failsInsteadOfPretendingToConnect() {
        val callerEvents = Recorder()
        val calleeEvents = Recorder()
        val (caller, _) = engine(callerEvents, TestAudio(micWorks = false))
        val (callee, calleePort) = engine(calleeEvents)
        Thread.sleep(100)

        caller.call(LOCALHOST, calleePort)
        assertTrue(waitFor { calleeEvents.current == VoipEngine.State.RINGING })
        callee.answer()

        assertTrue(waitFor { callerEvents.lastInfo.contains("microphone") })
        assertEquals(VoipEngine.State.IDLE, callerEvents.current)
        assertTrue(waitFor { calleeEvents.current == VoipEngine.State.IDLE })
    }

    @Test
    fun ipValidation() {
        assertNull(VoipInputValidator.ipError("192.168.1.20"))
        assertNull(VoipInputValidator.ipError("10.0.2.2"))
        listOf(
            "", "abc", "1.2.3", "1.2.3.4.5", "256.1.1.1", "1.2.3.-4", "01.2.3.4",
            "1..2.3", "0.0.0.0", "127.0.0.1", "224.0.0.1", "255.255.255.255"
        ).forEach { assertNotNull("should reject '$it'", VoipInputValidator.ipError(it)) }
    }

    @Test
    fun portValidation() {
        assertNull(VoipInputValidator.portError("1"))
        assertNull(VoipInputValidator.portError("5060"))
        assertNull(VoipInputValidator.portError("65535"))
        listOf("", "0", "65536", "-1", "abc", "50.6", "99999999999").forEach {
            assertNotNull("should reject '$it'", VoipInputValidator.portError(it))
        }
    }

    @Test
    fun g711_roundTripStaysClose() {
        for (sample in listOf(0, 100, -100, 1000, -1000, 8000, -8000, 30000, -30000)) {
            val decoded = G711.decode(G711.encode(sample.toShort())).toInt()
            val allowed = maxOf(16, abs(sample) / 16)
            assertTrue("$sample became $decoded", abs(sample - decoded) <= allowed)
        }
    }

    private companion object {
        val LOCALHOST: String = InetAddress.getLoopbackAddress().hostAddress!!
    }
}
