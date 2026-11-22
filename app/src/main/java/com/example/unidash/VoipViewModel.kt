package com.example.unidash

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.google.firebase.auth.FirebaseAuth
import java.util.concurrent.Executor

/** What the VoIP screen shows. */
data class VoipUiState(
    val state: VoipEngine.State = VoipEngine.State.IDLE,
    val info: String = "",
    val incomingFrom: String? = null,
    val connectedAtElapsedMs: Long = 0L,
    val speakerOn: Boolean = true,
    val muted: Boolean = false
)

/** Owns the call engine, so a screen rotation does not drop an active call. */
class VoipViewModel(application: Application) : AndroidViewModel(application), VoipEngine.Listener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val logLines = ArrayDeque<String>()

    private val _ui = MutableLiveData(VoipUiState())
    val ui: LiveData<VoipUiState> = _ui

    private val _log = MutableLiveData("")
    val log: LiveData<String> = _log

    private val engine = VoipEngine(
        userName = "user-" + FirebaseAuth.getInstance().currentUser?.uid.orEmpty().take(6),
        listener = this,
        audio = AndroidVoipAudioDevice(application),
        callbackExecutor = Executor { mainHandler.post(it) }
    ).also { it.start() }

    private val current: VoipUiState get() = _ui.value ?: VoipUiState()

    val isCallActive: Boolean get() = current.state != VoipEngine.State.IDLE

    fun call(ip: String, port: Int) = engine.call(ip, port)

    fun answer() = engine.answer()

    fun decline() = engine.decline()

    fun hangUp() = engine.hangUp()

    fun toggleSpeaker() {
        val on = !current.speakerOn
        engine.setSpeaker(on)
        _ui.value = current.copy(speakerOn = on)
    }

    fun toggleMute() {
        val on = !current.muted
        engine.setMuted(on)
        _ui.value = current.copy(muted = on)
    }

    override fun onStateChanged(state: VoipEngine.State, info: String) {
        val previous = current
        _ui.value = previous.copy(
            state = state,
            info = info,
            incomingFrom = previous.incomingFrom.takeIf { state == VoipEngine.State.RINGING },
            connectedAtElapsedMs = when (state) {
                VoipEngine.State.IN_CALL ->
                    previous.connectedAtElapsedMs.takeIf { it > 0 } ?: SystemClock.elapsedRealtime()
                else -> 0L
            },
            muted = previous.muted && state != VoipEngine.State.IDLE
        )
    }

    override fun onIncomingCall(from: String) {
        _ui.value = current.copy(incomingFrom = from)
    }

    override fun onLog(line: String) {
        logLines.addLast(line)
        while (logLines.size > MAX_LOG_LINES) logLines.removeFirst()
        _log.value = logLines.joinToString("\n")
    }

    override fun onCleared() {
        engine.shutdown()
        super.onCleared()
    }

    private companion object {
        const val MAX_LOG_LINES = 40
    }
}
