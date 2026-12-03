package net.trihardgaming.fuellog.data

/** A truck in the managed list. Trucks are deactivated, never deleted. */
data class Truck(
    val id: Long,
    val number: String,
    val label: String?,
    val isActive: Boolean,
    val sortOrder: Int
)

/** One fuel fill. Gallons are stored as integer thousandths so sums are exact. */
data class Entry(
    val id: Long,
    val truckId: Long,
    val truckNumber: String,
    val gallonsMilli: Long,
    val mileage: Int,
    val isFull: Boolean,
    val odometerReset: Boolean,
    val note: String?,
    val loggedAt: Long,          // epoch millis
    val createdAt: Long,
    val updatedAt: Long?,
    val edited: Boolean,
    val deletedAt: Long?,
    val clientUuid: String? = null,
    val userName: String? = null,
    val synced: Boolean = false
)

/**
 * Derived from the truck's ordered series — never stored.
 *
 * deltaMiles: miles since the previous fill on this truck (null on a segment start).
 * intervalMiles / intervalGallonsMilli: the fill-to-full interval this entry closes.
 *   Null unless the entry closes a full-tank interval.
 * mpg: intervalMiles / intervalGallons, null when the interval is not closed.
 */
data class Computed(
    val deltaMiles: Int?,
    val intervalMiles: Int?,
    val intervalGallonsMilli: Long?,
    val mpg: Double?
)

data class EntryView(val entry: Entry, val computed: Computed)

data class TruckTotals(
    val truck: Truck,
    val gallonsMilli: Long,
    val fills: Int,
    val miles: Int,
    val mpgMiles: Int,
    val mpgGallonsMilli: Long
) {
    val mpg: Double? get() = if (mpgGallonsMilli > 0) mpgMiles * 1000.0 / mpgGallonsMilli else null
    val gallons: Double get() = gallonsMilli / 1000.0
}

data class DayTotals(
    val epochDay: Long,
    val gallonsMilli: Long,
    val fills: Int,
    val miles: Int,
    val mpgMiles: Int,
    val mpgGallonsMilli: Long
) {
    val mpg: Double? get() = if (mpgGallonsMilli > 0) mpgMiles * 1000.0 / mpgGallonsMilli else null
    val gallons: Double get() = gallonsMilli / 1000.0
}

/** Result of attempting a save. */
sealed class SaveOutcome {
    data class Saved(val id: Long) : SaveOutcome()
    /** Things the user should acknowledge before the entry is written. */
    data class Confirm(val reasons: List<String>) : SaveOutcome()
    data class Invalid(val message: String) : SaveOutcome()
}
