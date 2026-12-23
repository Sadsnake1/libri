package libri.core.stats

import libri.core.platform.Storage
import libri.core.util.keepUnknown
import java.util.Calendar
import java.util.TimeZone

/*
 * Reading and listening statistics, kept per day on the phone. Reading time is counted between page turns and taps, at
 * most MAX_PAGE_MS a page, so a book left open does not count. Listening time is what the player actually played.
 */

data class ItemTime(val ms: Long, val pages: Int)

/** One day's numbers, in ms. The oldest days kept have none of the optional ones. */
data class DayStats(
    val read: Long = 0,
    val listen: Long = 0,
    /** Pages turned after at least MIN_PAGE_MS. */
    val pages: Int = 0,
    /** Keyed "book:<id>" and "audio:<id>". */
    val items: Map<String, ItemTime>? = null,
    /** Reading and listening together, per hour of the day (24). */
    val hours: List<Long>? = null,
    /** Of those, the listening; a day can have the hours without them. */
    val listenHours: List<Long>? = null,
    /** The longest run with no gap over SITTING_GAP_MS. */
    val longest: Long? = null,
)

private const val SITTING_GAP_MS = 5 * 60_000L

data class StatsData(
    /** By local date, "2026-11-17", in the order they were kept. */
    val days: Map<String, DayStats>,
)

/** The most one page (or one pause between taps) counts for. */
const val MAX_PAGE_MS = 120_000L

/** A page turned sooner than this was skimmed, not read. */
private const val MIN_PAGE_MS = 3_000L

private val DAY_KEY = Regex("^\\d{4}-\\d{2}-\\d{2}$")
private val ITEM_KEY = Regex("^(book|audio):")
private val EMPTY = DayStats()

/** The whole history in one record, as older versions and their exports keep it: read, then replaced by the months. */
private const val STATS_KEY = "stats"

/** A month of the history per record ("stats:2026-11"), so a save writes only the month that changed. */
private const val MONTH_PREFIX = "stats:"
private fun monthOf(day: String) = day.take(7)

private const val SAVE_AFTER_MS = 30_000L

private fun calendarAt(at: Long, zone: TimeZone): Calendar = Calendar.getInstance(zone).apply { timeInMillis = at }

/** Local midnight of a day in `zone`; a month or a day past its end runs on into the next, as JavaScript's Date does. */
internal fun localDate(year: Int, month: Int, day: Int, zone: TimeZone): Long = Calendar.getInstance(zone).run {
    clear()
    set(year, month, day)
    timeInMillis
}

/** "YYYY-MM-DD". */
fun dayKey(at: Long, zone: TimeZone = TimeZone.getDefault()): String {
    val c = calendarAt(at, zone)
    val m = (c.get(Calendar.MONTH) + 1).toString().padStart(2, '0')
    val d = c.get(Calendar.DAY_OF_MONTH).toString().padStart(2, '0')
    return "${c.get(Calendar.YEAR)}-$m-$d"
}

/** A stored amount: 0 for anything but a number above it. */
private fun amount(value: Any?): Double {
    val n = (value as? Number)?.toDouble() ?: return 0.0
    return if (n.isFinite() && n > 0) n else 0.0
}

private fun ms(value: Any?): Long = Math.round(amount(value))

private fun hoursFrom(value: Any?): List<Long>? = (value as? List<*>)?.takeIf { it.size == 24 }?.map { ms(it) }

private fun parseDay(stored: Map<*, *>): DayStats {
    var items: Map<String, ItemTime>? = null
    val storedItems = stored["items"]
    if (storedItems is Map<*, *>) {
        val kept = LinkedHashMap<String, ItemTime>()
        for ((key, time) in storedItems) {
            if (key is String && ITEM_KEY.containsMatchIn(key) && time is Map<*, *>) kept[key] = ItemTime(ms(time["ms"]), Math.round(amount(time["pages"])).toInt())
        }
        if (kept.isNotEmpty()) items = kept
    }
    val longest = ms(stored["longest"])
    return DayStats(
        read = ms(stored["read"]), listen = ms(stored["listen"]), pages = Math.round(amount(stored["pages"])).toInt(),
        items = items, hours = hoursFrom(stored["hours"]), listenHours = hoursFrom(stored["listenHours"]),
        longest = if (longest > 0) longest else null,
    )
}

