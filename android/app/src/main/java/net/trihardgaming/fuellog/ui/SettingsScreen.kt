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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.trihardgaming.fuellog.data.Cloud
import net.trihardgaming.fuellog.data.FileExport
import net.trihardgaming.fuellog.data.NasSync
import net.trihardgaming.fuellog.data.RepoCsv
import net.trihardgaming.fuellog.data.Repo
import net.trihardgaming.fuellog.data.Truck
import net.trihardgaming.fuellog.util.Fmt

@Composable
fun SettingsScreen(db: SQLiteDatabase, version: Int, onChanged: () -> Unit, onSignedOut: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var cfg by remember { mutableStateOf(NasSync.load(ctx)) }
    var status by remember { mutableStateOf(NasSync.lastStatus(ctx)) }
    var cloud by remember { mutableStateOf(Cloud.load(ctx)) }
    var cloudStatus by remember { mutableStateOf(Cloud.lastStatus(ctx)) }
    var cServer by remember { mutableStateOf(Cloud.load(ctx).server) }
    var cUser by remember { mutableStateOf("") }
    var cPass by remember { mutableStateOf("") }
    var cloudMsg by remember { mutableStateOf<String?>(null) }
    var cloudBusy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var trucks by remember { mutableStateOf<List<Truck>>(emptyList()) }
    var counts by remember { mutableStateOf(0 to 0) }
    var dialog by remember { mutableStateOf<Truck?>(null) }
    var addOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(version) {
        val loaded = withContext(Dispatchers.IO) {
            Triple(Repo.trucks(db, includeInactive = true), Repo.entryViews(db, includeDeleted = true).size, Repo.trucks(db, true).size)
        }
        trucks = loaded.first
        counts = loaded.second to loaded.third
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        ScreenHeader("Settings", "One shared log on the server, mirrored to this phone")

        // ---------------------------------------------------------- server
        SurfaceCard {
            Text("SERVER", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
            Spacer(Modifier.height(6.dp))
            Text(
                if (cloud.loggedIn) "Signed in as ${cloud.user ?: "?"}" else "Not signed in — the log will only live on this phone",
                color = if (cloud.loggedIn) Teal else TextDim,
                fontSize = 13.sp
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = cServer,
                onValueChange = { cServer = it },
                label = { Text("Server") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (!cloud.loggedIn) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = cUser,
                        onValueChange = { cUser = it },
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = cPass,
                        onValueChange = { cPass = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!cloud.loggedIn) {
                    Button(enabled = !cloudBusy && cUser.isNotBlank() && cPass.isNotBlank(), onClick = {
                        scope.launch {
                            cloudBusy = true
                            cloudMsg = null
                            try {
                                val who = withContext(Dispatchers.IO) { Cloud.login(ctx, cServer, cUser, cPass) }
                                cloud = Cloud.load(ctx)
                                withContext(Dispatchers.IO) { Cloud.sync(ctx, db) }
                                cloudStatus = Cloud.lastStatus(ctx)
                                cloudMsg = "Signed in as $who"
                                cPass = ""
                                onChanged()
                            } catch (e: Exception) {
                                cloudMsg = e.message ?: "Sign-in failed"
                            }
                            cloudBusy = false
                        }
                    }) { Text("Sign in") }
                } else {
                    OutlinedButton(onClick = {
                        Cloud.logout(ctx)
                        cloud = Cloud.load(ctx)
                        cloudStatus = Cloud.lastStatus(ctx)
                        cloudMsg = null
                        onSignedOut()
                    }) { Text("Sign out") }
                    OutlinedButton(enabled = !cloudBusy, onClick = {
                        scope.launch {
                            cloudBusy = true
                            cloudMsg = withContext(Dispatchers.IO) { Cloud.sync(ctx, db) }
                            cloudStatus = Cloud.lastStatus(ctx)
                            cloudBusy = false
                            onChanged()
                        }
                    }) { Text(if (cloudBusy) "Syncing…" else "Sync now") }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Last: $cloudStatus", color = TextDim, fontSize = 12.sp)
            cloudMsg?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = if (it.startsWith("Signed in")) Teal else Danger, fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(12.dp))

        // ------------------------------------------------------------- NAS
        SurfaceCard {
            Text("NAS SYNC", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = cfg.enabled, onCheckedChange = {
                    cfg = cfg.copy(enabled = it); NasSync.save(ctx, cfg)
                })
                Text("  Sync after every change", color = TextMain, fontSize = 14.sp)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = cfg.host,
                    onValueChange = { cfg = cfg.copy(host = it) },
                    label = { Text("NAS host") },
                    singleLine = true,
                    modifier = Modifier.weight(1.2f)
                )
                OutlinedTextField(
                    value = cfg.share,
                    onValueChange = { cfg = cfg.copy(share = it) },
                    label = { Text("Share") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = cfg.folder,
                onValueChange = { cfg = cfg.copy(folder = it) },
                label = { Text("Folder") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = cfg.user,
                    onValueChange = { cfg = cfg.copy(user = it) },
                    label = { Text("User") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = cfg.pass,
                    onValueChange = { cfg = cfg.copy(pass = it) },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    NasSync.save(ctx, cfg)
                    message = "Saved"
                }) { Text("Save") }
                OutlinedButton(enabled = !busy, onClick = {
                    NasSync.save(ctx, cfg)
                    scope.launch {
                        busy = true
                        message = withContext(Dispatchers.IO) { NasSync.test(ctx) }
                        busy = false
                    }
                }) { Text("Test") }
                OutlinedButton(enabled = !busy, onClick = {
                    NasSync.save(ctx, cfg)
                    scope.launch {
                        busy = true
                        val r = withContext(Dispatchers.IO) { NasSync.syncNow(ctx, db) }
                        status = r
                        message = r
                        busy = false
                    }
                }) { Text("Sync now") }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Last: $status",
                color = if (status.startsWith("Synced") || status.startsWith("Connected")) Teal else TextDim,
                fontSize = 12.sp
            )
            message?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = TextDim, fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(12.dp))

        // ----------------------------------------------------------- trucks
        SurfaceCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("TRUCKS", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { addOpen = true }) { Text("Add", color = Amber) }
            }
            if (trucks.isEmpty()) {
                Text("No trucks yet. Add the numbers you drive.", color = TextDim, fontSize = 13.sp)
            }
            trucks.forEach { t ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.number + (t.label?.let { l -> " · $l" } ?: ""), color = if (t.isActive) TextMain else TextDim, fontSize = 15.sp)
                        Text(if (t.isActive) "active" else "inactive", color = TextDim, fontSize = 11.sp)
                    }
                    TextButton(onClick = { dialog = t }) { Text("Edit", color = TextDim) }
                    Switch(checked = t.isActive, onCheckedChange = { on ->
                        scope.launch {
                            withContext(Dispatchers.IO) { Repo.saveTruck(db, t.id, t.number, t.label, on) }
                            onChanged()
                        }
                    })
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // ------------------------------------------------------------- data
        SurfaceCard {
            Text("DATA", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
            Spacer(Modifier.height(8.dp))
            Text("${counts.first} fills · ${counts.second} trucks · database on this phone", color = TextDim, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        val name = "fuel-log-backup-${Fmt.isoDate(System.currentTimeMillis())}.json"
                        val json = withContext(Dispatchers.IO) { NasSync.snapshotJson(db) }
                        val uri = withContext(Dispatchers.IO) { FileExport.write(ctx, name, "application/json", json) }
                        message = if (uri == null) "Export failed." else "Backup saved to Downloads/FuelLog/$name"
                    }
                }) { Text("Export JSON") }
                OutlinedButton(onClick = {
                    scope.launch {
                        val name = "fuel-log-${Fmt.isoDate(System.currentTimeMillis())}.csv"
                        val csv = withContext(Dispatchers.IO) { RepoCsv.render(Repo.entryViews(db, includeDeleted = true)) }
                        val uri = withContext(Dispatchers.IO) { FileExport.write(ctx, name, "text/csv", csv) }
                        message = if (uri == null) "Export failed." else "CSV saved to Downloads/FuelLog/$name"
                    }
                }) { Text("Export CSV") }
            }
            if (counts.first == 0) {
                Spacer(Modifier.height(10.dp))
                Button(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { Repo.seedDemo(db) }
                        onChanged()
                    }
                }) { Text("Load demo data to try it") }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            "Fuel Log 0.1.0 · local-first, SQLite on device, snapshots to the NAS over SMB.",
            color = TextDim,
            fontSize = 11.sp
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
                    withContext(Dispatchers.IO) { Repo.saveTruck(db, null, num, lab) }
                    addOpen = false
                    onChanged()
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
                    withContext(Dispatchers.IO) { Repo.saveTruck(db, t.id, num, lab, t.isActive) }
                    dialog = null
                    onChanged()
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
