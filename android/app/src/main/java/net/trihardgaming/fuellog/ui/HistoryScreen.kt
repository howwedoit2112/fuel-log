package net.trihardgaming.fuellog.ui

import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.trihardgaming.fuellog.data.EntryView
import net.trihardgaming.fuellog.data.NasSync
import net.trihardgaming.fuellog.data.Repo
import net.trihardgaming.fuellog.data.Truck
import net.trihardgaming.fuellog.util.Fmt

@Composable
fun HistoryScreen(db: SQLiteDatabase, version: Int, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var rows by remember { mutableStateOf<List<EntryView>>(emptyList()) }
    var trucks by remember { mutableStateOf<List<Truck>>(emptyList()) }
    var truckFilter by remember { mutableStateOf<Long?>(null) }
    var days by remember { mutableStateOf(30) }
    var showDeleted by remember { mutableStateOf(false) }
    var expandedId by remember { mutableStateOf(-1L) }
    var truckFilterOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<EntryView?>(null) }

    LaunchedEffect(version, truckFilter, days, showDeleted) {
        val loaded = withContext(Dispatchers.IO) {
            val from = if (days <= 0) null else Repo.daysAgo(days.toLong())
            Triple(
                Repo.entryViews(db, from, null, truckFilter, includeDeleted = showDeleted),
                Repo.trucks(db),
                Repo.trucks(db, includeInactive = true)
            )
        }
        rows = loaded.first
        trucks = loaded.third
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("HISTORY", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
        Spacer(Modifier.height(10.dp))

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Pill("All trucks", truckFilter == null) { truckFilter = null }
            trucks.forEach { t ->
                Pill(t.number, truckFilter == t.id) { truckFilter = t.id }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(7 to "7d", 30 to "30d", 90 to "90d", 0 to "All time").forEach { (d, label) ->
                Pill(label, days == d) { days = d }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Switch(checked = showDeleted, onCheckedChange = { showDeleted = it })
            Spacer(Modifier.height(0.dp))
            Text(" Show deleted", color = TextDim, fontSize = 13.sp)
        }

        if (rows.isEmpty()) {
            Hint("Nothing logged in this range.")
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(rows, key = { it.entry.id }) { v ->
                    val e = v.entry
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { expandedId = if (expandedId == e.id) -1L else e.id }
                            .padding(vertical = 10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Truck ${e.truckNumber}   ${Fmt.dateShort(e.loggedAt)} · ${Fmt.time(e.loggedAt)}" +
                                        if (e.deletedAt != null) "   (deleted)" else "",
                                    color = if (e.deletedAt != null) TextDim else TextMain,
                                    fontSize = 15.sp
                                )
                                Text(
                                    "${Fmt.miles(e.mileage)} mi" +
                                        (v.computed.deltaMiles?.let { "  ·  +${Fmt.miles(it)} mi" } ?: "") +
                                        (v.computed.mpg?.let { "  ·  ${Fmt.mpg(it)} MPG" } ?: "") +
                                        (if (!e.isFull) "  ·  partial" else ""),
                                    color = TextDim,
                                    fontSize = 12.sp
                                )
                            }
                            Text("${Fmt.gal(e.gallonsMilli)} gal", color = Amber, fontSize = 16.sp)
                        }
                        if (expandedId == e.id) {
                            Spacer(Modifier.height(8.dp))
                            if (e.note != null) {
                                Text(e.note, color = TextDim, fontSize = 13.sp)
                                Spacer(Modifier.height(6.dp))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (e.deletedAt == null) {
                                    OutlinedButton(onClick = { editing = v }) { Text("Edit") }
                                    OutlinedButton(onClick = {
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                Repo.softDelete(db, e.id)
                                                NasSync.syncQuietly(ctx, db)
                                            }
                                            expandedId = -1L
                                            onChanged()
                                        }
                                    }) { Text("Delete", color = Danger) }
                                } else {
                                    OutlinedButton(onClick = {
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                Repo.restore(db, e.id)
                                                NasSync.syncQuietly(ctx, db)
                                            }
                                            expandedId = -1L
                                            onChanged()
                                        }
                                    }) { Text("Restore", color = Teal) }
                                }
                            }
                        }
                        Divider()
                    }
                }
            }
        }
    }

    editing?.let { v ->
        EditEntryDialog(
            db = db,
            trucks = trucks,
            initial = v,
            onDismiss = { editing = null },
            onSaved = {
                editing = null
                onChanged()
            }
        )
    }
}

@Composable
private fun EditEntryDialog(
    db: SQLiteDatabase,
    trucks: List<Truck>,
    initial: EntryView,
    onDismiss: () -> Unit,
    onSaved: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val e = initial.entry

    var gallons by remember { mutableStateOf(Fmt.gal3(e.gallonsMilli).trimEnd('0').trimEnd('.')) }
    var mileage by remember { mutableStateOf(e.mileage.toString()) }
    var note by remember { mutableStateOf(e.note ?: "") }
    var isFull by remember { mutableStateOf(e.isFull) }
    var truckId by remember { mutableStateOf(e.truckId) }
    var truckOpen by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit fill") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = gallons,
                        onValueChange = { gallons = it },
                        label = { Text("Gallons") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = mileage,
                        onValueChange = { mileage = it },
                        label = { Text("Odometer") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = isFull, onCheckedChange = { isFull = it })
                    Text("  Filled to full", color = TextDim, fontSize = 13.sp)
                }
                error?.let { Text(it, color = Danger, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val g = Fmt.parseGallonsMilli(gallons)
                val m = Fmt.parseMileage(mileage)
                if (g == null || m == null) {
                    error = "Enter gallons and odometer."
                    return@TextButton
                }
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        Repo.updateEntry(db, e.id, truckId, g, m, isFull, note, e.loggedAt)
                    }
                    if (outcome is net.trihardgaming.fuellog.data.SaveOutcome.Invalid) {
                        error = outcome.message
                    } else {
                        withContext(Dispatchers.IO) { NasSync.syncQuietly(ctx, db) }
                        onSaved()
                    }
                }
            }) { Text("Save", color = Amber) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
