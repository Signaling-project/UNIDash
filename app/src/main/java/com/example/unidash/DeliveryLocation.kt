package com.example.unidash

import android.content.Context
import android.location.Geocoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/** Distance maths, free of Android classes so it can be unit tested. */
object GeoDistance {
    private const val EARTH_RADIUS_KM = 6371.0

    /** Great-circle (haversine) distance between two coordinates, in kilometres. */
    fun kmBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_KM * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** Rounds to 3 decimals (about 100 m), so a shop's exact position is not published. */
    fun coarse(value: Double): Double = (value * 1000).roundToLong() / 1000.0
}

/** Result of converting an address into coordinates. */
sealed class GeocodeResult {
    data class Found(val latitude: Double, val longitude: Double) : GeocodeResult()

    /** The geocoder worked but does not recognise this address. */
    object NotFound : GeocodeResult()

    /** No geocoder on this device, no network, or the lookup timed out. */
    object Unavailable : GeocodeResult()
}

/** Converts typed addresses to coordinates with Android's built-in Geocoder. */
object AddressGeocoder {
    private const val LOOKUP_TIMEOUT_MS = 4000L

    @Suppress("DEPRECATION") // The replacement API requires Android 13; minSdk is 24.
    suspend fun lookup(context: Context, address: String): GeocodeResult {
        if (address.isBlank()) return GeocodeResult.NotFound
        if (!Geocoder.isPresent()) return GeocodeResult.Unavailable

        val appContext = context.applicationContext
        return withTimeoutOrNull(LOOKUP_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                try {
                    val match = Geocoder(appContext, Locale.getDefault())
                        .getFromLocationName(address, 1)
                        ?.firstOrNull()
                    if (match != null && match.hasLatitude() && match.hasLongitude()) {
                        GeocodeResult.Found(match.latitude, match.longitude)
                    } else {
                        GeocodeResult.NotFound
                    }
                } catch (error: java.io.IOException) {
                    GeocodeResult.Unavailable
                } catch (error: IllegalArgumentException) {
                    GeocodeResult.NotFound
                }
            }
        } ?: GeocodeResult.Unavailable
    }
}