fun parseStats(value: Any?): StatsData {
    val days = LinkedHashMap<String, DayStats>()
    val stored = (value as? Map<*, *>)?.get("days")
    if (stored is Map<*, *>) {
        for ((key, day) in stored) if (key is String && DAY_KEY.matches(key) && day is Map<*, *>) days[key] = parseDay(day)
    }
    return StatsData(days)
}

fun dayJson(day: DayStats): Map<String, Any?> {
    val out = linkedMapOf<String, Any?>("read" to day.read, "listen" to day.listen, "pages" to day.pages)
    day.items?.let { items -> out["items"] = items.mapValues { (_, t) -> linkedMapOf("ms" to t.ms, "pages" to t.pages) } }
    day.hours?.let { out["hours"] = it }
    day.listenHours?.let { out["listenHours"] = it }
    day.longest?.let { out["longest"] = it }
    return out
}

/** The history as it is stored: {"days": {"2026-11-17": {…}}}. */
fun statsJson(data: StatsData): Map<String, Any?> = mapOf("days" to data.days.mapValues { (_, d) -> dayJson(d) })

/** A day's fields this version writes ([dayJson]). */
private val DAY_FIELDS = setOf("read", "listen", "pages", "items", "hours", "listenHours", "longest")

/**
 * A month as stored, keeping what a later version wrote in it: unknown fields, items neither "book:" nor "audio:", and
 * days whose key this version cannot read. A day or item this version reads and no longer has stays gone.
 */
fun monthRecord(days: Map<String, DayStats>, stored: Any?): Map<String, Any?> {
    val ours = statsJson(StatsData(days))
    val old = stored as? Map<*, *> ?: return ours
    val oldDays = old["days"] as? Map<*, *> ?: return keepUnknown(old, ours, setOf("days"))
    @Suppress("UNCHECKED_CAST")
    val out = LinkedHashMap<String, Any?>()
    for ((key, day) in ours["days"] as Map<String, Map<String, Any?>>) {
        val was = oldDays[key] as? Map<*, *>
        var kept = keepUnknown(was, day, DAY_FIELDS)
        val wasItems = was?.get("items") as? Map<*, *>
        if (wasItems != null) {
            val unknown = wasItems.filter { (k, _) -> k is String && !ITEM_KEY.containsMatchIn(k) }
            if (unknown.isNotEmpty()) {
                val items = LinkedHashMap<String, Any?>()
                (kept["items"] as? Map<*, *>)?.forEach { (k, v) -> items[k.toString()] = v }
                unknown.forEach { (k, v) -> items[k.toString()] = v }
                kept = LinkedHashMap(kept).apply { put("items", items) }
            }
        }
        out[key] = kept
    }
    for ((key, day) in oldDays) if (key is String && key !in out && !DAY_KEY.matches(key)) out[key] = day
    return keepUnknown(old, mapOf("days" to out), setOf("days"))
}

private fun addTimes(a: ItemTime?, b: ItemTime) = ItemTime((a?.ms ?: 0) + b.ms, (a?.pages ?: 0) + b.pages)
private fun addHours(a: List<Long>?, b: List<Long>): List<Long> = List(24) { h -> (a?.getOrNull(h) ?: 0) + (b.getOrNull(h) ?: 0) }
private fun addToHour(hours: List<Long>?, hour: Int, ms: Long): List<Long> = List(24) { h -> (hours?.getOrNull(h) ?: 0) + if (h == hour) ms else 0 }

/** Where an amount added to a day belongs: its item, its hour, and the sitting it is part of so far (ms). */
data class DayAt(val item: String? = null, val hour: Int? = null, val sitting: Long? = null)

