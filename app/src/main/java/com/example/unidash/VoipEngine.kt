package com.example.unidash

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

/** Microphone input used by a call. */
interface VoipMicrophone {
    /** Blocks until audio is available. Returns samples read, or <= 0 on failure. */
    fun read(buffer: ShortArray, offset: Int, size: Int): Int
    fun close()
}

/** Speaker output used by a call. */
interface VoipSpeaker {
    fun write(buffer: ShortArray, size: Int)
    fun close()
}

/** The device audio the engine needs. The app's implementation is AndroidVoipAudioDevice. */
interface VoipAudioDevice {
    fun beginCall(speakerOn: Boolean)
    fun setSpeaker(on: Boolean)
    fun endCall()
    fun openMicrophone(): VoipMicrophone?
    fun openSpeaker(): VoipSpeaker?
}

/**
 * VoIP engine: SIP-style signaling over UDP plus RTP (G.711 µ-law) audio.
 *
 * Call flow:
 *   Caller                         Callee
 *     | ---- INVITE (SDP) -------->  |   Calling (retransmitted until answered)
 *     | <--- 180 Ringing ----------  |
 *     | <--- 200 OK (SDP) ---------  |   Callee pressed Answer -> Connecting
 *     | ---- ACK ----------------->  |
 *     | <======= RTP audio =======>  |   First packet received -> Connected
 *     | ---- BYE ----------------->  |   Either side can hang up
 *     | <--- 200 OK --------------   |
 *
 * A call is only reported as IN_CALL after real RTP arrives from the other device.
 * All state changes run on one worker thread; callbacks go through [callbackExecutor].
 */
