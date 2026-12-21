package ai.voxctrl.keys

import ai.voxctrl.keys.core.Labelled
import ai.voxctrl.keys.core.PhoneAnswer
import ai.voxctrl.keys.core.PhoneCalendar
import ai.voxctrl.keys.core.PhoneContact
import ai.voxctrl.keys.core.PhoneContacts
import ai.voxctrl.keys.core.PhoneContext
import ai.voxctrl.keys.core.PhoneDevice
import ai.voxctrl.keys.core.PhoneEvent
import ai.voxctrl.keys.core.PhoneLocation
import ai.voxctrl.keys.core.PhoneQuery
import android.Manifest
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.CancellationSignal
import android.provider.CalendarContract
import android.provider.ContactsContract
import java.time.ZoneId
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
        PhoneContext.CALENDAR ->
            context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        PhoneContext.CONTACTS ->
            context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        else -> false
    }

    /** The Android permission a signal's switch asks for; null when it needs none. */
    fun permission(kind: String): String? = when (kind) {
        PhoneContext.LOCATION -> Manifest.permission.ACCESS_COARSE_LOCATION
        PhoneContext.CALENDAR -> Manifest.permission.READ_CALENDAR
        PhoneContext.CONTACTS -> Manifest.permission.READ_CONTACTS
        else -> null
    }

    /** One signal's answer; blocks for up to about 11 seconds. */
    fun read(context: Context, kind: String, query: PhoneQuery = PhoneQuery()): PhoneAnswer = when (kind) {
        PhoneContext.LOCATION -> location(context)
        PhoneContext.DEVICE -> device(context)
        PhoneContext.CALENDAR -> calendar(context, query)
        PhoneContext.CONTACTS -> contacts(context, query)
        else -> PhoneAnswer.off(kind)
    }

    /**
     * The events of every calendar synced to the phone in the asked range
     * (at most a week): title, times, all-day and place only. Attendees and
     * notes are never read.
     */
    private fun calendar(context: Context, query: PhoneQuery): PhoneAnswer {
        if (!allowed(context, PhoneContext.CALENDAR)) return PhoneAnswer(false, "Calendar permission is off for VoxCtrl Keys")
        val zone = ZoneId.systemDefault()
        val (begin, end) = query.range(zone)
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, begin)
            ContentUris.appendId(it, end)
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_LOCATION,
        )
        val events = mutableListOf<PhoneEvent>()
        try {
            context.contentResolver.query(
                uri,
                projection,
                "${CalendarContract.Instances.VISIBLE} = 1",
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                // A few more than are sent, so the answer can say there are more.
                while (c.moveToNext() && events.size <= PhoneCalendar.MAX_EVENTS) {
                    events.add(PhoneEvent(c.getString(0), c.getLong(1), c.getLong(2), c.getInt(3) != 0, c.getString(4)))
                }
            }
        } catch (e: SecurityException) {
            return PhoneAnswer(false, "Calendar permission is off for VoxCtrl Keys")
        }
        return PhoneAnswer(true, PhoneCalendar.answerJson(events, zone))
    }

    /**
     * Up to five contacts whose name matches, with their numbers and email
     * addresses. Android's own name filter does the matching; nothing else
     * from the address book is read.
     */
    private fun contacts(context: Context, query: PhoneQuery): PhoneAnswer {
        if (!allowed(context, PhoneContext.CONTACTS)) return PhoneAnswer(false, "Contacts permission is off for VoxCtrl Keys")
        val name = query.lookupName() ?: return PhoneAnswer(false, "no name was given to look up")
        val resolver = context.contentResolver
        val found = linkedMapOf<Long, String>()
        try {
            resolver.query(
                Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(name)),
                arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
                null,
                null,
                null,
            )?.use { c ->
                while (c.moveToNext() && found.size < PhoneContacts.MAX_CONTACTS) {
                    val display = c.getString(1) ?: continue
                    found[c.getLong(0)] = display
                }
            }
            if (found.isEmpty()) return PhoneAnswer(true, PhoneContacts.answerJson(emptyList()))
            val ids = found.keys.joinToString(",")
            val phones = values(
                resolver,
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.LABEL,
                ids,
            ) { type, label -> ContactsContract.CommonDataKinds.Phone.getTypeLabel(context.resources, type, label).toString() }
            val emails = values(
                resolver,
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                ContactsContract.CommonDataKinds.Email.ADDRESS,
                ContactsContract.CommonDataKinds.Email.TYPE,
                ContactsContract.CommonDataKinds.Email.LABEL,
                ids,
            ) { type, label -> ContactsContract.CommonDataKinds.Email.getTypeLabel(context.resources, type, label).toString() }
            val contacts = found.map { (id, display) -> PhoneContact(display, phones[id].orEmpty(), emails[id].orEmpty()) }
            return PhoneAnswer(true, PhoneContacts.answerJson(contacts))
        } catch (e: SecurityException) {
            return PhoneAnswer(false, "Contacts permission is off for VoxCtrl Keys")
        }
    }

    /** Numbers or addresses of the contacts in [ids] (numeric, joined by commas), by contact. */
    private fun values(
        resolver: android.content.ContentResolver,
        uri: Uri,
        contactId: String,
        value: String,
        type: String,
        label: String,
        ids: String,
        typeLabel: (Int, String?) -> String,
    ): Map<Long, List<Labelled>> {
        val out = mutableMapOf<Long, MutableList<Labelled>>()
        resolver.query(uri, arrayOf(contactId, value, type, label), "$contactId IN ($ids)", null, null)?.use { c ->
            while (c.moveToNext()) {
                val v = c.getString(1) ?: continue
                out.getOrPut(c.getLong(0)) { mutableListOf() }.add(Labelled(typeLabel(c.getInt(2), c.getString(3)), v))
            }
        }
        return out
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