/** Adds `add` (a whole day merges its items, hours and longest too) to one day, placed by `at`. */
fun addToDay(data: StatsData, key: String, add: DayStats, at: DayAt? = null): StatsData {
    val day = data.days[key] ?: EMPTY
    val ms = add.read + add.listen
    var items = day.items
    var hours = day.hours
    var listenHours = day.listenHours
    var longest = day.longest
    if (add.items != null) {
        val merged = LinkedHashMap(items ?: emptyMap())
        for ((item, time) in add.items) merged[item] = addTimes(merged[item], time)
        items = merged
    }
    if (add.hours != null) hours = addHours(hours, add.hours)
    if (add.listenHours != null) listenHours = addHours(listenHours, add.listenHours)
    if (add.longest != null && add.longest != 0L) longest = maxOf(longest ?: 0, add.longest)
    val item = at?.item
    if (!item.isNullOrEmpty() && (ms > 0 || add.pages > 0)) {
        items = LinkedHashMap(items ?: emptyMap()).apply { put(item, addTimes(get(item), ItemTime(ms, add.pages))) }
    }
    if (at?.hour != null && ms > 0) {
        hours = addToHour(hours, at.hour, ms)
        if (add.listen > 0) listenHours = addToHour(listenHours, at.hour, add.listen)
    }
    if (at?.sitting != null && at.sitting > (longest ?: 0)) longest = at.sitting
    val next = day.copy(read = day.read + add.read, listen = day.listen + add.listen, pages = day.pages + add.pages, items = items, hours = hours, listenHours = listenHours, longest = longest)
    return StatsData(LinkedHashMap(data.days).apply { put(key, next) })
}

/** Books (reading time, pages) or audiobooks (listening time); none given (null) means both. */
object StatsKind {
    const val READ = "read"
    const val LISTEN = "listen"
}

/** A day counts (for the streak and the active days) from a minute. */
const val ACTIVE_MS = 60_000L

/** A day's time of `kind` (a StatsKind), or of both when null. */
fun timeOf(day: DayStats?, kind: String? = null): Long {
    if (day == null) return 0
    return when (kind) {
        StatsKind.READ -> day.read
        StatsKind.LISTEN -> day.listen
        else -> day.read + day.listen
    }
}

fun isActive(day: DayStats?, kind: String? = null): Boolean = timeOf(day, kind) >= ACTIVE_MS

/** A day key's local midnight. */
internal fun keyDate(key: String, zone: TimeZone): Long {
    val parts = key.split('-').map { it.toIntOrNull() ?: 0 }
    return localDate(parts.getOrElse(0) { 0 }, parts.getOrElse(1) { 1 } - 1, parts.getOrElse(2) { 1 }, zone)
}

/** A day's weekday as JavaScript numbers it: 0 for Sunday. */
internal fun jsWeekday(c: Calendar): Int = c.get(Calendar.DAY_OF_WEEK) - 1

/** The day of the month of the Monday of `c`'s week (0 or less when it falls in the month before). */
private fun mondayOf(c: Calendar): Int = c.get(Calendar.DAY_OF_MONTH) - (c.get(Calendar.DAY_OF_WEEK) + 5) % 7

/** One point of the week's chart: a day. */
data class StatsPoint(
    /** Local midnight of the day. */
    val date: Long,
    val read: Long,
    val listen: Long,
    /** Today. */
    val current: Boolean,
    /** Still to come: not drawn. */
    val future: Boolean,
)

/** What the Stats page shows for this week: the chart's points, Monday to Sunday, and the time read and listened so far. */
data class WeekStats(val points: List<StatsPoint>, val read: Long, val listen: Long)

/** This week's numbers for the Stats page; `today` is any moment in it. */
fun weekStats(data: StatsData, today: Long, zone: TimeZone = TimeZone.getDefault()): WeekStats {
    val c = calendarAt(today, zone)
    val y = c.get(Calendar.YEAR)
    val m = c.get(Calendar.MONTH)
    val todayDate = c.get(Calendar.DAY_OF_MONTH)
    val monday = mondayOf(c)
    // A `date` may lie in the month before or after.
    val points = List(7) { i ->
        val date = monday + i
        val key = dayKey(localDate(y, m, date, zone), zone)
        val day = data.days[key]
        StatsPoint(keyDate(key, zone), day?.read ?: 0, day?.listen ?: 0, current = date == todayDate, future = date > todayDate)
    }
    var read = 0L
    var listen = 0L
    for (p in points) if (!p.future) { read += p.read; listen += p.listen }
    return WeekStats(points, read, listen)
}

fun hasAny(data: StatsData, kind: String? = null): Boolean = data.days.values.any { isActive(it, kind) }

