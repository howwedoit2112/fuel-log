package net.trihardgaming.fuellog.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Aggregate over any set of entries. */
data class Totals(
    val gallonsMilli: Long = 0,
    val fills: Int = 0,
    val miles: Int = 0,
    val mpgMiles: Int = 0,
    val mpgGallonsMilli: Long = 0
) {
    val gallons: Double get() = gallonsMilli / 1000.0
    val mpg: Double? get() = if (mpgGallonsMilli > 0) mpgMiles * 1000.0 / mpgGallonsMilli else null
    operator fun plus(o: Totals) = Totals(
        gallonsMilli + o.gallonsMilli,
        fills + o.fills,
        miles + o.miles,
        mpgMiles + o.mpgMiles,
        mpgGallonsMilli + o.mpgGallonsMilli
    )
}

object Repo {

    private const val ENTRY_COLS =
        "id, truck_id, truck_number, gallons_milli, mileage, is_full, odometer_reset, note, " +
            "logged_at, created_at, updated_at, edited, deleted_at, client_uuid, user_name, synced"

    private const val TRUCK_COLS = "id, number, label, is_active, sort_order"

    const val GALLONS_WARN_MILLI = 500_000L      // 500 gal
    const val MILEAGE_JUMP_WARN = 1_500
    const val DUPLICATE_WINDOW_MS = 60_000L

    // ---------------------------------------------------------------- trucks

    fun trucks(db: SQLiteDatabase, includeInactive: Boolean = false): List<Truck> {
        val where = if (includeInactive) "" else "WHERE is_active = 1"
        val out = ArrayList<Truck>()
        db.rawQuery("SELECT $TRUCK_COLS FROM trucks $where ORDER BY sort_order, number", null)
            .use { c -> while (c.moveToNext()) out += truckFrom(c) }
        return out
    }

    fun truck(db: SQLiteDatabase, id: Long): Truck? =
        db.rawQuery("SELECT $TRUCK_COLS FROM trucks WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) truckFrom(c) else null
        }

    fun saveTruck(db: SQLiteDatabase, id: Long?, number: String, label: String?, isActive: Boolean = true): Long {
        return if (id == null) {
            val order = db.rawQuery("SELECT COALESCE(MAX(sort_order), 0) + 1 FROM trucks", null)
                .use { c -> if (c.moveToFirst()) c.getInt(0) else 1 }
            val v = ContentValues().apply {
                put("number", number.trim())
                putNullable("label", label?.trim())
                put("is_active", if (isActive) 1 else 0)
                put("sort_order", order)
            }
            db.insertOrThrow("trucks", null, v)
        } else {
            val v = ContentValues().apply {
                put("number", number.trim())
                putNullable("label", label?.trim())
                put("is_active", if (isActive) 1 else 0)
            }
            db.update("trucks", v, "id = ?", arrayOf(id.toString()))
            id
        }
    }

    fun reorderTruck(db: SQLiteDatabase, id: Long, sortOrder: Int) {
        db.update("trucks", ContentValues().apply { put("sort_order", sortOrder) }, "id = ?", arrayOf(id.toString()))
    }

    // --------------------------------------------------------------- entries

    private fun entriesWhere(from: Long?, to: Long?, truckId: Long?, includeDeleted: Boolean): Pair<String, Array<String>> {
        val clauses = ArrayList<String>()
        val args = ArrayList<String>()
        if (!includeDeleted) clauses += "deleted_at IS NULL"
        if (from != null) { clauses += "logged_at >= ?"; args += from.toString() }
        if (to != null) { clauses += "logged_at < ?"; args += to.toString() }
        if (truckId != null) { clauses += "truck_id = ?"; args += truckId.toString() }
        val where = if (clauses.isEmpty()) "" else "WHERE " + clauses.joinToString(" AND ")
        return where to args.toTypedArray()
    }

    fun entries(
        db: SQLiteDatabase,
        from: Long? = null,
        to: Long? = null,
        truckId: Long? = null,
        includeDeleted: Boolean = false
    ): List<Entry> {
        val (where, args) = entriesWhere(from, to, truckId, includeDeleted)
        val out = ArrayList<Entry>()
        db.rawQuery("SELECT $ENTRY_COLS FROM entries $where ORDER BY logged_at DESC, id DESC", args).use { c ->
            while (c.moveToNext()) out += entryFrom(c)
        }
        return out
    }

    fun entry(db: SQLiteDatabase, id: Long): Entry? =
        db.rawQuery("SELECT $ENTRY_COLS FROM entries WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) entryFrom(c) else null
        }

