package net.trihardgaming.fuellog.ui

import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import net.trihardgaming.fuellog.data.Cloud
import net.trihardgaming.fuellog.data.FileExport
import net.trihardgaming.fuellog.data.RepoCsv
import net.trihardgaming.fuellog.data.Repo
import net.trihardgaming.fuellog.data.Snapshot
import net.trihardgaming.fuellog.data.Truck
import net.trihardgaming.fuellog.util.Fmt

@Composable
fun SettingsScreen(db: SQLiteDatabase, version: Int, onChanged: () -> Unit, onSignedOut: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var cloud by remember { mutableStateOf(Cloud.load(ctx)) }
    var cloudStatus by remember { mutableStateOf(Cloud.lastStatus(ctx)) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var trucks by remember { mutableStateOf<List<Truck>>(emptyList()) }
    var counts by remember { mutableStateOf(0 to 0) }
    var dialog by remember { mutableStateOf<Truck?>(null) }
    var addOpen by remember { mutableStateOf(false) }

    val isAdmin = cloud.role == "admin"

    LaunchedEffect(version) {
        val loaded = withContext(Dispatchers.IO) {
            Triple(
                Repo.trucks(db, includeInactive = true),
                Repo.entryViews(db, includeDeleted = true).size,
                Repo.trucks(db, true).size
            )
        }
        trucks = loaded.first
        counts = loaded.second to loaded.third
        cloud = Cloud.load(ctx)
        cloudStatus = Cloud.lastStatus(ctx)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        ScreenHeader("Settings", "Everything goes through your server — the phone never talks to the NAS")

        // ---------------------------------------------------------- server
        SurfaceCard {
            Text("SERVER", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
            Spacer(Modifier.height(6.dp))
            Text(
                if (cloud.loggedIn) "Signed in as ${cloud.user ?: "?"}${if (isAdmin) "  ·  admin" else ""}"
                else "Not signed in",
                color = if (cloud.loggedIn) Teal else TextDim,
                fontSize = 13.sp
            )
            Spacer(Modifier.height(4.dp))
            Text(cloud.server, color = TextDim, fontSize = 11.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        message = withContext(Dispatchers.IO) { Cloud.sync(ctx, db) }
                        cloudStatus = Cloud.lastStatus(ctx)
                        busy = false
                        onChanged()
                    }
                }) { Text(if (busy) "Syncing…" else "Sync now") }

                OutlinedButton(onClick = {
                    Cloud.logout(ctx)
                    cloud = Cloud.load(ctx)
                    cloudStatus = Cloud.lastStatus(ctx)
                    onSignedOut()
                }) { Text("Sign out") }
            }
            Spacer(Modifier.height(8.dp))
            Text("Last: $cloudStatus", color = TextDim, fontSize = 12.sp)
            message?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = TextDim, fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---------------------------------------------------------- backup
        SurfaceCard {
            Text("BACKUP", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
            Spacer(Modifier.height(6.dp))
            Text("The server writes every change to the NAS:", color = TextDim, fontSize = 12.sp)
            Text("\\\\192.168.50.28\\AI\\fuel-log\\", color = TextMain, fontSize = 12.sp)
            Text("fuel-log.csv · fuel-log.json · backup/ (newest 30)", color = TextDim, fontSize = 11.sp)
            Spacer(Modifier.height(10.dp))
            Text("Or export to this phone's Downloads/FuelLog:", color = TextDim, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        val name = "fuel-log-backup-${Fmt.isoDate(System.currentTimeMillis())}.json"
                        val json = withContext(Dispatchers.IO) { Snapshot.local(db) }
                        val uri = withContext(Dispatchers.IO) { FileExport.write(ctx, name, "application/json", json) }
                        message = if (uri == null) "Export failed." else "Saved to Downloads/FuelLog/$name"
                    }
                }) { Text("Export JSON") }
                OutlinedButton(onClick = {
                    scope.launch {
                        val name = "fuel-log-${Fmt.isoDate(System.currentTimeMillis())}.csv"
                        val csv = withContext(Dispatchers.IO) { RepoCsv.render(Repo.entryViews(db, includeDeleted = true)) }
                        val uri = withContext(Dispatchers.IO) { FileExport.write(ctx, name, "text/csv", csv) }
                        message = if (uri == null) "Export failed." else "Saved to Downloads/FuelLog/$name"
                    }
                }) { Text("Export CSV") }
            }
        }

        Spacer(Modifier.height(12.dp))

        // ----------------------------------------------------------- trucks
        SurfaceCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "TRUCKS", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp, modifier = Modifier.weight(1f)
                )
                if (isAdmin) TextButton(onClick = { addOpen = true }) { Text("Add", color = Amber) }
            }
            if (trucks.isEmpty()) {
                Text(
                    if (isAdmin) "No trucks yet. Add the numbers you drive."
                    else "No trucks yet — ask Derek to add them.",
                    color = TextDim, fontSize = 13.sp
                )
            }
            trucks.forEach { t ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            t.number + (t.label?.let { l -> " · $l" } ?: ""),
                            color = if (t.isActive) TextMain else TextDim, fontSize = 15.sp
                        )
                        Text(if (t.isActive) "active" else "inactive", color = TextDim, fontSize = 11.sp)
                    }
                    if (isAdmin) {
                        TextButton(onClick = { dialog = t }) { Text("Edit", color = TextDim) }
                        Switch(checked = t.isActive, onCheckedChange = { on ->
                            scope.launch {
                                val err = withContext(Dispatchers.IO) {
                                    runCatching {
                                        Cloud.updateTruck(ctx, t.id, t.number, t.label, on)
                                    }.exceptionOrNull()?.message
                                }
                                if (err != null) {
                                    message = err
                                } else {
                                    withContext(Dispatchers.IO) { Cloud.sync(ctx, db) }
                                    onChanged()
                                }
                            }
                        })
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // ------------------------------------------------------------- data
        SurfaceCard {
            Text("DATA", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                "${counts.first} fills · ${counts.second} trucks · this phone holds a copy of the server",
                color = TextDim, fontSize = 12.sp
            )
            Spacer(Modifier.height(10.dp))
            Button(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    message = withContext(Dispatchers.IO) { Cloud.sync(ctx, db) }
                    busy = false
                    onChanged()
                }
            }) { Text("Pull everything from the server") }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            "Fuel Log 0.5.0 · server-backed, offline-tolerant · the NAS mirror runs on the server",
            color = TextDim, fontSize = 11.sp
        )
        Spacer(Modifier.height(20.dp))
    }

    if (addOpen) {
        TruckDialog(
            title = "Add truck",
            number = "",
            label = "",
            onDismiss = { addOpen = false },
            onSave = { num, lab ->
                scope.launch {
                    val err = withContext(Dispatchers.IO) {
                        runCatching { Cloud.createTruck(ctx, num, lab) }.exceptionOrNull()?.message
                    }
                    if (err != null) {
                        message = err
                    } else {
                        withContext(Dispatchers.IO) { Cloud.sync(ctx, db) }
                        addOpen = false
                        onChanged()
                    }
                }
            }
        )
    }

    dialog?.let { t ->
        TruckDialog(
            title = "Edit truck",
            number = t.number,
            label = t.label ?: "",
            onDismiss = { dialog = null },
            onSave = { num, lab ->
                scope.launch {
                    val err = withContext(Dispatchers.IO) {
                        runCatching { Cloud.updateTruck(ctx, t.id, num, lab, t.isActive) }.exceptionOrNull()?.message
                    }
                    if (err != null) {
                        message = err
                    } else {
                        withContext(Dispatchers.IO) { Cloud.sync(ctx, db) }
                        dialog = null
                        onChanged()
                    }
                }
            }
        )
    }
}

@Composable
private fun TruckDialog(
    title: String,
    number: String,
    label: String,
    onDismiss: () -> Unit,
    onSave: (String, String?) -> Unit
) {
    var num by remember { mutableStateOf(number) }
    var lab by remember { mutableStateOf(label) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = num,
                    onValueChange = { num = it },
                    label = { Text("Truck number") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = lab,
                    onValueChange = { lab = it },
                    label = { Text("Label (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = num.isNotBlank(),
                onClick = { onSave(num.trim(), lab.trim().ifEmpty { null }) }
            ) { Text("Save", color = Amber) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