/** The time left in an audiobook over its files; null while a length is unknown. */
fun audioLeft(durationsMs: List<Long>, index: Int, positionMs: Long): Long? {
    if (durationsMs.isEmpty() || durationsMs.any { it < 0 }) return null
    val i = index.coerceIn(0, durationsMs.size - 1)
    val leftInFile = maxOf(0L, durationsMs[i] - positionMs)
    return durationsMs.drop(i + 1).fold(leftInFile) { left, d -> left + d }
}

/** "42 min", "1h 05", "0 min"; also the player's time left ("27h 59"). */
fun formatDuration(ms: Long): String {
    val minutes = Math.floorDiv(ms, 60_000L)
    if (minutes < 60) return "$minutes min"
    return "${minutes / 60}h ${(minutes % 60).toString().padStart(2, '0')}"
}

/** "1h 22", "58m". */
fun chartTime(ms: Long): String {
    val minutes = Math.floorDiv(ms, 60_000L)
    return if (minutes < 60) "${minutes}m" else formatDuration(ms)
}

/** Time heard as the player counted it, on its day ("2026-11-17") and hour, for its audiobook. */
data class Heard(val day: String, val hour: Int, val id: String, val ms: Long)

/**
 * The running statistics, saved now and then. The counting calls only add up in memory and may come from the main
 * thread; [load], [snapshot], [flush], [renameItem] and the saves `later` runs block, on the database thread.
 * `later(ms, task)` runs a task once after `ms` on the database thread and returns what cancels it.
 */