    /** Ordered by odometer, which is what the MPG math follows. Tank-only rows (mileage 0) are skipped. */
    private fun seriesForTruck(db: SQLiteDatabase, truckId: Long): List<Entry> {
        val out = ArrayList<Entry>()
        db.rawQuery(
            "SELECT $ENTRY_COLS FROM entries WHERE truck_id = ? AND deleted_at IS NULL " +
                "AND mileage > 0 ORDER BY mileage ASC, logged_at ASC, id ASC",
            arrayOf(truckId.toString())
        ).use { c -> while (c.moveToNext()) out += entryFrom(c) }
        return out
    }

    /** Derives miles and MPG for every entry in a truck's series. Never stored. */
    fun compute(ordered: List<Entry>): Map<Long, Computed> {
        val out = HashMap<Long, Computed>(ordered.size)
        var prev: Entry? = null
        var milesSinceFull = 0
        var gallonsSinceFull = 0L
        for (e in ordered) {
            val p = prev
            if (p == null || e.odometerReset) {
                out[e.id] = Computed(null, null, null, null)
                milesSinceFull = 0
                gallonsSinceFull = 0
                prev = e
                continue
            }
            val delta = e.mileage - p.mileage
            milesSinceFull += delta
            gallonsSinceFull += e.gallonsMilli
            out[e.id] = if (e.isFull) {
                val mpg = if (gallonsSinceFull > 0) milesSinceFull * 1000.0 / gallonsSinceFull else null
                val c = Computed(delta, milesSinceFull, gallonsSinceFull, mpg)
                milesSinceFull = 0
                gallonsSinceFull = 0
                c
            } else {
                Computed(delta, null, null, null)
            }
            prev = e
        }
        return out
    }

    /** Every entry with its derived numbers, newest first. */
    fun entryViews(
        db: SQLiteDatabase,
        from: Long? = null,
        to: Long? = null,
        truckId: Long? = null,
        includeDeleted: Boolean = false
    ): List<EntryView> {
        val computed = HashMap<Long, Computed>()
        trucks(db, includeInactive = true).forEach { t ->
            computed.putAll(compute(seriesForTruck(db, t.id)))
        }
        return entries(db, from, to, truckId, includeDeleted).map { e ->
            EntryView(e, computed[e.id] ?: Computed(null, null, null, null))
        }
    }

    fun lastEntry(db: SQLiteDatabase, truckId: Long): Entry? =
        db.rawQuery(
            "SELECT $ENTRY_COLS FROM entries WHERE truck_id = ? AND deleted_at IS NULL " +
                "ORDER BY logged_at DESC, id DESC LIMIT 1",
            arrayOf(truckId.toString())
        ).use { c -> if (c.moveToFirst()) entryFrom(c) else null }

    fun lastMileage(db: SQLiteDatabase, truckId: Long): Int? =
        db.rawQuery(
            "SELECT MAX(mileage) FROM entries WHERE truck_id = ? AND deleted_at IS NULL AND mileage > 0",
            arrayOf(truckId.toString())
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null }

    /**
     * Writes a fill. Returns Confirm (with reasons) instead of writing when something
     * looks off and the caller has not acknowledged it yet.
     */
    fun saveEntry(
        db: SQLiteDatabase,
        truckId: Long,
        gallonsMilli: Long,
        mileage: Int,
        isFull: Boolean,
        note: String?,
        loggedAt: Long = System.currentTimeMillis(),
        confirm: Boolean = false
    ): SaveOutcome {
        if (gallonsMilli <= 0) return SaveOutcome.Invalid("Gallons must be greater than zero.")
        if (mileage < 0) return SaveOutcome.Invalid("Mileage can't be negative.")
        // mileage 0 = no odometer on this fill (shop-tank sheet). Gallons only, no miles/MPG.
        val tankOnly = mileage == 0
        val truck = truck(db, truckId) ?: return SaveOutcome.Invalid("Pick a truck first.")

        // Double-tap guard: identical fill moments ago returns the existing row.
        db.rawQuery(
            "SELECT id FROM entries WHERE truck_id = ? AND gallons_milli = ? AND deleted_at IS NULL " +
                "AND ABS(logged_at - ?) < ? LIMIT 1",
            arrayOf(truckId.toString(), gallonsMilli.toString(), loggedAt.toString(), DUPLICATE_WINDOW_MS.toString())
        ).use { c ->
            if (c.moveToFirst()) return SaveOutcome.Saved(c.getLong(0))
        }

        val reasons = ArrayList<String>()
        val last = if (tankOnly) null else lastMileage(db, truckId)
        if (last != null) {
            if (mileage <= last) {
                reasons += "Odometer reads ${fmtInt(mileage)}, but this truck's last fill was at ${fmtInt(last)}. " +
                    "Saving marks a new odometer segment (replaced cluster or a typo)."
            } else if (mileage - last > MILEAGE_JUMP_WARN) {
                reasons += "That is ${fmtInt(mileage - last)} miles since the last fill."
            }
        }
        if (gallonsMilli > GALLONS_WARN_MILLI && last == null) {
            reasons += "${fmtGallons(gallonsMilli)} gallons in one fill is a lot."
        }

        // Same local day already logged for this truck.
        val dayStart = startOfDay(loggedAt)
        val dayEnd = dayStart + 86_400_000L
        db.rawQuery(
            "SELECT COUNT(*) FROM entries WHERE truck_id = ? AND deleted_at IS NULL " +
                "AND logged_at >= ? AND logged_at < ?",
            arrayOf(truckId.toString(), dayStart.toString(), dayEnd.toString())
        ).use { c ->
            if (c.moveToFirst() && c.getInt(0) > 0) {
                reasons += "Truck ${truck.number} already has a fill logged today."
            }
        }

        if (reasons.isNotEmpty() && !confirm) return SaveOutcome.Confirm(reasons)

        val now = System.currentTimeMillis()
        val v = ContentValues().apply {
            put("truck_id", truckId)
            put("truck_number", truck.number)
            put("gallons_milli", gallonsMilli)
            put("mileage", mileage)
            put("is_full", if (isFull) 1 else 0)
            put("odometer_reset", if (!tankOnly && last != null && mileage <= last) 1 else 0)
            putNullable("note", note?.trim()?.ifEmpty { null })
            put("logged_at", loggedAt)
            put("created_at", now)
            put("updated_at", now)
            put("edited", 0)
            put("client_uuid", java.util.UUID.randomUUID().toString())
            put("synced", 0)          // pending push to the server
        }
        return SaveOutcome.Saved(db.insertOrThrow("entries", null, v))
    }