class VoipEngine(
    private val userName: String,
    private val listener: Listener,
    private val audio: VoipAudioDevice,
    private val callbackExecutor: Executor,
    private val sipPort: Int = SIP_PORT,
    private val rtpPort: Int = RTP_PORT,
    private val timing: Timing = Timing()
) {

    /** Events delivered to the UI through [callbackExecutor]. */
    interface Listener {
        fun onStateChanged(state: State, info: String)
        fun onIncomingCall(from: String)
        fun onLog(line: String)
    }

    enum class State { IDLE, CALLING, RINGING, CONNECTING, IN_CALL }

    /** Call timers in milliseconds. */
    data class Timing(
        val retransmitMs: Long = 500,
        val maxRetransmitMs: Long = 4_000,
        val noResponseMs: Long = 8_000,
        val ringMs: Long = 45_000,
        val connectMs: Long = 10_000,
        val mediaLossMs: Long = 10_000,
        val mediaCheckMs: Long = 1_000
    )

    private class SipMessage(
        val startLine: String,
        val headers: Map<String, String>,
        val body: String
    )

    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "voip-worker").apply { isDaemon = true }
    }

    @Volatile private var sipSocket: DatagramSocket? = null
    @Volatile private var released = false
    @Volatile private var muted = false

    // Everything below is only touched on the worker thread.
    private var state = State.IDLE
    private var localIp = ""
    private var remoteIp = ""
    private var remoteSipPort = SIP_PORT
    private var remoteRtpIp = ""
    private var remoteRtpPort = 0
    private var callId = ""
    private var localTag = ""
    private var inviteBranch = ""
    private var cseq = 1
    private var dialogLocal = ""
    private var dialogRemote = ""
    private var pendingInvite: SipMessage? = null
    private var media: MediaSession? = null
    private var audioActive = false
    private var speakerOn = true
    private var retransmitTask: ScheduledFuture<*>? = null
    private var phaseTimer: ScheduledFuture<*>? = null
    private var mediaWatchdog: ScheduledFuture<*>? = null

    // ------------------------------------------------------------------
    // Public API (safe to call from the main thread)
    // ------------------------------------------------------------------

    /** Opens the SIP port and starts listening for incoming calls. */
    fun start() = post {
        if (sipSocket != null) return@post
        val socket = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(sipPort))
            }
        } catch (e: Exception) {
            setState(State.IDLE, "Cannot open call port $sipPort: ${e.message}")
            return@post
        }
        sipSocket = socket
        thread(name = "sip-listener", isDaemon = true) { receiveLoop(socket) }
    }

    fun call(ip: String, port: Int) = post { doCall(ip, port) }

    fun answer() = post { doAnswer() }

    fun decline() = post { doDecline() }

    fun hangUp() = post { doHangUp() }

    fun setSpeaker(on: Boolean) = post {
        speakerOn = on
        if (audioActive) audio.setSpeaker(on)
    }

    fun setMuted(on: Boolean) {
        muted = on
    }

    /** Ends any call, closes the sockets and stops the worker. */
    fun shutdown() {
        released = true
        post {
            doHangUp()
            cancelTimers()
            sipSocket?.close()
            worker.shutdown()
        }
    }

    // ------------------------------------------------------------------
    // Call control (worker thread)
    // ------------------------------------------------------------------

    private fun doCall(ip: String, port: Int) {
        if (state != State.IDLE) return
        if (sipSocket == null) {
            setState(State.IDLE, "The call port is not open. Reopen this screen and try again.")
            return
        }
        localIp = routedLocalIp(ip)
        if (localIp.isEmpty()) {
            setState(State.IDLE, "No network connection. Connect to Wi-Fi and try again.")
            return
        }
        if (ip == localIp && port == sipPort) {
            setState(State.IDLE, "You cannot call your own device.")
            return
        }

        remoteIp = ip
        remoteSipPort = port
        callId = "${randomToken()}@$localIp"
        localTag = randomToken()
        inviteBranch = newBranch()
        cseq = 1
        dialogLocal = "<sip:$userName@$localIp>;tag=$localTag"
        dialogRemote = "<sip:unidash@$ip>"

        setState(State.CALLING, "Calling $ip:$port...")
        val invite = request("INVITE", 1, inviteBranch, dialogLocal, dialogRemote, "application/sdp", buildSdp())
        if (!send(invite)) {
            endCall("Could not reach $ip:$port. Check your network connection.")
            return
        }
        startRetransmit(invite)
        startPhaseTimer(timing.noResponseMs) {
            if (state == State.CALLING) {
                send(cancelRequest())
                endCall(
                    "No response from $ip:$port. Check the address and make sure " +
                            "the other device has this call screen open."
                )
            }
        }
    }

    private fun doAnswer() {
        val invite = pendingInvite ?: return
        if (state != State.RINGING) return
        val ok = response(invite, "200 OK", withSdp = true)
        send(ok)
        startRetransmit(ok) // Repeated until the caller's ACK or first audio arrives.
        beginMedia()
    }

    private fun doDecline() {
        val invite = pendingInvite ?: return
        if (state != State.RINGING) return
        send(response(invite, "603 Decline"))
        endCall("Call declined")
    }

    private fun doHangUp() {
        when (state) {
            State.CALLING -> {
                send(cancelRequest())
                endCall("Call cancelled")
            }
            State.CONNECTING, State.IN_CALL -> {
                sendBye()
                endCall("Call ended")
            }
            State.RINGING -> doDecline()
            State.IDLE -> Unit
        }
    }

    /** Starts audio. The call stays CONNECTING until RTP arrives from the other side. */
    private fun beginMedia() {
        setState(State.CONNECTING, "Connecting audio with $remoteIp...")
        audio.beginCall(speakerOn)
        audioActive = true

        val session = MediaSession(remoteRtpIp, remoteRtpPort, setOf(remoteRtpIp, remoteIp))
        if (!session.start()) {
            sendBye()
            endCall("Could not start call audio.")
            return
        }
        media = session

        startPhaseTimer(timing.connectMs) {
            if (state == State.CONNECTING) {
                sendBye()
                endCall("Connection failed: no audio arrived from the other device.")
            }
        }
        mediaWatchdog = worker.scheduleWithFixedDelay(
            guarded { checkMediaFlow() },
            timing.mediaCheckMs,
            timing.mediaCheckMs,
            TimeUnit.MILLISECONDS
        )
    }

    private fun onFirstAudioPacket(session: MediaSession) {
        if (media !== session || state != State.CONNECTING) return
        stopRetransmit()
        cancelPhaseTimer()
        setState(State.IN_CALL, "Connected with $remoteIp")
    }

    private fun checkMediaFlow() {
        val session = media ?: return
        if (state == State.IN_CALL &&
            elapsedMs() - session.lastPacketAtMs > timing.mediaLossMs
        ) {
            sendBye()
            endCall("Connection lost: no audio received from the other device.")
        }
    }

    private fun onMediaFailed(session: MediaSession, reason: String) {
        if (media !== session) return
        sendBye()
        endCall(reason)
    }

    private fun endCall(reason: String) {
        cancelTimers()
        media?.stop()
        media = null
        pendingInvite = null
        if (audioActive) {
            audio.endCall()
            audioActive = false
        }
        muted = false
        setState(State.IDLE, reason)
    }

    // ------------------------------------------------------------------
    // Incoming SIP messages (worker thread)
    // ------------------------------------------------------------------

    private fun receiveLoop(socket: DatagramSocket) {
        val buffer = ByteArray(4096)
        while (!socket.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val message = parseSip(text) ?: continue
                val from = packet.address
                val fromPort = packet.port
                post { handleMessage(message, from, fromPort) }
            } catch (e: Exception) {
                if (!socket.isClosed) log("SIP receive error: ${e.message}")
            }
        }
    }

    private fun handleMessage(msg: SipMessage, from: InetAddress, fromPort: Int) {
        log("<- ${msg.startLine}")
        val line = msg.startLine
        val fromIp = from.hostAddress.orEmpty()
        when {
            line.startsWith("INVITE ") -> onInvite(msg, from, fromPort)
            line.startsWith("ACK ") -> if (isFromPeer(msg, fromIp)) stopRetransmit()
            line.startsWith("BYE ") -> if (isFromPeer(msg, fromIp)) onBye(msg)
            line.startsWith("CANCEL ") -> if (isFromPeer(msg, fromIp)) onCancel(msg)
            line.startsWith("SIP/2.0 ") -> if (fromIp == remoteIp) onResponse(msg)
        }
    }

    /** In-call messages must match this call and come from the other device. */
    private fun isFromPeer(msg: SipMessage, fromIp: String): Boolean =
        msg.headers["call-id"] == callId && fromIp == remoteIp

    private fun onInvite(msg: SipMessage, from: InetAddress, fromPort: Int) {
        val fromIp = from.hostAddress ?: return
        val id = msg.headers["call-id"] ?: return

        if (id == callId && state != State.IDLE) {
            // A retransmitted INVITE for the call already in progress.
            if (state == State.RINGING) send(response(msg, "180 Ringing"))
            return
        }

        if (state != State.IDLE) {
            send(response(msg, "486 Busy Here"), fromIp, fromPort)
            return
        }

        localIp = routedLocalIp(fromIp)
        val rtp = parseSdp(msg.body, fromIp)
        if (rtp == null) {
            send(response(msg, "488 Not Acceptable Here"), fromIp, fromPort)
            return
        }

        remoteIp = fromIp
        remoteSipPort = fromPort
        remoteRtpIp = rtp.first
        remoteRtpPort = rtp.second
        callId = id
        cseq = 1
        localTag = randomToken()
        dialogLocal = msg.headers["to"].orEmpty() + ";tag=$localTag"
        dialogRemote = msg.headers["from"].orEmpty()
        pendingInvite = msg

        setState(State.RINGING, "Incoming call from $fromIp")
        send(response(msg, "180 Ringing"))
        emit { listener.onIncomingCall(fromIp) }
        startPhaseTimer(timing.ringMs) {
            if (state == State.RINGING) {
                pendingInvite?.let { send(response(it, "480 Temporarily Unavailable")) }
                endCall("Missed call from $fromIp")
            }
        }
    }

    private fun onBye(msg: SipMessage) {
        send(response(msg, "200 OK"))
        if (state == State.IN_CALL || state == State.CONNECTING) {
            endCall("Call ended by the other side")
        }
    }

    private fun onCancel(msg: SipMessage) {
        if (state == State.RINGING) {
            send(response(msg, "200 OK"))
            pendingInvite?.let { send(response(it, "487 Request Terminated")) }
            endCall("The caller cancelled")
        }
    }

    private fun onResponse(msg: SipMessage) {
        val code = msg.startLine.split(" ").getOrNull(1)?.toIntOrNull() ?: return
        val cseqHeader = msg.headers["cseq"] ?: return
        // Only responses to our INVITE matter (replies to BYE/CANCEL need no action).
        if (!cseqHeader.endsWith("INVITE") || msg.headers["call-id"] != callId) return

        when {
            code in 180..183 && state == State.CALLING -> {
                stopRetransmit()
                setState(State.CALLING, "Ringing on $remoteIp...")
                startPhaseTimer(timing.ringMs) {
                    if (state == State.CALLING) {
                        send(cancelRequest())
                        endCall("No answer")
                    }
                }
            }

            code in 200..299 -> onInviteAccepted(msg)

            code >= 300 && state == State.CALLING -> {
                msg.headers["to"]?.let { dialogRemote = it }
                send(request("ACK", 1, newBranch(), dialogLocal, dialogRemote))
                endCall(
                    when (code) {
                        486, 600 -> "The other side is busy"
                        603 -> "Call declined"
                        480 -> "No answer"
                        487 -> "Call cancelled"
                        488 -> "The other device does not support this call's audio"
                        else -> "Call failed ($code)"
                    }
                )
            }
        }
    }

    private fun onInviteAccepted(msg: SipMessage) {
        when (state) {
            State.CALLING -> {
                stopRetransmit()
                cancelPhaseTimer()
                msg.headers["to"]?.let { dialogRemote = it }
                send(request("ACK", 1, newBranch(), dialogLocal, dialogRemote))

                val rtp = parseSdp(msg.body, remoteIp)
                if (rtp == null) {
                    sendBye()
                    endCall("The other side sent no audio information.")
                } else {
                    remoteRtpIp = rtp.first
                    remoteRtpPort = rtp.second
                    beginMedia()
                }
            }

            // The callee repeats 200 OK until it hears our ACK.
            State.CONNECTING, State.IN_CALL ->
                send(request("ACK", 1, newBranch(), dialogLocal, dialogRemote))

            else -> Unit
        }
    }

    // ------------------------------------------------------------------
    // Timers
    // ------------------------------------------------------------------

    /** UDP can lose packets, so key messages repeat with a growing delay. */
    private fun startRetransmit(text: String) {
        stopRetransmit()
        scheduleRetransmit(text, timing.retransmitMs)
    }

    private fun scheduleRetransmit(text: String, delayMs: Long) {
        retransmitTask = worker.schedule(guarded {
            send(text)
            scheduleRetransmit(text, (delayMs * 2).coerceAtMost(timing.maxRetransmitMs))
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun stopRetransmit() {
        retransmitTask?.cancel(false)
        retransmitTask = null
    }

    private fun startPhaseTimer(delayMs: Long, onExpired: () -> Unit) {
        cancelPhaseTimer()
        phaseTimer = worker.schedule(guarded(onExpired), delayMs, TimeUnit.MILLISECONDS)
    }

    private fun cancelPhaseTimer() {
        phaseTimer?.cancel(false)
        phaseTimer = null
    }

    private fun cancelTimers() {
        stopRetransmit()
        cancelPhaseTimer()
        mediaWatchdog?.cancel(false)
        mediaWatchdog = null
    }

    private fun guarded(block: () -> Unit) = Runnable {
        try {
            block()
        } catch (e: Exception) {
            log("Internal error: ${e.message}")
        }
    }

    // ------------------------------------------------------------------
    // Building and parsing SIP / SDP text
    // ------------------------------------------------------------------

    private fun cancelRequest(): String =
        request("CANCEL", 1, inviteBranch, dialogLocal, "<sip:unidash@$remoteIp>")

    /** BYE is sent twice because a lost one would leave the other device in the call. */
    private fun sendBye() {
        val bye = request("BYE", ++cseq, newBranch(), dialogLocal, dialogRemote)
        val ip = remoteIp
        val port = remoteSipPort
        send(bye, ip, port)
        worker.schedule(guarded { send(bye, ip, port) }, timing.retransmitMs, TimeUnit.MILLISECONDS)
    }

    private fun request(
        method: String,
        cseqNumber: Int,
        branch: String,
        from: String,
        to: String,
        contentType: String? = null,
        body: String = ""
    ): String {
        val sb = StringBuilder()
        sb.append("$method sip:unidash@$remoteIp:$remoteSipPort SIP/2.0\r\n")
        sb.append("Via: SIP/2.0/UDP $localIp:$sipPort;branch=$branch\r\n")
        sb.append("Max-Forwards: 70\r\n")
        sb.append("From: $from\r\n")
        sb.append("To: $to\r\n")
        sb.append("Call-ID: $callId\r\n")
        sb.append("CSeq: $cseqNumber $method\r\n")
        sb.append("Contact: <sip:$userName@$localIp:$sipPort>\r\n")
        if (contentType != null) sb.append("Content-Type: $contentType\r\n")
        sb.append("Content-Length: ${body.toByteArray().size}\r\n\r\n")
        sb.append(body)
        return sb.toString()
    }

    private fun response(req: SipMessage, status: String, withSdp: Boolean = false): String {
        val to = req.headers["to"].orEmpty()
        val toTagged = if (to.contains("tag=")) to else "$to;tag=$localTag"
        val sdp = if (withSdp) buildSdp() else ""
        val sb = StringBuilder()
        sb.append("SIP/2.0 $status\r\n")
        sb.append("Via: ${req.headers["via"].orEmpty()}\r\n")
        sb.append("From: ${req.headers["from"].orEmpty()}\r\n")
        sb.append("To: $toTagged\r\n")
        sb.append("Call-ID: ${req.headers["call-id"].orEmpty()}\r\n")
        sb.append("CSeq: ${req.headers["cseq"].orEmpty()}\r\n")
        if (withSdp) {
            sb.append("Contact: <sip:$userName@$localIp:$sipPort>\r\n")
            sb.append("Content-Type: application/sdp\r\n")
        }
        sb.append("Content-Length: ${sdp.toByteArray().size}\r\n\r\n")
        sb.append(sdp)
        return sb.toString()
    }

    /** Session description: tells the peer where to send RTP audio (G.711 µ-law, payload type 0). */
    private fun buildSdp(): String =
        "v=0\r\n" +
                "o=unidash 0 0 IN IP4 $localIp\r\n" +
                "s=UniDash Call\r\n" +
                "c=IN IP4 $localIp\r\n" +
                "t=0 0\r\n" +
                "m=audio $rtpPort RTP/AVP 0\r\n" +
                "a=rtpmap:0 PCMU/8000\r\n" +
                "a=sendrecv\r\n"

    private fun parseSip(text: String): SipMessage? {
        val parts = text.split("\r\n\r\n", limit = 2)
        val lines = parts[0].split("\r\n")
        val start = lines.firstOrNull()?.trim().orEmpty()
        if (start.isEmpty()) return null
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        return SipMessage(start, headers, parts.getOrElse(1) { "" })
    }

    /** Returns the (IP, port) for RTP, or null if missing or PCMU is not offered. */
    private fun parseSdp(body: String, fallbackIp: String): Pair<String, Int>? {
        var ip = fallbackIp
        var port = -1
        var supportsPcmu = false
        for (raw in body.lines()) {
            val line = raw.trim()
            if (line.startsWith("c=IN IP4 ")) {
                ip = line.removePrefix("c=IN IP4 ").trim().substringBefore('/')
            } else if (line.startsWith("m=audio ")) {
                val fields = line.removePrefix("m=audio ").split(" ").filter { it.isNotEmpty() }
                port = fields.firstOrNull()?.toIntOrNull() ?: -1
                supportsPcmu = fields.drop(2).contains("0")
            }
        }
        if (ip == "0.0.0.0" || ip.isEmpty()) ip = fallbackIp
        return if (port in 1..65535 && supportsPcmu) ip to port else null
    }

    private fun send(text: String, host: String = remoteIp, port: Int = remoteSipPort): Boolean {
        log("-> ${text.substringBefore("\r\n")}")
        return try {
            val data = text.toByteArray(Charsets.UTF_8)
            val socket = sipSocket ?: return false
            socket.send(DatagramPacket(data, data.size, InetAddress.getByName(host), port))
            true
        } catch (e: Exception) {
            log("Send failed: ${e.message}")
            false
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun post(block: () -> Unit) {
        try {
            worker.execute(guarded(block))
        } catch (_: RejectedExecutionException) {
            // Engine already shut down.
        }
    }

    private fun setState(newState: State, info: String) {
        state = newState
        emit { listener.onStateChanged(newState, info) }
    }

    private fun log(line: String) = emit { listener.onLog(line) }

    private fun emit(block: () -> Unit) {
        if (released) return
        callbackExecutor.execute { if (!released) block() }
    }

    private fun randomToken(): String =
        Integer.toHexString(Random.nextInt()) + Integer.toHexString(Random.nextInt())

    private fun newBranch(): String = "z9hG4bK" + randomToken()

    private fun elapsedMs(): Long = System.nanoTime() / 1_000_000

    /** The local address the OS would use to reach [destination]. Sends nothing. */
    private fun routedLocalIp(destination: String): String = try {
        DatagramSocket().use { probe ->
            probe.connect(InetAddress.getByName(destination), 9)
            probe.localAddress?.hostAddress?.takeUnless { it == "0.0.0.0" || it == "::" }
        } ?: findLocalIp()
    } catch (e: Exception) {
        findLocalIp()
    }

    // ------------------------------------------------------------------
    // RTP media: microphone -> G.711 -> UDP, and UDP -> G.711 -> speaker
    // ------------------------------------------------------------------

    private inner class MediaSession(
        private val peerIp: String,
        private val peerPort: Int,
        private val allowedSources: Set<String>
    ) {
        @Volatile private var running = false
        @Volatile var lastPacketAtMs = elapsedMs()
            private set
        private var socket: DatagramSocket? = null

        fun start(): Boolean = try {
            val s = DatagramSocket(null)
            s.reuseAddress = true
            s.bind(InetSocketAddress(rtpPort))
            s.soTimeout = 500
            socket = s
            running = true
            thread(name = "rtp-send", isDaemon = true) { sendLoop(s) }
            thread(name = "rtp-recv", isDaemon = true) { receiveLoop(s) }
            true
        } catch (e: Exception) {
            log("Media start failed: ${e.message}")
            false
        }

        fun stop() {
            running = false
            socket?.close()
        }

        private fun fail(reason: String) {
            if (running) post { onMediaFailed(this, reason) }
        }

        private fun sendLoop(socket: DatagramSocket) {
            val microphone = try {
                audio.openMicrophone()
            } catch (e: Exception) {
                log("Microphone error: ${e.message}")
                null
            }
            if (microphone == null) {
                fail("The microphone could not be opened.")
                return
            }

            val pcm = ShortArray(FRAME_SAMPLES)
            val packet = ByteArray(RTP_HEADER_SIZE + FRAME_SAMPLES)
            var sequence = Random.nextInt(0, 0xFFFF)
            var timestamp = Random.nextInt()
            packet[0] = 0x80.toByte()          // RTP version 2, no padding/extension, CC = 0
            putInt(packet, 8, Random.nextInt()) // SSRC
            var first = true

            try {
                val destination = InetAddress.getByName(peerIp)
                while (running) {
                    var filled = 0
                    while (filled < FRAME_SAMPLES && running) {
                        val n = microphone.read(pcm, filled, FRAME_SAMPLES - filled)
                        if (n <= 0) {
                            fail("The microphone stopped working.")
                            return
                        }
                        filled += n
                    }
                    if (!running) break
                    if (muted) pcm.fill(0)

                    // Marker bit on the first packet; payload type 0 = PCMU (G.711 µ-law).
                    packet[1] = if (first) 0x80.toByte() else 0x00.toByte()
                    first = false
                    packet[2] = (sequence shr 8).toByte()
                    packet[3] = sequence.toByte()
                    putInt(packet, 4, timestamp)
                    for (i in 0 until FRAME_SAMPLES) {
                        packet[RTP_HEADER_SIZE + i] = G711.encode(pcm[i])
                    }
                    socket.send(DatagramPacket(packet, packet.size, destination, peerPort))

                    sequence = (sequence + 1) and 0xFFFF
                    timestamp += FRAME_SAMPLES
                }
            } catch (e: Exception) {
                if (running) log("Audio send stopped: ${e.message}")
            } finally {
                microphone.close()
            }
        }

        private fun receiveLoop(socket: DatagramSocket) {
            val speaker = try {
                audio.openSpeaker()
            } catch (e: Exception) {
                log("Speaker error: ${e.message}")
                null
            }
            if (speaker == null) {
                fail("The speaker could not be opened.")
                return
            }

            val buffer = ByteArray(2048)
            val packet = DatagramPacket(buffer, buffer.size)
            val pcm = ShortArray(2048)
            var receivedAny = false

            try {
                while (running) {
                    packet.length = buffer.size
                    try {
                        socket.receive(packet)
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    if (packet.address.hostAddress !in allowedSources) continue

                    val length = packet.length
                    if (length <= RTP_HEADER_SIZE) continue
                    if ((buffer[0].toInt() and 0xC0) != 0x80) continue // Not RTP version 2.
                    val csrcCount = buffer[0].toInt() and 0x0F
                    val offset = RTP_HEADER_SIZE + csrcCount * 4
                    val payloadType = buffer[1].toInt() and 0x7F
                    if (payloadType != 0 || offset >= length) continue

                    lastPacketAtMs = elapsedMs()
                    if (!receivedAny) {
                        receivedAny = true
                        post { onFirstAudioPacket(this) }
                    }

                    val count = length - offset
                    for (i in 0 until count) {
                        pcm[i] = G711.decode(buffer[offset + i])
                    }
                    speaker.write(pcm, count)
                }
            } catch (e: Exception) {
                if (running) log("Audio receive stopped: ${e.message}")
            } finally {
                speaker.close()
            }
        }

        private fun putInt(target: ByteArray, offset: Int, value: Int) {
            target[offset] = (value ushr 24).toByte()
            target[offset + 1] = (value ushr 16).toByte()
            target[offset + 2] = (value ushr 8).toByte()
            target[offset + 3] = value.toByte()
        }
    }

    companion object {
        /** Standard SIP port, so Wireshark decodes the signaling automatically. */
        const val SIP_PORT = 5060

        /** Local UDP port used for RTP audio (advertised in the SDP). */
        const val RTP_PORT = 40000

        const val SAMPLE_RATE = 8000
        const val FRAME_SAMPLES = 160      // 20 ms of audio at 8 kHz
        private const val RTP_HEADER_SIZE = 12

        /** This device's IPv4 address, preferring Wi-Fi and hotspot, or "" if none. */
        fun findLocalIp(): String {
            val interfaces = try {
                Collections.list(NetworkInterface.getNetworkInterfaces())
            } catch (e: Exception) {
                emptyList()
            }
            val preferred = listOf("wlan", "swlan", "ap", "eth")
            val ordered = interfaces.sortedBy { ni ->
                preferred.indexOfFirst { ni.name.startsWith(it) }.let { if (it < 0) preferred.size else it }
            }
            for (ni in ordered) {
                try {
                    if (!ni.isUp || ni.isLoopback) continue
                } catch (e: Exception) {
                    continue
                }
                for (address in Collections.list(ni.inetAddresses)) {
                    if (address is Inet4Address && !address.isLoopbackAddress) {
                        return address.hostAddress ?: ""
                    }
                }
            }
            return ""
        }
    }
}

/** G.711 µ-law codec (RTP payload type 0): 16-bit PCM <-> 8-bit µ-law. */
internal object G711 {
    private const val BIAS = 0x84
    private const val CLIP = 32635

    fun encode(sample: Short): Byte {
        var pcm = sample.toInt()
        val sign = if (pcm < 0) 0x80 else 0
        if (pcm < 0) pcm = -pcm
        if (pcm > CLIP) pcm = CLIP
        pcm += BIAS

        var exponent = 7
        var mask = 0x4000
        while (exponent > 0 && (pcm and mask) == 0) {
            exponent--
            mask = mask shr 1
        }
        val mantissa = (pcm shr (exponent + 3)) and 0x0F
        return (sign or (exponent shl 4) or mantissa).inv().toByte()
    }

    fun decode(code: Byte): Short {
        val u = code.toInt().inv() and 0xFF
        val sign = u and 0x80
        val exponent = (u shr 4) and 0x07
        val mantissa = u and 0x0F
        val sample = (((mantissa shl 3) + BIAS) shl exponent) - BIAS
        return (if (sign != 0) -sample else sample).toShort()
    }
}
