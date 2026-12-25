package dev.screenlens

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.Executors

/**
 * Notes where the reader stops. It asks for a position every few minutes while they move. Once they stay somewhere it
 * asks no more, until the phone's own motion sensor, which costs next to nothing, says they left.
 */
class PlaceService : Service() {
    private val desk = Executors.newSingleThreadExecutor()
    // Used on the desk only.
    private var walk = Walk()
    private var stop = 0L // the saved stop we are at
    private var began = 0L // when that stop began, so a new one is noticed
    private var misses = 0
    private var settled = 0 // positions since the phone last moved that were still at the stop
    private var seeded = false; private var checked = false
    private var alive = 0L // when tracking last worked, before this
    private var round = 0
    // Used on the main thread only.
    private var armed = false
    private var over = false
    @Volatile private var calm = false // resting because they stay, with the sensor watching; not because there is no signal
    @Volatile private var watched = false // the sensor would have said if the phone had moved

    private val alarms by lazy { getSystemService(AlarmManager::class.java) }
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val mover by lazy { sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) }
    private val lock by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cando:place").apply { setReferenceCounted(false) } }
    private val tick = AlarmManager.OnAlarmListener { look() }

    private val moved = object : TriggerEventListener() {
        override fun onTrigger(e: TriggerEvent?) {
            armed = false
            if (over) return
            lock.acquire(10_000)
            desk.execute { runCatching { still(); misses = 0; settled = 0 }; Lens.main.post { again(90_000); free() } } // by then they are on their way, or only went to another room
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == OFF) { Lens.store.track = false; quit(); return START_NOT_STICKY }
        if (!Lens.store.track || !Lens.places.allowed) { quit(); return START_NOT_STICKY }
        if (on) return START_STICKY
        // Android may refuse when it restarts this by itself. The next time a page of the app opens, it starts again.
        try { startForeground(2, notice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) } catch (_: Exception) { quit(); return START_NOT_STICKY }
        on = true; changed?.invoke()
        round = Lens.places.round; alive = Lens.store.tracked
        look()
        return START_STICKY
    }

    /** One position. The phone stays awake for it, but not for longer than it can take. */
    private fun look() {
        if (over) return
        lock.acquire(60_000)
        desk.execute {
            runCatching { step() }
            val rest = misses >= 3 || walk.staying && !walk.doubtful && settled >= 2 && misses == 0; val well = misses == 0; val wait = EVERY * (misses + 1)
            Lens.main.post { if (!over) { if (rest) lie(well) else again(wait) }; free() } // the alarm is set before the phone may sleep
        }
    }
    private fun free() { runCatching { lock.release() } }

    private fun step() {
        still()
        val l = Lens.places.find()
        val now = System.currentTimeMillis()
        fresh()
        // Say honestly when nothing was watched: Android had stopped this, or let it sleep.
        val before = if (checked) Lens.store.tracked else alive
        checked = true
        val gap = before in 1 until now - HOLE
        if (gap) { Lens.places.add(Place.GAP, before, now, .0, .0, 0f, round); walk = Walk(); stop = 0; alive = 0 }
        Lens.store.tracked = now
        if (!Lens.store.track) { Lens.store.tracked = 0; return }
        if (l == null || l.accuracy > Walk.WORST) { misses++; return }
        if (!seeded) { // the same place as just before a short pause is one stop
            seeded = true
            val s = if (alive == 0L) null else Lens.places.lastStop()?.takeIf { alive - it.till < HOLE && PlaceLogic.metres(it.lat, it.lon, l.latitude, l.longitude) <= Walk.NEAR }
            if (s != null) { walk.resume(s.lat, s.lon, s.at, s.till); stop = s.id; began = s.at }
        }
        misses = 0; settled++
        walk.fix(now, l.latitude, l.longitude, l.accuracy)
        save()
    }

    /** Everything was deleted: begin again, so nothing from before comes back. */
    private fun fresh() { if (round != Lens.places.round) { round = Lens.places.round; walk = Walk(); stop = 0; began = 0; settled = 0; alive = 0 } }

    /** The sensor was watching all the time, so they were here until now. */
    private fun still() {
        if (!watched) return
        val here = calm; watched = false; calm = false
        fresh(); Lens.store.tracked = System.currentTimeMillis()
        if (here) { walk.still(System.currentTimeMillis()); save() }
    }

    private fun save() {
        if (!walk.staying) return
        if (stop != 0L && began == walk.since) { Lens.places.stretch(stop, walk.last); return } // if it was deleted, it stays deleted
        val id = Lens.places.add(Place.STOP, walk.since, walk.last, walk.lat, walk.lon, 0f, round)
        if (id == 0L) return
        began = walk.since; stop = id
        Lens.places.nameAll { changed?.invoke() }
        Lens.main.post { changed?.invoke() }
    }

    /** Nothing more to find out here: at a stop, or somewhere without any signal. */
    private fun lie(well: Boolean) {
        if (!armed) armed = mover != null && sensors.requestTriggerSensor(moved, mover)
        calm = armed && well; watched = armed
        again(if (armed) 45 * 60_000L else 10 * 60_000L) // in case the sensor sleeps through it
    }

    private fun again(ms: Long) {
        if (over) return
        alarms.cancel(tick)
        val at = SystemClock.elapsedRealtime() + ms
        // In deep sleep Android holds these back. The phone only sleeps that deeply when it lies still, and moving ends it.
        try { alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, "cando:place", tick, Lens.main) }
        catch (_: SecurityException) { alarms.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, 10 * 60_000, "cando:place", tick, Lens.main) }
    }

    private fun quit() { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }

    override fun onDestroy() {
        over = true; on = false
        alarms.cancel(tick); mover?.let { sensors.cancelTriggerSensor(moved, it) }
        desk.shutdown(); free()
        if (!Lens.store.track) Lens.store.tracked = 0 // turned off on purpose is not a gap
        changed?.invoke()
        super.onDestroy()
    }

    private fun notice(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("place", "Places", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        return Notification.Builder(this, "place").setSmallIcon(R.drawable.ic_trip).setContentTitle("Saving where you stop").setContentText("On this phone only")
            .setOngoing(true).setCategory(Notification.CATEGORY_SERVICE).setColor(Ui.ACCENT)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, PlacesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, "Turn off", PendingIntent.getService(this, 3, Intent(this, PlaceService::class.java).setAction(OFF), PendingIntent.FLAG_IMMUTABLE)).build()).build()
    }

    companion object {
        private const val OFF = "off"; private const val EVERY = 3 * 60_000L; private const val HOLE = 3_600_000L
        @Volatile var on = false; private set
        /** Called on the main thread by the page that shows it. */
        var changed: (() -> Unit)? = null

        /** Starts it if it should run. Only works while a page of the app is open: that is Android's rule. */
        fun ensure(c: Context) { if (Lens.store.track && Lens.places.allowed) runCatching { c.startService(Intent(c, PlaceService::class.java)) } }
        fun end(c: Context) { c.stopService(Intent(c, PlaceService::class.java)) }
    }
}
