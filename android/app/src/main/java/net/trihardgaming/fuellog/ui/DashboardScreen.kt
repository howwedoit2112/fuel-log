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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.trihardgaming.fuellog.data.EntryView
import net.trihardgaming.fuellog.data.Repo
import net.trihardgaming.fuellog.data.Totals
import net.trihardgaming.fuellog.data.Truck
import net.trihardgaming.fuellog.data.TruckTotals
import net.trihardgaming.fuellog.util.Fmt

private data class DashData(
    val week: Totals,
    val month: Totals,
    val all: Totals,
    val byTruck: List<TruckTotals>,
    val sparks: List<Pair<Truck, List<Double>>>,
    val outliers: List<EntryView>
)

@Composable
fun DashboardScreen(db: SQLiteDatabase, version: Int) {
    var data by remember { mutableStateOf<DashData?>(null) }

    LaunchedEffect(version) {
        data = withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            DashData(
                week = Repo.totals(db, Repo.startOfWeek(now), now + 1),
                month = Repo.totals(db, Repo.startOfMonth(now), now + 1),
                all = Repo.totals(db, 0, Long.MAX_VALUE),
                byTruck = Repo.totalsByTruck(db, Repo.startOfMonth(now), now + 1),
                sparks = Repo.trucks(db).map { t -> t to Repo.mpgSeries(db, t.id) },
                outliers = Repo.outliers(db, Repo.daysAgo(30), now + 1)
            )
        }
    }

    val d = data
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        ScreenHeader("Dashboard", "Miles and MPG come from consecutive odometer readings")

        if (d == null) {
            Hint("Loading…")
            return@Column
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatCard(
                "This week",
                "${Fmt.gal(d.week.gallonsMilli)} gal",
                "${Fmt.miles(d.week.miles)} mi · ${Fmt.mpg(d.week.mpg)}",
                Modifier.weight(1f)
            )
            StatCard(
                "This month",
                "${Fmt.gal(d.month.gallonsMilli)} gal",
                "${Fmt.miles(d.month.miles)} mi · ${Fmt.mpg(d.month.mpg)}",
                Modifier.weight(1f)
            )
            StatCard(
                "All time",
                "${Fmt.gal(d.all.gallonsMilli)} gal",
                "${Fmt.miles(d.all.miles)} mi · ${Fmt.mpg(d.all.mpg)}",
                Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(16.dp))
        Text("BY TRUCK · THIS MONTH", color = TextDim, fontSize = 11.sp, letterSpacing = 1.4.sp)
        Spacer(Modifier.height(6.dp))
        if (d.byTruck.isEmpty()) {
            Hint("No fills this month yet.")
        } else {
            SurfaceCard {
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                    Text("Truck", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    Text("Gal", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    Text("Miles", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    Text("MPG", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    Text("Fills", color = TextDim, fontSize = 11.sp, modifier = Modifier.weight(0.8f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
                d.byTruck.forEach { t ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                        Text(t.truck.number, color = TextMain, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text(Fmt.gal(t.gallonsMilli), color = TextMain, fontSize = 14.sp, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                        Text(Fmt.miles(t.miles), color = TextMain, fontSize = 14.sp, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                        Text(Fmt.mpg(t.mpg), color = Teal, fontSize = 14.sp, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                        Text(t.fills.toString(), color = TextDim, fontSize = 14.sp, modifier = Modifier.weight(0.8f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text("MPG TREND", color = TextDim, fontSize = 11.sp, letterSpacing = 1.4.sp)
        Spacer(Modifier.height(6.dp))
        if (d.sparks.isEmpty()) {
            Hint("No trucks yet — add one in Settings.")
        } else {
            d.sparks.forEach { (truck, series) ->
                SurfaceCard(Modifier.padding(bottom = 10.dp)) {
                    Row {
                        Text("Truck ${truck.number}", color = TextMain, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text(
                            if (series.isEmpty()) "no data" else "${Fmt.mpg(series.last())} MPG",
                            color = Teal,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Sparkline(series)
                    Text(
                        if (series.size < 2) "Needs two full fills to plot a trend." else "Last ${series.size} full fills",
                        color = TextDim,
                        fontSize = 11.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text("WORTH A LOOK", color = TextDim, fontSize = 11.sp, letterSpacing = 1.4.sp)
        Spacer(Modifier.height(6.dp))
        if (d.outliers.isEmpty()) {
            Hint("No fills in the last 30 days look off.")
        } else {
            SurfaceCard {
                d.outliers.forEach { v ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Truck ${v.entry.truckNumber} · ${Fmt.dateShort(v.entry.loggedAt)}",
                                color = TextMain,
                                fontSize = 14.sp
                            )
                            Text(
                                "Well below this truck's usual MPG — check for a leak, a short fill, or a typo.",
                                color = TextDim,
                                fontSize = 11.sp
                            )
                        }
                        Text("${Fmt.mpg(v.computed.mpg)} MPG", color = Danger, fontSize = 14.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}
