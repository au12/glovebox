package com.au12.glovebox.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Login
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.AuthMode
import com.au12.glovebox.data.Settings
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** First run, or after signing out: connect the phone to a Glovebox server. */
@Composable
fun SignInScreen(scannedLink: String? = null, onScan: (() -> Unit)? = null, onTestDongle: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val store = Settings.get(ctx)
    val scope = rememberCoroutineScope()
    var server by rememberSaveable { mutableStateOf(store.current.baseUrl) }
    var user by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf(scannedLink.orEmpty()) }
    var mode by rememberSaveable { mutableStateOf(if (scannedLink != null) 1 else 0) }
    var busy by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(scannedLink) {
        if (scannedLink != null) { code = scannedLink; mode = 1 }
    }
    var error by remember { mutableStateOf<String?>(null) }

    fun finish(base: String, token: String, name: String) {
        store.update {
            putString("baseUrl", base)
            putString("apiKey", token)
            putString("authMode", AuthMode.API_KEY.name)
            putString("accountName", name)
        }
        SyncWorker.now(ctx)
        SyncWorker.schedulePeriodic(ctx)
    }

    fun signIn() {
        error = null
        busy = true
        scope.launch {
            try {
                when (mode) {
                    0 -> {
                        val client = GloveboxClient(server, "")
                        val r = withContext(Dispatchers.IO) { client.signIn(user.trim(), password, Build.MODEL ?: "Android phone") }
                        finish(client.base, r.token, r.userName)
                    }
                    1 -> {
                        val link = GloveboxClient.parseLink(code) ?: throw IllegalArgumentException("That isn't a Glovebox link code.")
                        withContext(Dispatchers.IO) { GloveboxClient(link.server, link.token).sync(null) }
                        finish(link.server, link.token, "")
                    }
                    else -> {
                        val client = GloveboxClient(server, code.trim())
                        withContext(Dispatchers.IO) { client.sync(null) }
                        finish(client.base, code.trim(), "")
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.size(24.dp))
        Text("Glovebox", style = MaterialTheme.typography.headlineMedium)
        Text("Your cars, what's due, notes and documents, on your phone and in the car.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(8.dp))
        if (mode != 1) {
            OutlinedTextField(server, { server = it }, label = { Text("Server address") },
                placeholder = { Text("glovebox.example.com") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
        }
        when (mode) {
            0 -> {
                OutlinedTextField(user, { user = it }, label = { Text("User name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
                OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done))
                Hint("The same name and password you use on the web. On a server without sign-in, leave these empty.")
            }
            1 -> {
                OutlinedTextField(code, { code = it }, label = { Text("Sign-in link") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("glovebox://link?…") })
                Hint("A sign-in code comes from Glovebox on the web: Phones & keys › Link a phone (under Admin, or in your account menu). Whoever runs your Glovebox can also make one for you. Scan it, or paste the link here.")
            }
            else -> {
                OutlinedTextField(code, { code = it }, label = { Text("API key") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation())
                Hint("A key that can edit, from Phones & keys › Make a key on the web. A plain LubeLogger server works too, for odometer records only.")
            }
        }
        if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { signIn() }, enabled = !busy && (mode == 1 || server.isNotBlank())) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Sign in")
            }
        }
        Spacer(Modifier.size(8.dp))
        if (mode != 0) TextButton(onClick = { mode = 0; error = null }) { IconText(Icons.Outlined.Login, "Sign in with a password") }
        if (onScan != null) TextButton(onClick = { error = null; onScan() }) { IconText(Icons.Outlined.QrCode2, "Scan a sign-in code") }
        if (mode != 1) TextButton(onClick = { mode = 1; error = null }) { IconText(Icons.Outlined.QrCode2, "Paste a sign-in link") }
        if (mode != 2) TextButton(onClick = { mode = 2; error = null }) { IconText(Icons.Outlined.Key, "Use an API key") }
        if (onTestDongle != null) TextButton(onClick = onTestDongle) { IconText(Icons.Outlined.Science, "Test an OBD dongle (no account needed)") }
    }
}

@Composable
private fun IconText(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    androidx.compose.material3.Icon(icon, null, Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(text)
}