class Stats(
    private val storage: Storage,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> TimeZone = { TimeZone.getDefault() },
    private val later: (ms: Long, task: () -> Unit) -> (() -> Unit) = { _, _ -> {} },
) {
    private val lock = Any()
    private val loadLock = Any()
    private var data = StatsData(emptyMap())

    /** Only once the saved history is read may this session's numbers be written back. */
    @Volatile private var loaded = false
    private var readingSince: Long? = null
    private var readingItem: String? = null

    /** The sitting going on: when it was last added to, and how long it has run. */
    private var sittingAt = 0L
    private var sittingMs = 0L
    private var saveTimer: (() -> Unit)? = null
    private var held = false
    private val dirtyMonths = HashSet<String>()

    /** The single record (STATS_KEY) is still there: every month is written once, then it goes. */
    private var hasSingleRecord = false

    /** Reads the saved history once; a failed read is tried again next time, and nothing is written over it till then. */
    fun load() {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            val singleRecord: Any?
            val months: List<Any?>
            try {
                singleRecord = storage.get(Storage.SETTINGS, STATS_KEY)
                months = storage.all(Storage.SETTINGS, MONTH_PREFIX)
            } catch (_: Exception) {
                return
            }
            // The single record, where there is one (not yet split, or from an older backup), wins over the months.
            val days = LinkedHashMap<String, DayStats>()
            for (month in months) days.putAll(parseStats(month).days)
            synchronized(lock) {
                if (singleRecord != null) {
                    days.putAll(parseStats(singleRecord).days)
                    hasSingleRecord = true
                }
                // What was counted before the load is kept on top.
                var merged = StatsData(days)
                for ((key, day) in data.days) {
                    merged = addToDay(merged, key, day)
                    dirtyMonths += monthOf(key)
                }
                data = merged
                loaded = true
            }
        }
    }

    fun snapshot(): StatsData {
        load()
        return synchronized(lock) { data }
    }

    /** Reading started (a book opened, the app came back); `id`: the book's. */
    fun readingResumed(id: String? = null) = synchronized(lock) {
        readingSince = now()
        if (!id.isNullOrEmpty()) readingItem = "book:$id"
    }

    fun pageTurned() = synchronized(lock) { countReading(true) }

    /** A tap or step in the reader: the time so far counts, no page. */
    fun readingActivity() = synchronized(lock) { countReading(false) }

    /** Reading stopped: counted, and saved at once on the database thread. */
    fun readingPaused() {
        synchronized(lock) {
            if (readingSince == null) return
            countReading(false)
            readingSince = null
        }
        later(0) { flush() }
    }

    /** An audiobook reads the book along, or no more: the player counts that time as heard, so of the reading only the pages count. */
    fun readAlong(on: Boolean) = synchronized(lock) {
        if (along != on) { countReading(false); along = on }
    }
    private var along = false

    private fun countReading(turned: Boolean) {
        val now = now()
        val since = readingSince
        readingSince = now
        if (since == null) return
        val dwell = now - since
        if (dwell <= 0) return
        val pages = if (turned && dwell >= MIN_PAGE_MS) 1 else 0
        if (along && pages == 0) return
        add(DayStats(read = if (along) 0 else minOf(dwell, MAX_PAGE_MS), pages = pages), readingItem, now)
    }

    /** Time heard as the player counted it, so with the screen off or the app closed too. */
    fun addHeard(heard: List<Heard>) {
        var added = false
        synchronized(lock) {
            for (h in heard) {
                if (!DAY_KEY.matches(h.day) || h.ms <= 0 || h.id.isEmpty()) continue
                data = addToDay(data, h.day, DayStats(listen = h.ms), DayAt(item = "audio:${h.id}", hour = h.hour.coerceIn(0, 23)))
                dirtyMonths += monthOf(h.day)
                added = true
            }
            if (added) saveSoon()
        }
    }

    /** A book's id changed (its file renamed or moved): its time moves to the new id in every day. */
    fun renameItem(from: String, to: String) {
        load()
        val changed = synchronized(lock) {
            val days = LinkedHashMap<String, DayStats>()
            var changed = false
            for ((key, day) in data.days) {
                val moved = day.items?.get(from)
                if (moved == null) {
                    days[key] = day
                    continue
                }
                val items = LinkedHashMap(day.items)
                items.remove(from)
                items[to] = addTimes(items[to], moved)
                days[key] = day.copy(items = items)
                dirtyMonths += monthOf(key)
                changed = true
            }
            if (readingItem == from) readingItem = to
            if (changed) data = StatsData(days)
            changed
        }
        if (changed) flush()
    }

    /** Holds saving while a library file comes in, until the restart, so this session's copy is not written over it. */
    fun hold(on: Boolean) = synchronized(lock) { held = on }

    private fun add(amounts: DayStats, item: String?, `when`: Long) {
        val z = zone()
        val key = dayKey(`when`, z)
        val ms = amounts.read + amounts.listen
        // A sitting runs on while the pauses stay short, and not past midnight.
        if (ms > 0) {
            val sameDay = dayKey(sittingAt, z) == key
            sittingMs = if (sameDay && `when` - sittingAt - ms <= SITTING_GAP_MS) sittingMs + ms else ms
            sittingAt = `when`
        }
        val hour = calendarAt(`when`, z).get(Calendar.HOUR_OF_DAY)
        data = addToDay(data, key, amounts, DayAt(item = item, hour = hour, sitting = if (ms > 0) sittingMs else null))
        dirtyMonths += monthOf(key)
        saveSoon()
    }

    private fun saveSoon() {
        if (saveTimer != null) return
        saveTimer = later(SAVE_AFTER_MS) {
            synchronized(lock) { saveTimer = null }
            flush()
        }
    }

    fun flush() {
        synchronized(lock) {
            saveTimer?.invoke()
            saveTimer = null
        }
        load()
        // Never over a history that could not be read, nor over one being brought in.
        val replacing: Boolean
        val byMonth = LinkedHashMap<String, LinkedHashMap<String, DayStats>>()
        synchronized(lock) {
            if (!loaded || held) return
            // While the single record is still there, every month is written.
            replacing = hasSingleRecord
            for ((key, day) in data.days) {
                val month = monthOf(key)
                if (!replacing && month !in dirtyMonths) continue
                byMonth.getOrPut(month) { LinkedHashMap() }[key] = day
            }
            dirtyMonths.clear()
        }
        try {
            for ((month, days) in byMonth) storage.put(Storage.SETTINGS, MONTH_PREFIX + month, monthRecord(days, storage.get(Storage.SETTINGS, MONTH_PREFIX + month)))
            if (replacing) {
                storage.delete(Storage.SETTINGS, STATS_KEY)
                synchronized(lock) { hasSingleRecord = false }
            }
        } catch (_: Exception) {
            // Not saved: tried again at the next save.
            synchronized(lock) { dirtyMonths += byMonth.keys }
        }
    }
}
