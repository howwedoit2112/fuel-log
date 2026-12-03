package net.trihardgaming.fuellog.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class FuelDb(context: Context) : SQLiteOpenHelper(context, NAME, null, VERSION) {

    init {
        // Set on the helper, not in onConfigure — enabling WAL from onConfigure misbehaves.
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE trucks (
                id         INTEGER PRIMARY KEY AUTOINCREMENT,
                number     TEXT NOT NULL UNIQUE,
                label      TEXT,
                is_active  INTEGER NOT NULL DEFAULT 1,
                sort_order INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE entries (
                id             INTEGER PRIMARY KEY AUTOINCREMENT,
                client_uuid    TEXT,
                user_name      TEXT,
                truck_id       INTEGER NOT NULL REFERENCES trucks(id),
                truck_number   TEXT    NOT NULL,
                gallons_milli  INTEGER NOT NULL,
                mileage        INTEGER NOT NULL,
                is_full        INTEGER NOT NULL DEFAULT 1,
                odometer_reset INTEGER NOT NULL DEFAULT 0,
                note           TEXT,
                logged_at      INTEGER NOT NULL,
                created_at     INTEGER NOT NULL,
                updated_at     INTEGER,
                edited         INTEGER NOT NULL DEFAULT 0,
                deleted_at     INTEGER,
                synced         INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_entries_truck_mileage ON entries(truck_id, mileage)")
        db.execSQL("CREATE INDEX idx_entries_logged ON entries(logged_at)")
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT)")
        db.execSQL("PRAGMA foreign_keys = ON")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE entries ADD COLUMN client_uuid TEXT")
            db.execSQL("ALTER TABLE entries ADD COLUMN user_name TEXT")
            db.execSQL("ALTER TABLE entries ADD COLUMN synced INTEGER NOT NULL DEFAULT 1")
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    companion object {
        const val NAME = "fuel.db"
        const val VERSION = 2
    }
}

internal fun Cursor.str(i: Int): String? = if (isNull(i)) null else getString(i)
internal fun Cursor.lng(i: Int): Long = getLong(i)
internal fun Cursor.int(i: Int): Int = getInt(i)
internal fun Cursor.bool(i: Int): Boolean = getInt(i) != 0

internal fun truckFrom(c: Cursor): Truck = Truck(
    id = c.lng(0),
    number = c.getString(1),
    label = c.str(2),
    isActive = c.bool(3),
    sortOrder = c.int(4)
)

internal fun entryFrom(c: Cursor): Entry = Entry(
    id = c.lng(0),
    truckId = c.lng(1),
    truckNumber = c.getString(2),
    gallonsMilli = c.lng(3),
    mileage = c.int(4),
    isFull = c.bool(5),
    odometerReset = c.bool(6),
    note = c.str(7),
    loggedAt = c.lng(8),
    createdAt = c.lng(9),
    updatedAt = if (c.isNull(10)) null else c.lng(10),
    edited = c.bool(11),
    deletedAt = if (c.isNull(12)) null else c.lng(12),
    clientUuid = c.str(13),
    userName = c.str(14),
    synced = c.bool(15)
)

internal fun ContentValues.putNullable(key: String, value: Long?) {
    if (value == null) putNull(key) else put(key, value)
}

internal fun ContentValues.putNullable(key: String, value: String?) {
    if (value == null) putNull(key) else put(key, value)
}
