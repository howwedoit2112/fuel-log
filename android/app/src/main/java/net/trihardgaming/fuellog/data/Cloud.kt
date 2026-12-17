package net.trihardgaming.fuellog.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Talks to the Fuel Log server (behind the Cloudflare tunnel).
 *
 * Local SQLite stays the working copy — entries are written locally first and pushed with a
 * client_uuid, so a phone with no signal at the pump still records the fill and retries later.
 */
object Cloud {

    private const val PREFS = "cloud"
    private const val K_SERVER = "server"
    private const val K_TOKEN = "token"
    private const val K_USER = "user"
    private const val K_ROLE = "role"
    private const val K_LAST = "last_status"
    private const val K_LAST_OK = "last_ok"

    private const val UA = "FuelLog/0.4 (Android)"

    /**
     * The one address the app ever talks to. Cloudflare terminates TLS and the tunnel
     * forwards to the server on the LAN, so a stored LAN URL (http://192.168.x.x:9120)
     * only works at home and silently strands the phone everywhere else. The hostname is
     * a constant now — there is no field left to get it wrong.
     */
    const val SERVER = "https://fuel.trihardgaming.com"

    data class Cfg(val server: String, val token: String?, val user: String?, val role: String?) {
        val loggedIn: Boolean get() = !token.isNullOrBlank()
    }

    fun load(ctx: Context): Cfg {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Cfg(SERVER, p.getString(K_TOKEN, null), p.getString(K_USER, null), p.getString(K_ROLE, null))
    }

    fun lastStatus(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_LAST, "Not synced yet") ?: "Not synced yet"

    fun lastOkAt(ctx: Context): Long =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(K_LAST_OK, 0L)

    private fun note(ctx: Context, status: String, ok: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(K_LAST, status)
            .apply { if (ok) putLong(K_LAST_OK, System.currentTimeMillis()) }
            .apply()
    }

    // -------------------------------------------------------------------- auth

    fun login(ctx: Context, server: String, username: String, password: String): String {
        val base = server.trim().trimEnd('/')
        val (code, body) = httpJson("POST", "$base/api/login", null,
            JSONObject().put("username", username.trim()).put("password", password))
        if (code != 200) throw IllegalStateException(errMessage(body, code))
        return storeSession(ctx, base, body, username)
    }

    /** Self-service account creation; the server requires the shared sign-up code. */
    fun register(
        ctx: Context,
        server: String,
        username: String,
        displayName: String,
        password: String,
        code: String
    ): String {
        val base = server.trim().trimEnd('/')
        val (status, body) = httpJson("POST", "$base/api/register", null,
            JSONObject()
                .put("username", username.trim())
                .put("display_name", displayName.trim().ifEmpty { username.trim() })
                .put("password", password)
                .put("code", code.trim()))
        if (status != 200) throw IllegalStateException(errMessage(body, status))
        return storeSession(ctx, base, body, username)
    }

    private fun storeSession(ctx: Context, base: String, body: JSONObject, fallbackName: String): String {
        val user = body.getJSONObject("user")
        val who = user.optString("display_name", fallbackName)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(K_SERVER, base)
            .putString(K_TOKEN, body.getString("token"))
            .putString(K_USER, who)
            .putString(K_ROLE, user.optString("role", "driver"))
            .apply()
        note(ctx, "Signed in as $who", true)
        return who
    }

