package app.rommsync.ui

import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.delay
import androidx.compose.runtime.produceState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.platform.LocalFocusManager
import app.rommsync.data.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Storage access, then sign-in, then the app. */
@Composable
fun RommSyncRoot(storageAccess: Boolean, actions: AppActions) {
    val connection by App.remote.connection.collectAsStateWithLifecycle()
    // Leaving the app lets go of a text field: coming back then doesn't put the keyboard up by itself.
    val focus = LocalFocusManager.current
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { focus.clearFocus(force = true) }
    val nav = remember { Nav() }
    when {
        !storageAccess -> Centered {
            EmptyState(
                Icons.Outlined.FolderOpen, "Allow access to your files",
                "Needed to read and write your ROMs and saves.",
            ) { Btn("Open settings", actions.grantStorage, kind = BtnKind.PRIMARY) }
        }
        !connection.connected -> LoginScreen()
        else -> AppShell(nav, actions)
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        BackgroundArt(null)
        Box(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
            Box(Modifier.widthIn(max = 560.dp)) { content() }
        }
    }
}

private enum class Method { CODE, TOKEN }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoginScreen() {
    val connection by App.remote.connection.collectAsStateWithLifecycle()
    val s = App.settings
    var home by rememberSaveable { mutableStateOf(s.homeUrl.orEmpty()) }
    var away by rememberSaveable { mutableStateOf(s.awayUrl.orEmpty()) }
    var method by rememberSaveable { mutableStateOf(Method.CODE) }
    // Not saveable: Android would keep it in the screen's saved state.
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val pairing = connection.pairing
    val signedOut by App.signedOut.collectAsStateWithLifecycle()
    // With a home and an away address, the page to approve at can be either: the approving device picks.
    val links = remember(pairing?.verifyUrl) { pairing?.let { App.pairingLinks(it.verifyUrl) }.orEmpty() }
    var linkPick by rememberSaveable(pairing?.verifyUrl) { mutableIntStateOf(links.indexOfFirst { it.second == pairing?.verifyUrl }.coerceAtLeast(0)) }
    val link = links.getOrNull(linkPick)?.second ?: pairing?.verifyUrl.orEmpty()

    fun connect() {
        error = null
        if (home.isBlank() && away.isBlank()) { error = "Give RomM's address"; return }
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val h = if (home.isBlank()) null else App.addressFor(home) ?: throw IllegalArgumentException("\"$home\" isn't a web address")
                    val a = if (away.isBlank()) null else App.addressFor(away) ?: throw IllegalArgumentException("\"$away\" isn't a web address")
                    App.signIn(h, a, token.trim().takeIf { method == Method.TOKEN })
                }
            }
            busy = false
            result.onFailure { error = it.message ?: it.javaClass.simpleName }
        }
    }

    val form: @Composable (Boolean) -> Unit = { tight ->
        AddressForm(
            home, { home = it }, away, { away = it }, method, { method = it }, token, { token = it },
            busy, listOfNotNull(error, connection.error, signedOut.takeIf { !tight }), tight, ::connect,
        )
    }

    Box(Modifier.fillMaxSize()) {
        BackgroundArt(null)
        SizedBox(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            // Handhelds are mostly short and wide (the Odin 3 is about 830 x 470dp): side by side there,
            // so nothing needs scrolling; stacked on tall screens.
            val landscape = maxWidth > maxHeight && maxWidth >= 600.dp
            val qrMax = (maxHeight - 96.dp).coerceAtLeast(120.dp)
            val narrow = maxWidth < 720.dp
            // Handhelds' screens: the form is kept short enough to fit without scrolling.
            val tight = narrow || maxHeight < 500.dp
            val scroll = rememberScrollState()
            if (landscape) {
                Box(Modifier.fillMaxSize().dpadScroll(scroll).verticalScroll(scroll).padding(horizontal = 24.dp, vertical = if (tight) 8.dp else 16.dp), contentAlignment = Alignment.Center) {
                    Panel(Modifier.widthIn(max = 980.dp), padding = if (tight) 20 else 24) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(0.42f).padding(end = 28.dp), horizontalAlignment = if (pairing != null) Alignment.CenterHorizontally else Alignment.Start) {
                                if (pairing != null) {
                                    QrCode(link, Modifier.heightIn(max = qrMax).fillMaxWidth().aspectRatio(1f, matchHeightConstraintsFirst = true))
                                } else {
                                    Brand(narrow)
                                    Spacer(Modifier.height(16.dp))
                                    Muted("Enter one or both addresses. The app uses whichever answers.")
                                    if (tight) { Spacer(Modifier.height(12.dp)); Muted(methodHint(method)) }
                                    // Not in the form, where it would push Connect off the screen.
                                    if (tight) signedOut?.let { Spacer(Modifier.height(12.dp)); Muted(it, color = MaterialTheme.colorScheme.error) }
                                }
                            }
                            Column(Modifier.weight(0.58f)) {
                                if (pairing != null) PairingDetails(pairing.code, link, links, linkPick, { linkPick = it }, pairing.expiresAt, Alignment.Start)
                                else {
                                    form(tight)
                                    if (!tight) { Spacer(Modifier.height(12.dp)); Muted(methodHint(method)) }
                                }
                            }
                        }
                    }
                }
            } else {
                Column(
                    Modifier.fillMaxSize().dpadScroll(scroll).verticalScroll(scroll).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Panel(Modifier.widthIn(max = 520.dp), padding = 28) {
                        Brand()
                        Spacer(Modifier.height(24.dp))
                        if (pairing != null) {
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                QrCode(link, Modifier.size(200.dp))
                                Spacer(Modifier.height(16.dp))
                                PairingDetails(pairing.code, link, links, linkPick, { linkPick = it }, pairing.expiresAt, Alignment.CenterHorizontally)
                            }
                        } else {
                            form(false)
                            Spacer(Modifier.height(12.dp))
                            Muted(methodHint(method))
                        }
                    }
                }
            }
        }
    }
}

