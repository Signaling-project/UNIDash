package com.example.unidash

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import com.example.unidash.databinding.FragmentVoipBinding
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Call screen: enter a destination IPv4 address and port, then place a real
 * SIP/RTP call. While this screen is open the device can also receive calls.
 */
class VoipFragment : Fragment() {

    private var _binding: FragmentVoipBinding? = null
    private val binding get() = _binding!!

    private val viewModel: VoipViewModel by viewModels()

    // Runs after the microphone permission is granted.
    private var afterMicPermission: (() -> Unit)? = null

    private val micPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val action = afterMicPermission
            afterMicPermission = null
            if (granted) {
                action?.invoke()
            } else {
                if (viewModel.ui.value?.state == VoipEngine.State.RINGING) viewModel.decline()
                showAlert(
                    "Microphone needed",
                    "Calls need microphone access. You can enable it in the app's settings."
                )
            }
        }

    /** Leaving this screen ends the call, so ask first. */
    private val leaveDuringCall = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("End call?")
                .setMessage("Leaving this screen will end the current call.")
                .setPositiveButton("End Call") { _, _ ->
                    viewModel.hangUp()
                    isEnabled = false
                    findNavController().navigateUp()
                }
                .setNegativeButton("Stay", null)
                .show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentVoipBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, leaveDuringCall)

        val localIp = VoipEngine.findLocalIp()
        binding.localAddressText.text = if (localIp.isEmpty()) {
            "Not connected to a network"
        } else {
            "$localIp : ${VoipEngine.SIP_PORT}"
        }
        if (savedInstanceState == null) {
            binding.portEditText.setText(VoipEngine.SIP_PORT.toString())
        }

        binding.ipEditText.doAfterTextChanged { binding.ipLayout.error = null }
        binding.portEditText.doAfterTextChanged { binding.portLayout.error = null }

        binding.callButton.setOnClickListener { startCall() }
        binding.endCallButton.setOnClickListener { viewModel.hangUp() }
        binding.answerButton.setOnClickListener { withMicPermission { viewModel.answer() } }
        binding.declineButton.setOnClickListener { viewModel.decline() }
        binding.speakerButton.setOnClickListener { viewModel.toggleSpeaker() }
        binding.muteButton.setOnClickListener { viewModel.toggleMute() }

        viewModel.ui.observe(viewLifecycleOwner, ::render)
        viewModel.log.observe(viewLifecycleOwner) { lines ->
            binding.logCard.isVisible = lines.isNotEmpty()
            binding.logText.text = lines
        }
    }

    private fun startCall() {
        val ip = binding.ipEditText.text?.toString()?.trim().orEmpty()
        val portText = binding.portEditText.text?.toString()?.trim().orEmpty()

        val ipError = VoipInputValidator.ipError(ip)
        val portError = VoipInputValidator.portError(portText)
        binding.ipLayout.error = ipError
        binding.portLayout.error = portError
        if (ipError != null || portError != null) return

        hideKeyboard()
        withMicPermission { viewModel.call(ip, portText.toInt()) }
    }

    private fun withMicPermission(action: () -> Unit) {
        val granted = ContextCompat.checkSelfPermission(
            requireContext(),
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            action()
        } else {
            afterMicPermission = action
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun render(ui: VoipUiState) {
        val state = ui.state
        val isIdle = state == VoipEngine.State.IDLE
        val isRinging = state == VoipEngine.State.RINGING
        val isInCall = state == VoipEngine.State.IN_CALL

        leaveDuringCall.isEnabled = !isIdle
        binding.root.keepScreenOn = !isIdle

        binding.statusTitle.text = when (state) {
            VoipEngine.State.IDLE -> if (ui.info.isEmpty()) "Ready" else "Disconnected"
            VoipEngine.State.CALLING -> "Calling"
            VoipEngine.State.RINGING -> "Incoming Call"
            VoipEngine.State.CONNECTING -> "Connecting"
            VoipEngine.State.IN_CALL -> "Connected"
        }
        // Color shows the call state at a glance.
        val statusColorAttr = when {
            isInCall -> androidx.appcompat.R.attr.colorPrimary
            isRinging -> com.google.android.material.R.attr.colorTertiary
            isIdle && ui.info.isNotEmpty() -> androidx.appcompat.R.attr.colorError
            else -> com.google.android.material.R.attr.colorOnSurface
        }
        binding.statusTitle.setTextColor(MaterialColors.getColor(binding.statusTitle, statusColorAttr))
        binding.statusDetail.text = ui.info.ifEmpty { "Enter the other device's IP address and port." }
        binding.statusProgress.isVisible =
            state == VoipEngine.State.CALLING || state == VoipEngine.State.CONNECTING

        binding.callTimer.isVisible = isInCall
        if (isInCall) {
            binding.callTimer.base = ui.connectedAtElapsedMs
            binding.callTimer.start()
        } else {
            binding.callTimer.stop()
        }

        binding.ipLayout.isEnabled = isIdle
        binding.portLayout.isEnabled = isIdle
        binding.callButton.isVisible = isIdle
        binding.endCallButton.isVisible = !isIdle && !isRinging
        binding.incomingActions.isVisible = isRinging
        binding.inCallControls.isVisible = isInCall

        binding.speakerButton.text = if (ui.speakerOn) "Speaker: On" else "Speaker: Off"
        binding.muteButton.text = if (ui.muted) "Unmute" else "Mute"
    }

    private fun hideKeyboard() {
        val manager = requireContext().getSystemService(InputMethodManager::class.java)
        manager?.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    private fun showAlert(title: String, message: String) {
        context?.let {
            MaterialAlertDialogBuilder(it)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show()
        }
    }

    override fun onDestroyView() {
        binding.callTimer.stop()
        super.onDestroyView()
        _binding = null
    }
}
