package net.trihardgaming.fuellog.ui

import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.trihardgaming.fuellog.data.Cloud
import net.trihardgaming.fuellog.data.FuelDb

private enum class Mode { SIGN_IN, SIGN_UP }

/**
 * Full-screen gate shown until the phone has a session.
 * Sign in, or create an account with the shared sign-up code.
 */
@Composable
fun SplashScreen(db: SQLiteDatabase, onSignedIn: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var mode by remember { mutableStateOf(Mode.SIGN_IN) }
    var server by remember { mutableStateOf(Cloud.load(ctx).server) }
    var username by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Bg)
            .padding(horizontal = 24.dp)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(top = 56.dp, bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Wordmark
            Box(
                Modifier
                    .width(64.dp)
                    .height(64.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Surface2),
                contentAlignment = Alignment.Center
            ) {
                Text("⛽", fontSize = 30.sp)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "FUEL LOG",
                color = TextMain,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 4.sp
            )
            Text(
                "Gallons, miles and MPG for the fleet",
                color = TextDim,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp)
            )

            Spacer(Modifier.height(28.dp))

            SurfaceCard {
                Text(
                    if (mode == Mode.SIGN_IN) "SIGN IN" else "CREATE ACCOUNT",
                    color = Amber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp
                )
                Spacer(Modifier.height(10.dp))

                if (mode == Mode.SIGN_UP) {
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { Text("Your name") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                }

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Next
                    ),
                    keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = if (mode == Mode.SIGN_UP) ImeAction.Next else ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onNext = { focus.moveFocus(FocusDirection.Down) },
                        onDone = { focus.clearFocus() }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                if (mode == Mode.SIGN_UP) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("Sign-up code") },
                        singleLine = true,
                        supportingText = { Text("Ask Derek for the code", fontSize = 11.sp) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(14.dp))
                Button(
                    enabled = !busy && username.isNotBlank() && password.isNotBlank() &&
                        (mode == Mode.SIGN_IN || code.isNotBlank()),
                    onClick = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                withContext(Dispatchers.IO) {
                                    if (mode == Mode.SIGN_IN) {
                                        Cloud.login(ctx, server, username, password)
                                    } else {
                                        Cloud.register(ctx, server, username, displayName, password, code)
                                    }
                                    Cloud.sync(ctx, db)
                                }
                                onSignedIn()
                            } catch (e: Exception) {
                                error = e.message ?: "Could not reach the server"
                            }
                            busy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.width(20.dp).height(20.dp),
                            color = androidx.compose.ui.graphics.Color.Black,
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        when {
                            busy && mode == Mode.SIGN_IN -> "Signing in…"
                            busy -> "Creating account…"
                            mode == Mode.SIGN_IN -> "Sign in"
                            else -> "Create account"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }

                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = Danger, fontSize = 13.sp)
                }

                Spacer(Modifier.height(6.dp))
                TextButton(onClick = {
                    mode = if (mode == Mode.SIGN_IN) Mode.SIGN_UP else Mode.SIGN_IN
                    error = null
                }) {
                    Text(
                        if (mode == Mode.SIGN_IN) "Have a code? Create an account"
                        else "Already have an account? Sign in",
                        color = Teal,
                        fontSize = 13.sp
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // Server is editable but tucked away — most people never touch it.
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Server", color = TextDim, fontSize = 11.sp)
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    value = server,
                    onValueChange = { server = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth(0.8f)
                )
            }

            Spacer(Modifier.height(18.dp))
            Text(
                "Fuel Log 0.3 · data stays on the home server",
                color = TextDim,
                fontSize = 10.sp
            )
        }
    }
}