    fun updateEntry(
        db: SQLiteDatabase,
        id: Long,
        truckId: Long,
        gallonsMilli: Long,
        mileage: Int,
        isFull: Boolean,
        note: String?,
        loggedAt: Long
    ): SaveOutcome {
        if (gallonsMilli <= 0) return SaveOutcome.Invalid("Gallons must be greater than zero.")
        if (mileage < 0) return SaveOutcome.Invalid("Mileage can't be negative.")
        val truck = truck(db, truckId) ?: return SaveOutcome.Invalid("Pick a truck first.")
        val prevMax = db.rawQuery(
            "SELECT MAX(mileage) FROM entries WHERE truck_id = ? AND deleted_at IS NULL AND id <> ? AND mileage > 0",
            arrayOf(truckId.toString(), id.toString())
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null }
        val v = ContentValues().apply {
            put("truck_id", truckId)
            put("truck_number", truck.number)
            put("gallons_milli", gallonsMilli)
            put("mileage", mileage)
            put("is_full", if (isFull) 1 else 0)
            put("odometer_reset", if (mileage > 0 && prevMax != null && mileage <= prevMax) 1 else 0)
            putNullable("note", note?.trim()?.ifEmpty { null })
            put("logged_at", loggedAt)
            put("updated_at", System.currentTimeMillis())
            put("edited", 1)
            put("synced", 2)          // pending edit
        }
        db.update("entries", v, "id = ?", arrayOf(id.toString()))
        return SaveOutcome.Saved(id)
    }

