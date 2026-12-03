package net.trihardgaming.fuellog.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import org.json.JSONArray
import org.json.JSONObject
import net.trihardgaming.fuellog.util.Fmt
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/**
 * Local SQLite stays the source of truth so the app works with no network.
 * Every change mirrors a full snapshot (JSON + CSV) onto the NAS over SMB2/3.
 */
object NasSync {

    private const val PREFS = "nas"
    private const val K_ENABLED = "enabled"
    private const val K_HOST = "host"
    private const val K_SHARE = "share"
    private const val K_FOLDER = "folder"
    private const val K_USER = "user"
    private const val K_PASS = "pass"
    private const val K_LAST = "last_status"
    private const val K_LAST_OK = "last_ok_ms"
    private const val MAX_BACKUPS = 30

    data class Cfg(
        val enabled: Boolean,
        val host: String,
        val share: String,
        val folder: String,
        val user: String,
        val pass: String
    ) {
        val configured: Boolean get() = host.isNotBlank() && share.isNotBlank() && user.isNotBlank()
    }

    fun load(ctx: Context): Cfg {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Cfg(
            enabled = p.getBoolean(K_ENABLED, true),
            host = p.getString(K_HOST, "192.168.50.28") ?: "192.168.50.28",
            share = p.getString(K_SHARE, "AI") ?: "AI",
            folder = p.getString(K_FOLDER, "fuel-log") ?: "fuel-log",
            user = p.getString(K_USER, "dthomas") ?: "dthomas",
            pass = p.getString(K_PASS, "") ?: ""
        )
    }