private fun methodHint(method: Method) = when (method) {
    Method.CODE -> "Scan a code or open a link, then approve this device in RomM."
    Method.TOKEN -> "Create one in RomM: profile > Client API tokens."
}

@Composable
private fun Brand(narrow: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Logo(Modifier.size(48.dp))
        Spacer(Modifier.width(if (narrow) 10.dp else 14.dp))
        val style = MaterialTheme.typography.headlineMedium
        // Shrinks to stay whole on one line beside the logo, in a narrow column or with large text.
        Text("RomM Sync", style = style, maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = style.fontSize))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AddressForm(
    home: String, onHome: (String) -> Unit, away: String, onAway: (String) -> Unit,
    method: Method, onMethod: (Method) -> Unit, token: String, onToken: (String) -> Unit,
    busy: Boolean, errors: List<String>, tight: Boolean, connect: () -> Unit,
) {
    DpadField { m -> OutlinedTextField(
        home, onHome, m.fillMaxWidth(), singleLine = true,
        label = { Text("RomM's address at home") }, placeholder = { Text("e.g. http://192.168.1.20:8080", color = Tone.faint) }, leadingIcon = { Icon(Icons.Outlined.Wifi, null) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    ) }
    Spacer(Modifier.height(10.dp))
    DpadField { m -> OutlinedTextField(
        away, onAway, m.fillMaxWidth(), singleLine = true,
        label = { Text("Away from home (optional)") }, placeholder = { Text("e.g. https://romm.example.com", color = Tone.faint) }, leadingIcon = { Icon(Icons.Outlined.VpnLock, null) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    ) }
    Spacer(Modifier.height(6.dp))
    // Not while signing in, which would carry on as it began.
    AllowHttpRow(enabled = !busy)
    Spacer(Modifier.height(if (tight) 4.dp else 8.dp))
    if (!tight) { Eyebrow("Sign in with"); Spacer(Modifier.height(6.dp)) }
    Choice(listOf(Method.CODE to "QR code", Method.TOKEN to "API token"), method, onMethod, icons = mapOf(Method.CODE to Icons.Outlined.QrCode2, Method.TOKEN to Icons.Outlined.Key))
    if (method == Method.TOKEN) {
        Spacer(Modifier.height(10.dp))
        DpadField { m -> OutlinedTextField(
            token, onToken, m.fillMaxWidth(), singleLine = true,
            label = { Text("Client API token") }, leadingIcon = { Icon(Icons.Outlined.Key, null) }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        ) }
    }
    errors.forEach { Spacer(Modifier.height(8.dp)); Muted(it, color = MaterialTheme.colorScheme.error) }
    Spacer(Modifier.height(if (tight) 8.dp else 16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Btn("Connect", connect, kind = BtnKind.PRIMARY, icon = Icons.Outlined.Link, enabled = !busy && (method == Method.CODE || token.isNotBlank()))
        if (busy) { Spacer(Modifier.width(12.dp)); LoadingIndicator(Modifier.size(36.dp)) }
    }
}

@Composable
internal fun QrCode(url: String, modifier: Modifier) {
    val qr = remember(url) { qrCode(url) }
    Image(qr, "QR code for $url", filterQuality = FilterQuality.None, modifier = modifier.clip(R.radiusMd).background(Color.White).padding(12.dp))
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PairingDetails(
    code: String, verifyUrl: String, links: List<Pair<String, String>>, pick: Int, onPick: (Int) -> Unit,
    expiresAt: Long, align: Alignment.Horizontal,
) {
    val center = align == Alignment.CenterHorizontally
    Column(Modifier.fillMaxWidth(), horizontalAlignment = align) {
        Text("Approve this device in RomM", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Muted("Scan the code, or open this in a browser signed in to RomM:")
        if (links.size > 1) {
            Spacer(Modifier.height(10.dp))
            // The approving phone may be on the home network or away from it (over the VPN).
            Choice(
                links.indices.map { it to if (links[it].first == "home") "Home network" else "Away (VPN)" }, pick, onPick,
                icons = links.indices.associateWith { if (links[it].first == "home") Icons.Outlined.Wifi else Icons.Outlined.VpnLock },
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(verifyUrl, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, textAlign = if (center) TextAlign.Center else TextAlign.Start)
        Spacer(Modifier.height(16.dp))
        Eyebrow("Code")
        Text(code, fontFamily = FontFamily.Monospace, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            LoadingIndicator(Modifier.size(28.dp))
            Spacer(Modifier.width(8.dp))
            val now by produceState(System.currentTimeMillis()) { while (true) { delay(10_000); value = System.currentTimeMillis() } }
            Muted("Waiting for approval · expires in ${((expiresAt - now) / 60_000).coerceAtLeast(0)} min")
        }
        Spacer(Modifier.height(12.dp))
        Btn("Cancel", { App.remote.cancelPairing() }, kind = BtnKind.DANGER)
    }
}

private fun qrCode(text: String): ImageBitmap {
    val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0)
    val bmp = android.graphics.Bitmap.createBitmap(m.width, m.height, android.graphics.Bitmap.Config.ARGB_8888)
    for (x in 0 until m.width) for (y in 0 until m.height) bmp.setPixel(x, y, if (m.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
    return bmp.asImageBitmap()
}
