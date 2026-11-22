package com.example.unidash

/** Validates the destination typed on the VoIP screen. Returns an error, or null if valid. */
object VoipInputValidator {

    private const val MIN_PORT = 1
    private const val MAX_PORT = 65535

    fun ipError(text: String): String? {
        val value = text.trim()
        if (value.isEmpty()) return "Enter the destination IP address."

        val parts = value.split(".")
        val octets = parts.map { part ->
            // Leading zeros are refused because some systems read them as octal.
            val isCanonical = part.length in 1..3 && part.all { it in '0'..'9' } &&
                    (part.length == 1 || part[0] != '0')
            if (isCanonical) part.toInt() else -1
        }
        if (parts.size != 4 || octets.any { it !in 0..255 }) {
            return "Enter a valid IPv4 address, like 192.168.1.20."
        }

        val first = octets[0]
        return when {
            first == 0 -> "This address cannot be called."
            first == 127 -> "This is your own device. Enter the other device's IP address."
            first in 224..239 -> "Multicast addresses cannot be called."
            first >= 240 -> "This address cannot be called."
            else -> null
        }
    }

    fun portError(text: String): String? {
        val value = text.trim()
        if (value.isEmpty()) return "Enter the destination port."
        val port = value.takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()
        return if (port == null || port !in MIN_PORT..MAX_PORT) {
            "Port must be a number from $MIN_PORT to $MAX_PORT."
        } else {
            null
        }
    }
}
