package net.trihardgaming.fuellog.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.trihardgaming.fuellog.data.EntryView
import net.trihardgaming.fuellog.data.Repo
import net.trihardgaming.fuellog.data.SaveOutcome
import net.trihardgaming.fuellog.data.Truck
import net.trihardgaming.fuellog.util.Fmt
import android.database.sqlite.SQLiteDatabase

@Composable
fun LogScreen(
    db: SQLiteDatabase,
    version: Int,
    onChanged: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var clock by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            clock = System.currentTimeMillis()
            delay(1000)
        }
    }

    var trucks by remember { mutableStateOf<List<Truck>>(emptyList()) }
    var recent by remember { mutableStateOf<List<EntryView>>(emptyList()) }
    var selectedId by rememberSaveable { mutableStateOf(-1L) }
    var lastMileage by remember { mutableStateOf<Int?>(null) }
    var lastFillAt by remember { mutableStateOf<Long?>(null) }

    var gallons by rememberSaveable { mutableStateOf("") }
    var mileage by rememberSaveable { mutableStateOf("") }
    var noOdo by rememberSaveable { mutableStateOf(false) }
    var note by rememberSaveable { mutableStateOf("") }
    var isFull by rememberSaveable { mutableStateOf(true) }
    var expanded by remember { mutableStateOf(false) }

    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    var pending by remember { mutableStateOf<List<String>>(emptyList()) }
    var result by remember { mutableStateOf<String?>(null) }
    var lastSavedId by remember { mutableStateOf(-1L) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(version) {
        val loaded = withContext(Dispatchers.IO) {
            Repo.trucks(db) to Repo.entryViews(db).take(6)
        }
        trucks = loaded.first
        recent = loaded.second
        if (trucks.isNotEmpty() && trucks.none { it.id == selectedId }) {
            selectedId = trucks.first().id
        }
    }

    LaunchedEffect(version, selectedId) {
        val loaded = withContext(Dispatchers.IO) {
            if (selectedId > 0) Repo.lastMileage(db, selectedId) to Repo.lastEntry(db, selectedId)?.loggedAt
            else null to null
        }
        lastMileage = loaded.first
        lastFillAt = loaded.second
    }

    val doSave: (Boolean) -> Unit = save@{ force ->
        if (busy) return@save
        val g = Fmt.parseGallonsMilli(gallons)
        val m = Fmt.parseMileage(mileage)
        val errs = ArrayList<String>()
        if (selectedId <= 0) errs += "Pick a truck."
        if (g == null || g <= 0) errs += "Enter the gallons pumped."
        if (m == null && !noOdo) errs += "Enter the odometer reading (or tick \"No odometer\")."
        if (errs.isNotEmpty()) {
            errors = errs
            return@save
        }
        val gv = g!!
        val mv = if (noOdo) 0 else m!!
        scope.launch {
            busy = true
            val outcome = withContext(Dispatchers.IO) {
                Repo.saveEntry(db, selectedId, gv, mv, isFull, note, System.currentTimeMillis(), force)
            }
            busy = false
            when (outcome) {
                is SaveOutcome.Invalid -> errors = listOf(outcome.message)
                is SaveOutcome.Confirm -> {
                    pending = outcome.reasons
                    errors = emptyList()
                }
                is SaveOutcome.Saved -> {
                    pending = emptyList()
                    errors = emptyList()
                    val view = withContext(Dispatchers.IO) {
                        Repo.entryViews(db, null, null, selectedId).firstOrNull { it.entry.id == outcome.id }
                    }
                    val parts = ArrayList<String>()
                    view?.computed?.deltaMiles?.let { parts += "${Fmt.miles(it)} mi" }
                    view?.computed?.mpg?.let { parts += "${Fmt.mpg(it)} MPG" }
                    result = parts.joinToString("  ·  ").ifEmpty { "Saved" }
                    lastSavedId = outcome.id
                    gallons = ""
                    mileage = ""
                    note = ""
                    onChanged()
                }
            }
        }
    }

    val selected = trucks.firstOrNull { it.id == selectedId }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp)
    ) {
        Text("FUEL LOG", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
        Text(
            Fmt.time(clock),
            color = TextMain,
            fontSize = 46.sp,
            fontWeight = FontWeight.Light
        )
        Text(Fmt.dateLong(clock), color = TextDim, fontSize = 15.sp)
        Spacer(Modifier.height(18.dp))

        SurfaceCard {
            Text("TRUCK", color = TextDim, fontSize = 11.sp, letterSpacing = 1.sp)
            Spacer(Modifier.height(6.dp))
            Box {
                OutlinedButton(
                    onClick = { expanded = true },
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) {
                    Text(
                        selected?.let { it.number + (it.label?.let { l -> " · $l" } ?: "") } ?: "Select a truck",
                        color = TextMain,
                        fontSize = 17.sp,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Start
                    )
                    Text("▾", color = TextDim)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    if (trucks.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text("No trucks yet — add one in Settings") },
                            onClick = { expanded = false }
                        )
                    }
                    trucks.forEach { t ->
                        DropdownMenuItem(
                            text = { Text("${t.number}${t.label?.let { l -> " · $l" } ?: ""}") },
                            onClick = {
                                selectedId = t.id
                                expanded = false
                                errors = emptyList()
                            }
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                when {
                    lastMileage != null -> "Last odometer ${Fmt.miles(lastMileage)} mi" +
                        (lastFillAt?.let { "  ·  " + Fmt.dateShort(it) } ?: "")
                    selected != null -> "No fills logged for this truck yet"
                    else -> "Pick the truck you are fueling"
                },
                color = TextDim,
                fontSize = 12.sp
            )
        }

        Spacer(Modifier.height(12.dp))

        SurfaceCard {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = gallons,
                    onValueChange = { gallons = it },
                    label = { Text("Gallons") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = mileage,
                    onValueChange = { mileage = it },
                    label = { Text("Odometer") },
                    singleLine = true,
                    enabled = !noOdo,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = noOdo, onCheckedChange = { on -> noOdo = on; if (on) mileage = "" })
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("No odometer", color = TextMain, fontSize = 14.sp)
                    Text(
                        "Shop-tank fill — gallons only, no miles or MPG for this row",
                        color = TextDim,
                        fontSize = 11.sp
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Note (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = isFull, onCheckedChange = { isFull = it })
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("Filled to full", color = TextMain, fontSize = 14.sp)
                    Text(
                        if (isFull) "MPG is calculated from this fill"
                        else "Partial fill — MPG carries to the next full fill",
                        color = TextDim,
                        fontSize = 11.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        Button(
            onClick = { doSave(false) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) {
            Text(if (busy) "Saving…" else "Save fill", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }

        if (errors.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            errors.forEach { Text(it, color = Danger, fontSize = 13.sp) }
        }

        result?.let { r ->
            Spacer(Modifier.height(10.dp))
            SurfaceCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Saved", color = Teal, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(r, color = TextMain, fontSize = 15.sp)
                    }
                    TextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                Repo.softDelete(db, lastSavedId)
                            }
                            result = null
                            onChanged()
                        }
                    }) { Text("Undo", color = Amber) }
                }
            }
        }

        Spacer(Modifier.height(22.dp))
        Text("RECENT", color = TextDim, fontSize = 11.sp, letterSpacing = 1.4.sp)
        Spacer(Modifier.height(8.dp))
        if (recent.isEmpty()) {
            Hint("No fills yet. Save the first one above.")
        } else {
            recent.forEach { v ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Truck ${v.entry.truckNumber}  ·  ${Fmt.dateShort(v.entry.loggedAt)}",
                            color = TextMain,
                            fontSize = 14.sp
                        )
                        Text(
                            "${Fmt.miles(v.entry.mileage)} mi" +
                                (v.computed.deltaMiles?.let { "  ·  +${Fmt.miles(it)}" } ?: "") +
                                (v.computed.mpg?.let { "  ·  ${Fmt.mpg(it)} MPG" } ?: ""),
                            color = TextDim,
                            fontSize = 12.sp
                        )
                    }
                    Text("${Fmt.gal(v.entry.gallonsMilli)} gal", color = Amber, fontSize = 15.sp)
                }
                Divider()
            }
        }
        Spacer(Modifier.height(14.dp))
    }

    if (pending.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { pending = emptyList() },
            title = { Text("Check this before saving") },
            text = {
                Column {
                    pending.forEach { Text("•  $it", fontSize = 14.sp) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = emptyList()
                    doSave(true)
                }) { Text("Save anyway", color = Amber) }
            },
            dismissButton = {
                TextButton(onClick = { pending = emptyList() }) { Text("Cancel") }
            }
        )
    }
}