    fun logout(ctx: Context) {
        val cfg = load(ctx)
        if (cfg.loggedIn) {
            runCatching { httpJson("POST", "${cfg.server}/api/logout", cfg.token, JSONObject()) }
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(K_TOKEN).remove(K_USER).remove(K_ROLE).apply()
        note(ctx, "Signed out", false)
    }

    // ------------------------------------------------------------------ trucks

    fun createTruck(ctx: Context, number: String, label: String?): String {
        val cfg = load(ctx)
        val (code, body) = httpJson("POST", "${cfg.server}/api/trucks", cfg.token,
            JSONObject().put("number", number.trim())
                .put("label", if (label.isNullOrBlank()) JSONObject.NULL else label.trim()))
        if (code != 200) throw IllegalStateException(errMessage(body, code))
        return body.optString("id")
    }

    fun updateTruck(ctx: Context, id: Long, number: String, label: String?, active: Boolean): String {
        val cfg = load(ctx)
        val (code, body) = httpJson("PATCH", "${cfg.server}/api/trucks/$id", cfg.token,
            JSONObject().put("number", number.trim())
                .put("label", if (label.isNullOrBlank()) JSONObject.NULL else label.trim())
                .put("is_active", active))
        if (code != 200) throw IllegalStateException(errMessage(body, code))
        return "ok"
    }

    // -------------------------------------------------------------------- sync

    /** Push local-only fills, then mirror the server's state into the local database. */
    fun sync(ctx: Context, db: SQLiteDatabase): String {
        val cfg = load(ctx)
        if (!cfg.loggedIn) return "Not signed in"

        return try {
            val pushed = pushOutbox(ctx, db, cfg)
            val pulled = pull(ctx, db, cfg)
            val msg = "$pulled fills from server" + (if (pushed > 0) ", $pushed pushed" else "")
            note(ctx, msg, true)
            msg
        } catch (e: Exception) {
            val msg = "Offline — ${e.message ?: e.javaClass.simpleName}"
            note(ctx, msg, false)
            msg
        }
    }

    fun syncQuietly(ctx: Context, db: SQLiteDatabase) {
        if (!load(ctx).loggedIn) return
        runCatching { sync(ctx, db) }
    }

    private fun pushOutbox(ctx: Context, db: SQLiteDatabase, cfg: Cfg): Int {
        var pushed = 0

        // 1) New fills
        val pending = db.rawQuery(
            "SELECT id, truck_id, gallons_milli, mileage, is_full, note, logged_at, client_uuid "
                + "FROM entries WHERE synced = 0 AND deleted_at IS NULL", null
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        JSONObject()
                            .put("truck_id", c.getLong(1))
                            .put("gallons_milli", c.getLong(2))
                            .put("mileage", c.getInt(3))
                            .put("is_full", c.getInt(4) == 1)
                            .put("note", if (c.isNull(5)) JSONObject.NULL else c.getString(5))
                            .put("logged_at", c.getLong(6))
                            .put("client_uuid", c.getString(7) ?: UUID.randomUUID().toString())
                            .put("confirm", true)
                            .also { o -> o.put("_local_id", c.getLong(0)) }
                    )
                }
            }
        }
        for (obj in pending) {
            val localId = obj.remove("_local_id") as Long
            val uuid = obj.getString("client_uuid")
            val (code, body) = httpJson("POST", "${cfg.server}/api/entries", cfg.token, obj)
            if (code != 200) throw IllegalStateException(errMessage(body, code))
            db.update("entries",
                android.content.ContentValues().apply { put("synced", 1); put("client_uuid", uuid) },
                "id = ?", arrayOf(localId.toString()))
            pushed++
        }

        // 2) Edits made on this phone
        val edits = db.rawQuery(
            "SELECT id, truck_id, gallons_milli, mileage, is_full, note, logged_at "
                + "FROM entries WHERE synced = 2", null
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        c.getLong(0) to JSONObject()
                            .put("truck_id", c.getLong(1))
                            .put("gallons_milli", c.getLong(2))
                            .put("mileage", c.getInt(3))
                            .put("is_full", c.getInt(4) == 1)
                            .put("note", if (c.isNull(5)) JSONObject.NULL else c.getString(5))
                            .put("logged_at", c.getLong(6))
                    )
                }
            }
        }
        for ((id, obj) in edits) {
            val (code, body) = httpJson("PATCH", "${cfg.server}/api/entries/$id", cfg.token, obj)
            if (code != 200) throw IllegalStateException(errMessage(body, code))
            db.update("entries", android.content.ContentValues().apply { put("synced", 1) },
                "id = ?", arrayOf(id.toString()))
            pushed++
        }

        // 3) Deletes made on this phone
        val deletes = db.rawQuery("SELECT id FROM entries WHERE synced = 3", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }
        for (id in deletes) {
            val (code, body) = httpJson("DELETE", "${cfg.server}/api/entries/$id", cfg.token, null)
            if (code != 200) throw IllegalStateException(errMessage(body, code))
            db.delete("entries", "id = ?", arrayOf(id.toString()))
            pushed++
        }

        return pushed
    }

    /**
     * Merge the server's state into the local copy.
     *
     * This used to `DELETE FROM trucks/entries` first, so the first sync after installing a
     * server build silently replaced whatever was already on the phone — a locally added
     * truck, fills logged before the server existed — with the server's contents. Nothing is
     * deleted here any more: server rows are upserted in place and a local row that never
     * reached the server stays until the outbox pushes it.
     */
    private fun pull(ctx: Context, db: SQLiteDatabase, cfg: Cfg): Int {
        val (code, body) = httpJson("GET", "${cfg.server}/api/sync", cfg.token, null)
        if (code != 200) throw IllegalStateException(errMessage(body, code))

        val trucks = body.getJSONArray("trucks")
        val entries = body.getJSONArray("entries")

        db.beginTransaction()
        try {
            for (i in 0 until trucks.length()) {
                val t = trucks.getJSONObject(i)
                val id = t.getLong("id")
                val row = android.content.ContentValues().apply {
                    put("id", id)
                    put("number", t.getString("number"))
                    put("label", if (t.isNull("label")) null else t.getString("label"))
                    put("is_active", if (t.optBoolean("is_active", true)) 1 else 0)
                    put("sort_order", t.optInt("sort_order", 0))
                }
                // UPDATE-then-INSERT rather than REPLACE: a REPLACE is a delete+insert, and the
                // entries table references trucks(id), so replacing a truck with fills on it
                // trips the foreign key.
                if (db.update("trucks", row, "id = ?", arrayOf(id.toString())) == 0) {
                    db.insertWithOnConflict("trucks", null, row, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }

            for (i in 0 until entries.length()) {
                val e = entries.getJSONObject(i)
                val id = e.getLong("id")
                val uuid = if (e.isNull("client_uuid")) null else e.getString("client_uuid")
                // A fill pushed from this phone keeps a local row id that differs from the
                // server's, so match on client_uuid too — otherwise the merge duplicates it.
                if (uuid != null) {
                    db.delete("entries", "client_uuid = ? AND id <> ?", arrayOf(uuid, id.toString()))
                }
                db.insertWithOnConflict("entries", null, android.content.ContentValues().apply {
                    put("id", id)
                    put("client_uuid", uuid)
                    put("user_name", if (e.isNull("user_name")) null else e.getString("user_name"))
                    put("truck_id", e.getLong("truck_id"))
                    put("truck_number", e.getString("truck_number"))
                    put("gallons_milli", e.getLong("gallons_milli"))
                    put("mileage", e.getInt("mileage"))
                    put("is_full", if (e.optBoolean("is_full", true)) 1 else 0)
                    put("odometer_reset", if (e.optBoolean("odometer_reset", false)) 1 else 0)
                    put("note", if (e.isNull("note")) null else e.getString("note"))
                    put("logged_at", e.getLong("logged_at"))
                    put("created_at", e.optLong("created_at", e.getLong("logged_at")))
                    put("updated_at", if (e.isNull("updated_at")) null else e.getLong("updated_at"))
                    put("edited", if (e.optBoolean("edited", false)) 1 else 0)
                    put("deleted_at", if (e.isNull("deleted_at")) null else e.getLong("deleted_at"))
                    put("synced", 1)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        // Refresh the cached identity, so a change made on the server (promoted to admin,
        // renamed) lands on the next sync instead of only at the next sign-in.
        body.optJSONObject("me")?.let { me ->
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(K_USER, me.optString("display_name", cfg.user ?: ""))
                .putString(K_ROLE, me.optString("role", cfg.role ?: "driver"))
                .apply()
        }
        return entries.length()
    }

    // ------------------------------------------------------------------- http

    private fun errMessage(body: JSONObject, code: Int): String {
        val err = body.optJSONObject("error")
        val msg = err?.optString("message")
        if (!msg.isNullOrBlank()) return msg
        val reasons = err?.optJSONArray("reasons")
        if (reasons != null && reasons.length() > 0) {
            val first = reasons.optString(0)
            if (first.isNotBlank()) return first
        }
        return "HTTP $code"
    }

    private fun httpJson(method: String, url: String, token: String?, body: JSONObject?): Pair<Int, JSONObject> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/json")
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            val json = if (text.trimStart().startsWith("{")) JSONObject(text) else JSONObject()
            return code to json
        } finally {
            conn.disconnect()
        }
    }
}
