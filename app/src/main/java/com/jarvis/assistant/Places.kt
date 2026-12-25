package com.jarvis.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/** Where the phone is, and Google Maps: search, nearby places and directions. */
object Places {
    fun hasPermission(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @Suppress("MissingPermission")
    private fun lastKnown(lm: LocationManager): Location? {
        var best: Location? = null
        for (p in lm.getProviders(true)) {
            val l = try { lm.getLastKnownLocation(p) } catch (e: Exception) { null } ?: continue
            if (best == null || l.time > best!!.time) best = l
        }
        return best
    }

    /** A fresh fix if the phone can give one quickly, otherwise the last one it knew. */
    @Suppress("MissingPermission")
    suspend fun current(c: Context): Location? {
        if (!hasPermission(c)) return null
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val old = lastKnown(lm)
        if (old != null && System.currentTimeMillis() - old.time < 60_000) return old
        val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).firstOrNull {
            try { lm.isProviderEnabled(it) } catch (e: Exception) { false }
        } ?: return old
        if (Build.VERSION.SDK_INT < 30) return old
        val fresh = withTimeoutOrNull(12_000) {
            suspendCancellableCoroutine<Location?> { cont ->
                val cancel = android.os.CancellationSignal()
                cont.invokeOnCancellation { cancel.cancel() }
                try {
                    lm.getCurrentLocation(provider, cancel, c.mainExecutor) { cont.resume(it) }
                } catch (e: Exception) { cont.resume(null) }
            }
        }
        return fresh ?: old
    }

    private fun address(c: Context, l: Location): String? = try {
        if (!Geocoder.isPresent()) null else {
            @Suppress("DEPRECATION")
            Geocoder(c, Locale.getDefault()).getFromLocation(l.latitude, l.longitude, 1)?.firstOrNull()?.let { a ->
                (0..a.maxAddressLineIndex).map { a.getAddressLine(it) }.joinToString(", ").ifBlank { null }
            }
        }
    } catch (e: Exception) { null }

    suspend fun whereAmI(c: Context): String {
        if (!hasPermission(c)) return "I don't have location permission. Ask the user to allow Location for Jarvis in the phone's app settings."
        val l = current(c) ?: return "I couldn't get a location fix. Location may be switched off, or the phone has no signal for it yet."
        val ageMin = (System.currentTimeMillis() - l.time) / 60000
        val addr = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { address(c, l) }
        val coords = "%.5f, %.5f".format(Locale.US, l.latitude, l.longitude)
        return buildString {
            append(if (addr != null) "The user is at $addr (coordinates $coords)" else "The user's coordinates are $coords, with no street address available")
            append(", accurate to about ${l.accuracy.toInt()} metres")
            if (ageMin >= 2) append(", from ${ageMin} minutes ago")
            append(".")
        }
    }

    private fun launch(c: Context, i: Intent): Boolean = try {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        c.startActivity(i); true
    } catch (e: Exception) { false }

    private fun mapsIntent(uri: String) = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage("com.google.android.apps.maps")

    private fun open(c: Context, uri: String): Boolean = launch(c, mapsIntent(uri)) || launch(c, Intent(Intent.ACTION_VIEW, Uri.parse(uri)))

    /** Opens Google Maps on a search ("coffee shop", "Jollibee near me") around the user. */
    fun search(c: Context, query: String): String {
        val ok = open(c, "geo:0,0?q=" + Uri.encode(query))
        return if (ok) "Opened Google Maps searching for $query." else "Couldn't open Google Maps."
    }

    /** Opens directions; mode is driving, walking, transit or bicycling. */
    fun directions(c: Context, destination: String, mode: String): String {
        val m = when (mode.lowercase()) { "walking", "walk" -> "walking"; "transit", "bus", "train" -> "transit"; "bicycling", "bike", "cycling" -> "bicycling"; else -> "driving" }
        val ok = open(c, "https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(destination) + "&travelmode=" + m)
        return if (ok) "Opened Google Maps with $m directions to $destination. The user taps Start to begin." else "Couldn't open Google Maps."
    }

    /** Starts spoken turn-by-turn driving navigation. */
    fun navigate(c: Context, destination: String): String {
        val ok = launch(c, Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(destination))).setPackage("com.google.android.apps.maps")) ||
            open(c, "https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(destination) + "&travelmode=driving")
        return if (ok) "Started navigation to $destination in Google Maps." else "Couldn't open Google Maps."
    }

    /** Shares the current position as a Google Maps link by opening the share sheet. The user picks who gets it. */
    suspend fun shareLocation(c: Context): String {
        val l = current(c) ?: return "I couldn't get a location fix to share."
        val link = "https://maps.google.com/?q=${l.latitude},${l.longitude}"
        val send = Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "My location: $link"), "Share location")
        return if (launch(c, send)) "Opened the share sheet with the user's location link; they choose who gets it." else "Couldn't open the share sheet."
    }
}
