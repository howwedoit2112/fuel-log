package net.trihardgaming.fuellog

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.trihardgaming.fuellog.data.Cloud
import net.trihardgaming.fuellog.data.FuelDb
import net.trihardgaming.fuellog.ui.SplashScreen
import net.trihardgaming.fuellog.data.NasSync
import net.trihardgaming.fuellog.ui.Bg
import net.trihardgaming.fuellog.ui.DashboardScreen
import net.trihardgaming.fuellog.ui.FuelLogTheme
import net.trihardgaming.fuellog.ui.HistoryScreen
import net.trihardgaming.fuellog.ui.LogScreen
import net.trihardgaming.fuellog.ui.ReportsScreen
import net.trihardgaming.fuellog.ui.SettingsScreen
import net.trihardgaming.fuellog.ui.Surface1

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            FuelLogTheme {
                FuelLogApp()
            }
        }
    }
}

private data class Tab(val label: String, val icon: ImageVector)

@Composable
fun FuelLogApp() {
    val ctx = LocalContext.current
    val helper = remember { FuelDb(ctx) }
    val db = remember { helper.writableDatabase }

    var authed by remember { mutableStateOf(Cloud.load(ctx).loggedIn) }
    var tab by rememberSaveable { mutableStateOf(0) }
    var version by remember { mutableStateOf(0) }
    var tick by remember { mutableStateOf(0) }
    val dataKey = version + tick

    // Any local change (and app launch) triggers a push+pull; on success the data key moves
    // so every screen reloads from the refreshed local mirror.
    LaunchedEffect(version, authed) {
        if (authed) {
            withContext(Dispatchers.IO) {
                Cloud.syncQuietly(ctx, db)
                NasSync.syncQuietly(ctx, db)
            }
            tick += 1
        }
    }

    if (!authed) {
        SplashScreen(db = db, onSignedIn = {
            authed = true
            version += 1
        })
        return
    }

    val tabs = listOf(
        Tab("Log", Icons.Filled.Add),
        Tab("History", Icons.Filled.List),
        Tab("Dashboard", Icons.Filled.Home),
        Tab("Reports", Icons.Filled.DateRange),
        Tab("Settings", Icons.Filled.Settings)
    )

    Scaffold(
        containerColor = Bg,
        bottomBar = {
            NavigationBar(containerColor = Surface1) {
                tabs.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label) }
                    )
                }
            }
        }
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            val bump = { version += 1 }
            when (tab) {
                0 -> LogScreen(db = db, version = dataKey, onChanged = bump)
                1 -> HistoryScreen(db = db, version = dataKey, onChanged = bump)
                2 -> DashboardScreen(db = db, version = dataKey)
                3 -> ReportsScreen(db = db, version = dataKey)
                else -> SettingsScreen(db = db, version = dataKey, onChanged = bump, onSignedOut = {
                    authed = false
                    version += 1
                })
            }
        }
    }
}
