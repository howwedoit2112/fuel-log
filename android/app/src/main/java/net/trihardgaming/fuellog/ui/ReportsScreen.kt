package net.trihardgaming.fuellog.ui

import android.app.DatePickerDialog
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.trihardgaming.fuellog.data.DayTotals
import net.trihardgaming.fuellog.data.FileExport
import net.trihardgaming.fuellog.data.RepoCsv
import net.trihardgaming.fuellog.data.Repo
import net.trihardgaming.fuellog.data.TruckTotals
import net.trihardgaming.fuellog.util.Fmt
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private enum class Preset(val label: String) {
    THIS_WEEK("This week"),
    LAST_WEEK("Last week"),
    THIS_MONTH("This month"),
    LAST_MONTH("Last month"),
    CUSTOM("Custom")
}

@Composable
fun ReportsScreen(db: SQLiteDatabase, version: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var preset by remember { mutableStateOf(Preset.THIS_WEEK) }
    var groupByDay by remember { mutableStateOf(false) }
    var from by remember { mutableStateOf(Repo.startOfWeek(System.currentTimeMillis())) }
    var to by remember { mutableStateOf(System.currentTimeMillis() + 1) }
    var truckRows by remember { mutableStateOf<List<TruckTotals>>(emptyList()) }
    var dayRows by remember { mutableStateOf<List<DayTotals>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }

    fun applyPreset(p: Preset) {
        preset = p
        val now = System.currentTimeMillis()
        when (p) {
            Preset.THIS_WEEK -> {
                from = Repo.startOfWeek(now)
                to = now + 1
            }
            Preset.LAST_WEEK -> {
                val thisWeek = Repo.startOfWeek(now)
                from = thisWeek - 7L * 86_400_000L
                to = thisWeek
            }
            Preset.THIS_MONTH -> {
                from = Repo.startOfMonth(now)
                to = now + 1
            }
            Preset.LAST_MONTH -> {
                val thisMonth = Repo.startOfMonth(now)
                val prevMonthDate: LocalDate = Instant.ofEpochMilli(thisMonth)
                    .atZone(ZoneId.systemDefault()).toLocalDate().minusMonths(1)
                from = prevMonthDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                to = thisMonth
            }
            Preset.CUSTOM -> Unit
        }
    }

    LaunchedEffect(version, from, to, groupByDay) {
        val loaded = withContext(Dispatchers.IO) {
            Repo.totalsByTruck(db, from, to) to Repo.totalsByDay(db, from, to)
        }
        truckRows = loaded.first
        dayRows = loaded.second
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        ScreenHeader("Reports", "${Fmt.dateLong(from)}  →  ${Fmt.dateShort(to - 1)}")

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Preset.values().forEach { p ->
                Pill(p.label, preset == p) {
                    if (p == Preset.CUSTOM) {
                        preset = p
                    } else {
                        applyPreset(p)
                    }
                }
            }
        }

        if (preset == Preset.CUSTOM) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val c = java.util.Calendar.getInstance().apply { timeInMillis = from }
                    DatePickerDialog(
                        ctx,
                        { _, y, m, d ->
                            val cal = java.util.Calendar.getInstance()
                            cal.set(y, m, d, 0, 0, 0)
                            cal.set(java.util.Calendar.MILLISECOND, 0)
                            from = cal.timeInMillis
                        },
                        c.get(java.util.Calendar.YEAR),
                        c.get(java.util.Calendar.MONTH),
                        c.get(java.util.Calendar.DAY_OF_MONTH)
                    ).show()
                }) { Text("From ${Fmt.dateShort(from)}") }

                OutlinedButton(onClick = {
                    val c = java.util.Calendar.getInstance().apply { timeInMillis = to - 1 }
                    DatePickerDialog(
                        ctx,
                        { _, y, m, d ->
                            val cal = java.util.Calendar.getInstance()
                            cal.set(y, m, d, 0, 0, 0)
                            cal.set(java.util.Calendar.MILLISECOND, 0)
                            to = cal.timeInMillis + 86_400_000L
                        },
                        c.get(java.util.Calendar.YEAR),
                        c.get(java.util.Calendar.MONTH),
                        c.get(java.util.Calendar.DAY_OF_MONTH)
                    ).show()
                }) { Text("To ${Fmt.dateShort(to - 1)}") }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("By truck", !groupByDay) { groupByDay = false }
            Pill("By day", groupByDay) { groupByDay = true }
        }

        Spacer(Modifier.height(14.dp))

        if (!groupByDay) {
            if (truckRows.isEmpty()) {
                Hint("No fills in this range.")
            } else {
                SurfaceCard {
                    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        Text("Truck", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(1f))
                        Text("Gal", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
                        Text("Miles", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
                        Text("MPG", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(0.8f), textAlign = TextAlign.End)
                    }
                    truckRows.forEach { t ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(t.truck.number, color = TextMain, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Text(Fmt.gal(t.gallonsMilli), color = TextMain, fontSize = 14.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
                            Text(Fmt.miles(t.miles), color = TextMain, fontSize = 14.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
                            Text(Fmt.mpg(t.mpg), color = Teal, fontSize = 14.sp, modifier = Modifier.weight(0.8f), textAlign = TextAlign.End)
                        }
                    }
                    Divider()
                    val gal = truckRows.sumOf { it.gallonsMilli }
                    val miles = truckRows.sumOf { it.miles }
                    val mpgMiles = truckRows.sumOf { it.mpgMiles }
                    val mpgGal = truckRows.sumOf { it.mpgGallonsMilli }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Text("Total", color = Amber, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text(Fmt.gal(gal), color = Amber, fontSize = 14.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
                        Text(Fmt.miles(miles), color = Amber, fontSize = 14.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
                        Text(
                            Fmt.mpg(if (mpgGal > 0) mpgMiles * 1000.0 / mpgGal else null),
                            color = Amber, fontSize = 14.sp, modifier = Modifier.weight(0.8f), textAlign = TextAlign.End
                        )
                    }
                }
            }
        } else {
            if (dayRows.isEmpty()) {
                Hint("No fills in this range.")
            } else {
                SurfaceCard {
                    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        Text("Day", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(1.2f))
                        Text("Fills", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(0.6f), textAlign = TextAlign.End)
                        Text("Gal", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
                        Text("Miles", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
                        Text("MPG", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(0.8f), textAlign = TextAlign.End)
                    }
                    dayRows.forEach { d ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(
                                LocalDate.ofEpochDay(d.epochDay).format(java.time.format.DateTimeFormatter.ofPattern("EEE MMM d")),
                                color = TextMain, fontSize = 13.sp, modifier = Modifier.weight(1.2f)
                            )
                            Text(d.fills.toString(), color = TextDim, fontSize = 13.sp, modifier = Modifier.weight(0.6f), textAlign = TextAlign.End)
                            Text(Fmt.gal(d.gallonsMilli), color = TextMain, fontSize = 13.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
                            Text(Fmt.miles(d.miles), color = TextMain, fontSize = 13.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
                            Text(Fmt.mpg(d.mpg), color = Teal, fontSize = 13.sp, modifier = Modifier.weight(0.8f), textAlign = TextAlign.End)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                scope.launch {
                    val views = withContext(Dispatchers.IO) { Repo.entryViews(db, from, to) }
                    val csv = RepoCsv.render(views)
                    val name = "fuel-log-${Fmt.isoDate(from)}_${Fmt.isoDate(to - 1)}.csv"
                    val uri = withContext(Dispatchers.IO) { FileExport.write(ctx, name, "text/csv", csv) }
                    message = if (uri == null) "Export failed." else "Saved to Downloads/FuelLog/$name"
                }
            },
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("Export this range as CSV") }

        message?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = Teal, fontSize = 13.sp)
        }
        Spacer(Modifier.height(20.dp))
    }
}
