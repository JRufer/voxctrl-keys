package ai.voxctrl.keys

import ai.voxctrl.keys.core.PhoneAnswer
import ai.voxctrl.keys.core.PhoneContext
import ai.voxctrl.keys.core.PhoneDevice
import ai.voxctrl.keys.core.PhoneLocation
import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.CancellationSignal
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Reads the phone signals Vox AI may ask for (docs/protocol.md, "Phone
 * signals"), on the agent turn's own thread. Only switched-on signals whose
 * Android permission is granted are offered; [PhoneContext.answer] refuses the rest.
 */
object PhoneReader {
    /** A fix this recent is used as it is. */
    private const val FRESH_MS = 10 * 60 * 1000L

    /** How long to wait for a new fix before giving up. */
    private const val FIX_WAIT_MS = 8_000L

    /** How long to wait for the place's name. */
    private const val GEOCODE_WAIT_MS = 3_000L

    private val callbacks = Executors.newSingleThreadExecutor()

    /** The signals to offer on this turn. */
    fun offered(context: Context, prefs: Prefs): List<String> {
        val on = prefs.phoneSignalsOn().filterTo(mutableSetOf()) { allowed(context, it) }
        return PhoneContext.offered(on, prefs.hostedPhoneKinds)
    }

    /** Whether Android lets this app read [kind]. */
    fun allowed(context: Context, kind: String): Boolean = when (kind) {
        PhoneContext.LOCATION ->
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        PhoneContext.DEVICE -> true
        else -> false
    }

    /** One signal's answer; blocks for up to about 11 seconds. */
    fun read(context: Context, kind: String): PhoneAnswer = when (kind) {
        PhoneContext.LOCATION -> location(context)
        PhoneContext.DEVICE -> device(context)
        else -> PhoneAnswer.off(kind)
    }

    /** Battery, network and Do Not Disturb: no permission beyond the network state granted at install. */
    private fun device(context: Context): PhoneAnswer {
        val battery = context.getSystemService(BatteryManager::class.java)
        val level = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        val charging = battery?.isCharging
        val network = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            when {
                caps == null -> "offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> null
            }
        }.getOrNull()
        val dnd = context.getSystemService(NotificationManager::class.java)?.let {
            it.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                it.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }
        val answer = PhoneDevice(level, charging, network, dnd).answerJson()
        return if (answer == "{}") PhoneAnswer(false, "the phone could not tell") else PhoneAnswer(true, answer)
    }

    private fun location(context: Context): PhoneAnswer {
        if (!allowed(context, PhoneContext.LOCATION)) return PhoneAnswer(false, "Location permission is off for VoxCtrl Keys")
        val lm = context.getSystemService(LocationManager::class.java)
            ?: return PhoneAnswer(false, "this phone has no location service")
        if (!lm.isLocationEnabled) return PhoneAnswer(false, "Location is turned off on this phone")
        val fix = try {
            recent(lm) ?: current(lm)
        } catch (e: SecurityException) {
            return PhoneAnswer(false, "Location permission is off for VoxCtrl Keys")
        } ?: return PhoneAnswer(false, "the phone could not find where it is right now")
        val place = place(context, fix)
        val location = PhoneLocation.of(fix.latitude, fix.longitude, place?.locality ?: place?.subAdminArea, place?.adminArea, place?.countryCode)
            ?: return PhoneAnswer(false, "the phone could not find where it is right now")
        return PhoneAnswer(true, location.answerJson())
    }

    /** Providers that work with approximate location, best first. */
    private fun providers(lm: LocationManager): List<String> {
        val out = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.hasProvider(LocationManager.FUSED_PROVIDER)) {
            out.add(LocationManager.FUSED_PROVIDER)
        }
        out.add(LocationManager.NETWORK_PROVIDER)
        // Android 12+ hands an approximate-only app a coarsened GPS fix too.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) out.add(LocationManager.GPS_PROVIDER)
        return out.filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
    }

    @Suppress("MissingPermission")
    private fun recent(lm: LocationManager): Location? {
        val now = System.currentTimeMillis()
        return (providers(lm) + LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { now - it.time in 0..FRESH_MS }
            .maxByOrNull { it.time }
    }

    @Suppress("MissingPermission", "DEPRECATION")
    private fun current(lm: LocationManager): Location? {
        val provider = providers(lm).firstOrNull() ?: return null
        val latch = CountDownLatch(1)
        var found: Location? = null
        val cancel = CancellationSignal()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lm.getCurrentLocation(provider, cancel, callbacks) { loc ->
                found = loc
                latch.countDown()
            }
        } else {
            // Android 10's LocationListener has no default methods: implement them all.
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    found = location
                    latch.countDown()
                }

                override fun onProviderEnabled(provider: String) = Unit

                override fun onProviderDisabled(provider: String) = Unit

                @Deprecated("Deprecated in Android")
                override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
            }
            lm.requestSingleUpdate(provider, listener, android.os.Looper.getMainLooper())
            if (!latch.await(FIX_WAIT_MS, TimeUnit.MILLISECONDS)) lm.removeUpdates(listener)
            return found
        }
        if (!latch.await(FIX_WAIT_MS, TimeUnit.MILLISECONDS)) cancel.cancel()
        return found
    }

    /**
     * The place's name from the phone's own geocoder, when it has one; null
     * otherwise. It is asked with the rounded coordinates that go to Vox AI,
     * never the fix itself: on most phones the geocoder is a Google service.
     */
    @Suppress("DEPRECATION")
    private fun place(context: Context, fix: Location): Address? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.getDefault())
        val lat = Math.round(fix.latitude * 100) / 100.0
        val lon = Math.round(fix.longitude * 100) / 100.0
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val latch = CountDownLatch(1)
                var found: Address? = null
                geocoder.getFromLocation(
                    lat,
                    lon,
                    1,
                    object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) {
                            found = addresses.firstOrNull()
                            latch.countDown()
                        }

                        override fun onError(errorMessage: String?) {
                            latch.countDown()
                        }
                    },
                )
                latch.await(GEOCODE_WAIT_MS, TimeUnit.MILLISECONDS)
                found
            } else {
                geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
            }
        } catch (e: Exception) {
            null
        }
    }
}
