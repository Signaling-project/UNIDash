package com.example.unidash

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build

/** Real microphone, speaker and call audio routing for [VoipEngine]. */
class AndroidVoipAudioDevice(context: Context) : VoipAudioDevice {

    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override fun beginCall(speakerOn: Boolean) {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeaker(speakerOn)
    }

    override fun setSpeaker(on: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (on) {
                audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let { audioManager.setCommunicationDevice(it) }
            } else {
                audioManager.clearCommunicationDevice()
            }
        } else {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = on
        }
    }

    override fun endCall() {
        setSpeaker(false)
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    @SuppressLint("MissingPermission") // VoipFragment gets RECORD_AUDIO before any call.
    override fun openMicrophone(): VoipMicrophone? {
        val minBuffer = AudioRecord.getMinBufferSize(
            VoipEngine.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) return null

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            VoipEngine.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer, VoipEngine.FRAME_SAMPLES * 2 * 8)
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return null
        }
        recorder.startRecording()

        return object : VoipMicrophone {
            override fun read(buffer: ShortArray, offset: Int, size: Int): Int =
                recorder.read(buffer, offset, size)

            override fun close() {
                try {
                    recorder.stop()
                } catch (_: IllegalStateException) {
                    // Already stopped.
                }
                recorder.release()
            }
        }
    }

    override fun openSpeaker(): VoipSpeaker? {
        val minBuffer = AudioTrack.getMinBufferSize(
            VoipEngine.SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) return null

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(VoipEngine.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuffer, VoipEngine.FRAME_SAMPLES * 2 * 6))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return null
        }
        track.play()

        return object : VoipSpeaker {
            override fun write(buffer: ShortArray, size: Int) {
                track.write(buffer, 0, size)
            }

            override fun close() {
                try {
                    track.stop()
                } catch (_: IllegalStateException) {
                    // Already stopped.
                }
                track.release()
            }
        }
    }
}
