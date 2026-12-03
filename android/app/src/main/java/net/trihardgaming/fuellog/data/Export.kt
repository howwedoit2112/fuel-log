package net.trihardgaming.fuellog.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import net.trihardgaming.fuellog.util.Fmt

/** CSV in the same column order the reports use. */
object RepoCsv {
    fun render(views: List<EntryView>): String {
        val sb = StringBuilder()
        sb.append("date,time,truck,driver,gallons,mileage,miles,mpg,full,note,id\n")
        views.sortedBy { it.entry.loggedAt }.forEach { v ->
            val e = v.entry
            sb.append(Fmt.isoDate(e.loggedAt)).append(',')
                .append(Fmt.time(e.loggedAt).replace(",", "")).append(',')
                .append(csv(e.truckNumber)).append(',')
                .append(csv(e.userName ?: "")).append(',')
                .append(String.format(java.util.Locale.US, "%.3f", e.gallonsMilli / 1000.0)).append(',')
                .append(e.mileage).append(',')
                .append(v.computed.deltaMiles ?: "").append(',')
                .append(v.computed.mpg?.let { String.format(java.util.Locale.US, "%.3f", it) } ?: "").append(',')
                .append(if (e.isFull) "yes" else "no").append(',')
                .append(csv(e.note ?: "")).append(',')
                .append(e.id).append('\n')
        }
        return sb.toString()
    }

    private fun csv(s: String): String =
        if (s.contains(',') || s.contains('"') || s.contains('\n')) "\"" + s.replace("\"", "\"\"") + "\"" else s
}

/** Writes an export into the phone's Downloads/FuelLog folder. */
object FileExport {
    fun write(ctx: Context, name: String, mime: String, body: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FuelLog")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return uri
    }
}

/** A local snapshot for a manual download (the NAS copy is written by the server). */
object Snapshot {
    fun local(db: android.database.sqlite.SQLiteDatabase): String {
        val root = org.json.JSONObject()
        root.put("app", "fuel-log")
        root.put("schema", 1)
        root.put("exported_at", System.currentTimeMillis())

        val trucks = org.json.JSONArray()
        Repo.trucks(db, includeInactive = true).forEach { t ->
            trucks.put(
                org.json.JSONObject()
                    .put("id", t.id)
                    .put("number", t.number)
                    .put("label", t.label ?: org.json.JSONObject.NULL)
                    .put("active", t.isActive)
            )
        }
        root.put("trucks", trucks)

        val entries = org.json.JSONArray()
        Repo.entryViews(db, includeDeleted = true).forEach { v ->
            val e = v.entry
            entries.put(
                org.json.JSONObject()
                    .put("id", e.id)
                    .put("truck", e.truckNumber)
                    .put("driver", e.userName ?: org.json.JSONObject.NULL)
                    .put("gallons", e.gallonsMilli / 1000.0)
                    .put("mileage", e.mileage)
                    .put("miles", v.computed.deltaMiles ?: org.json.JSONObject.NULL)
                    .put("mpg", v.computed.mpg ?: org.json.JSONObject.NULL)
                    .put("full", e.isFull)
                    .put("note", e.note ?: org.json.JSONObject.NULL)
                    .put("logged_at", e.loggedAt)
                    .put("deleted", e.deletedAt != null)
            )
        }
        root.put("entries", entries)
        return root.toString(2)
    }
}