    fun softDelete(db: SQLiteDatabase, id: Long) {
        val synced = db.rawQuery("SELECT synced FROM entries WHERE id = ?", arrayOf(id.toString()))
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 1 }
        if (synced == 0) {
            // Never reached the server — no reason to keep a tombstone.
            db.delete("entries", "id = ?", arrayOf(id.toString()))
            return
        }
        db.update(
            "entries",
            ContentValues().apply {
                put("deleted_at", System.currentTimeMillis())
                put("synced", 3)
            },
            "id = ?",
            arrayOf(id.toString())
        )
    }

    fun restore(db: SQLiteDatabase, id: Long) {
        db.update("entries", ContentValues().apply { putNull("deleted_at") }, "id = ?", arrayOf(id.toString()))
    }

    // -------------------------------------------------------------- reporting

    fun totals(db: SQLiteDatabase, from: Long, to: Long): Totals {
        var t = Totals()
        entryViews(db, from, to).forEach { v ->
            t = t + Totals(
                gallonsMilli = v.entry.gallonsMilli,
                fills = 1,
                miles = v.computed.intervalMiles ?: 0,
                mpgMiles = v.computed.intervalMiles ?: 0,
                mpgGallonsMilli = v.computed.intervalGallonsMilli ?: 0
            )
        }
        return t
    }

    fun totalsByTruck(db: SQLiteDatabase, from: Long, to: Long): List<TruckTotals> {
        val views = entryViews(db, from, to)
        val byTruck = views.groupBy { it.entry.truckId }
        return trucks(db, includeInactive = true).mapNotNull { t ->
            val rows = byTruck[t.id] ?: return@mapNotNull null
            if (rows.isEmpty()) return@mapNotNull null
            TruckTotals(
                truck = t,
                gallonsMilli = rows.sumOf { it.entry.gallonsMilli },
                fills = rows.size,
                miles = rows.sumOf { it.computed.intervalMiles ?: 0 },
                mpgMiles = rows.sumOf { it.computed.intervalMiles ?: 0 },
                mpgGallonsMilli = rows.sumOf { it.computed.intervalGallonsMilli ?: 0 }
            )
        }.sortedBy { it.truck.number }
    }

    fun totalsByDay(db: SQLiteDatabase, from: Long, to: Long): List<DayTotals> {
        val zone = ZoneId.systemDefault()
        return entryViews(db, from, to)
            .groupBy { Instant.ofEpochMilli(it.entry.loggedAt).atZone(zone).toLocalDate().toEpochDay() }
            .toSortedMap()
            .map { (day, rows) ->
                DayTotals(
                    epochDay = day,
                    gallonsMilli = rows.sumOf { it.entry.gallonsMilli },
                    fills = rows.size,
                    miles = rows.sumOf { it.computed.intervalMiles ?: 0 },
                    mpgMiles = rows.sumOf { it.computed.intervalMiles ?: 0 },
                    mpgGallonsMilli = rows.sumOf { it.computed.intervalGallonsMilli ?: 0 }
                )
            }
            .reversed()
    }

    /** Fills well below their truck's median — the leak / bad injector / typo detector. */
    fun outliers(db: SQLiteDatabase, from: Long, to: Long, factor: Double = 0.8): List<EntryView> {
        val views = entryViews(db, from, to)
        val out = ArrayList<EntryView>()
        views.groupBy { it.entry.truckId }.forEach { (truckId, rows) ->
            val recent = entryViews(db, null, null, truckId)
                .mapNotNull { it.computed.mpg }
                .take(10)
            if (recent.size < 3) return@forEach
            val median = recent.sorted()[recent.size / 2]
            rows.filter { it.computed.mpg != null && it.computed.mpg!! < median * factor }
                .forEach { out += it }
        }
        return out.sortedByDescending { it.entry.loggedAt }
    }

    /** MPG history for a truck, oldest first, for the sparkline. */
    fun mpgSeries(db: SQLiteDatabase, truckId: Long, limit: Int = 12): List<Double> =
        entryViews(db, null, null, truckId)
            .mapNotNull { it.computed.mpg }
            .reversed()
            .takeLast(limit)

    // ------------------------------------------------------------------ setup

    fun isEmpty(db: SQLiteDatabase): Boolean =
        db.rawQuery("SELECT COUNT(*) FROM entries", null).use { c -> c.moveToFirst() && c.getInt(0) == 0 }

    fun seedDemo(db: SQLiteDatabase) {
        val trucks = listOf("117", "204")
        val ids = trucks.map { n ->
            db.rawQuery("SELECT id FROM trucks WHERE number = ?", arrayOf(n)).use { c ->
                if (c.moveToFirst()) c.getLong(0) else saveTruck(db, null, n, null)
            }
        }
        var mileages = mutableListOf(412_340, 88_120)
        var day = System.currentTimeMillis() - 20L * 86_400_000L
        val rnd = java.util.Random(7)
        repeat(14) { i ->
            val truckIdx = i % 2
            val gallons = (110 + rnd.nextInt(60)) * 1000L
            mileages[truckIdx] += 480 + rnd.nextInt(180)
            saveEntry(
                db,
                ids[truckIdx],
                gallons,
                mileages[truckIdx],
                true,
                null,
                day + (6 + rnd.nextInt(10)) * 3_600_000L,
                confirm = true
            )
            day += 1_500_000L
        }
    }

    // ---------------------------------------------------------------- helpers

    fun startOfDay(epochMillis: Long): Long =
        Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()
            .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    fun endOfDay(epochMillis: Long): Long = startOfDay(epochMillis) + 86_400_000L

    fun startOfWeek(epochMillis: Long): Long {
        val date: LocalDate = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()
        val monday = date.minusDays((date.dayOfWeek.value - 1).toLong())
        return monday.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    fun startOfMonth(epochMillis: Long): Long {
        val date = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()
        return date.withDayOfMonth(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    fun daysAgo(days: Long, now: Long = System.currentTimeMillis()): Long = startOfDay(now - days * 86_400_000L)
}

fun fmtInt(v: Int): String = String.format(java.util.Locale.US, "%,d", v)
fun fmtGallons(milli: Long): String = String.format(java.util.Locale.US, "%.1f", milli / 1000.0)