    fun save(ctx: Context, cfg: Cfg) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(K_ENABLED, cfg.enabled)
            .putString(K_HOST, cfg.host)
            .putString(K_SHARE, cfg.share)
            .putString(K_FOLDER, cfg.folder)
            .putString(K_USER, cfg.user)
            .putString(K_PASS, cfg.pass)
            .apply()
    }

    fun lastStatus(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_LAST, "Never synced") ?: "Never synced"

    fun lastOkMs(ctx: Context): Long =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(K_LAST_OK, 0L)

    /** The same snapshot the NAS receives, for a local download. */
    fun snapshotJson(db: android.database.sqlite.SQLiteDatabase): String =
        snapshotJson(Repo.trucks(db, includeInactive = true), Repo.entryViews(db, includeDeleted = true))

    private fun note(ctx: Context, status: String, ok: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(K_LAST, status)
            .apply {
                if (ok) putLong(K_LAST_OK, System.currentTimeMillis())
            }
            .apply()
    }

    // ------------------------------------------------------------------ public

    /** Syncs only when enabled and configured; never throws. */
    fun syncQuietly(ctx: Context, db: android.database.sqlite.SQLiteDatabase) {
        val cfg = load(ctx)
        if (!cfg.enabled || !cfg.configured) return
        runCatching { push(ctx, db, cfg) }
    }

    /** Explicit sync for the Settings button; returns a human-readable status. */
    fun syncNow(ctx: Context, db: android.database.sqlite.SQLiteDatabase): String {
        val cfg = load(ctx)
        if (!cfg.configured) return "Set the NAS host, share and username first."
        return runCatching { push(ctx, db, cfg) }
            .getOrElse { e -> "Sync failed: ${e.message ?: e.javaClass.simpleName}".also { note(ctx, it, false) } }
    }

    fun test(ctx: Context): String {
        val cfg = load(ctx)
        if (!cfg.configured) return "Set the NAS host, share and username first."
        return runCatching {
            withShare(cfg) { share ->
                val folder = cfg.folder.trim('/')
                if (!share.folderExists(folder)) share.mkdir(folder)
                "Connected to \\\\${cfg.host}\\${cfg.share} — folder '$folder' is ready."
            }
        }.getOrElse { e -> "Connection failed: ${e.message ?: e.javaClass.simpleName}" }
    }

    // ------------------------------------------------------------------- inner

    private fun push(ctx: Context, db: android.database.sqlite.SQLiteDatabase, cfg: Cfg): String {
        val entries = Repo.entryViews(db, includeDeleted = true)
        val trucks = Repo.trucks(db, includeInactive = true)
        val json = snapshotJson(trucks, entries)
        val csv = RepoCsv.render(entries)
        val stamp = Fmt.isoSeconds(System.currentTimeMillis()).replace(" ", "_").replace(":", "-")

        val status = withShare(cfg) { share ->
            val folder = cfg.folder.trim('/')
            if (!share.folderExists(folder)) share.mkdir(folder)
            val backupDir = "$folder/backup"
            if (!share.folderExists(backupDir)) share.mkdir(backupDir)

            writeText(share, "$folder/fuel-log.json", json)
            writeText(share, "$folder/fuel-log.csv", csv)
            writeText(share, "$backupDir/fuel-log-$stamp.json", json)

            pruneBackups(share, backupDir, MAX_BACKUPS)
            "Synced ${entries.count { it.entry.deletedAt == null }} fills to \\\\${cfg.host}\\${cfg.share}\\$folder at ${Fmt.time(System.currentTimeMillis())}"
        }
        note(ctx, status, true)
        return status
    }

    private fun <T> withShare(cfg: Cfg, block: (DiskShare) -> T): T {
        val config = SmbConfig.builder()
            .withTimeout(12, TimeUnit.SECONDS)
            .withSoTimeout(20, TimeUnit.SECONDS)
            .build()
        SMBClient(config).use { client ->
            client.connect(cfg.host).use { conn ->
                val ac = AuthenticationContext(cfg.user, cfg.pass.toCharArray(), "")
                conn.authenticate(ac).use { session ->
                    val share = session.connectShare(cfg.share) as? DiskShare
                        ?: throw IllegalStateException("'${cfg.share}' is not a disk share")
                    return share.use { block(it) }
                }
            }
        }
    }

    private fun writeText(share: DiskShare, path: String, text: String) {
        val file = share.openFile(
            path,
            EnumSet.of(AccessMask.GENERIC_WRITE),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OVERWRITE_IF,
            null
        )
        file.use {
            it.outputStream.use { out -> out.write(text.toByteArray(Charsets.UTF_8)) }
        }
    }

    private fun pruneBackups(share: DiskShare, dir: String, keep: Int) {
        val names = share.list(dir).map { it.fileName }.filter { it.startsWith("fuel-log-") }.sorted()
        if (names.size > keep) {
            names.dropLast(keep).forEach { runCatching { share.rm("$dir/$it") } }
        }
    }

    private fun snapshotJson(trucks: List<Truck>, entries: List<EntryView>): String {
        val root = JSONObject()
        root.put("app", "fuel-log")
        root.put("schema", 1)
        root.put("exported_at", System.currentTimeMillis())
        root.put("exported_at_iso", Fmt.isoSeconds(System.currentTimeMillis()))

        val tArr = JSONArray()
        trucks.forEach { t ->
            tArr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("number", t.number)
                    .put("label", t.label)
                    .put("active", t.isActive)
            )
        }
        root.put("trucks", tArr)

        val eArr = JSONArray()
        entries.forEach { v ->
            val e = v.entry
            eArr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("truck_id", e.truckId)
                    .put("truck", e.truckNumber)
                    .put("gallons", e.gallonsMilli / 1000.0)
                    .put("mileage", e.mileage)
                    .put("full", e.isFull)
                    .put("odometer_reset", e.odometerReset)
                    .put("note", e.note ?: JSONObject.NULL)
                    .put("logged_at", e.loggedAt)
                    .put("logged_at_iso", Fmt.isoSeconds(e.loggedAt))
                    .put("miles", v.computed.deltaMiles ?: JSONObject.NULL)
                    .put("mpg", v.computed.mpg ?: JSONObject.NULL)
                    .put("deleted", e.deletedAt != null)
                    .put("edited", e.edited)
            )
        }
        root.put("entries", eArr)
        return root.toString(2)
    }
}

/** CSV in the same column order the reports use. */
object RepoCsv {
    fun render(views: List<EntryView>): String {
        val sb = StringBuilder()
        sb.append("date,time,truck,gallons,mileage,miles,mpg,full,note,id\n")
        views.sortedBy { it.entry.loggedAt }.forEach { v ->
            val e = v.entry
            sb.append(Fmt.isoDate(e.loggedAt)).append(',')
                .append(Fmt.time(e.loggedAt).replace(",", "")).append(',')
                .append(csv(e.truckNumber)).append(',')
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
