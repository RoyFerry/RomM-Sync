package app.rommsync.ui

import androidx.compose.runtime.mutableIntStateOf
import app.rommsync.data.LOGS_SCOPE
import app.rommsync.data.OPTIONAL_SCOPES
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.padding
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.jobs.said
import app.rommsync.data.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Asks for this device to be approved in RomM once more, for a permission an earlier sign-in didn't
 * ask for. The sign-in there is keeps working meanwhile, and after if it's dismissed. [onDone] says
 * whether it was approved; [onFailed] is called instead, if given, when RomM couldn't even be asked.
 */
@Composable
fun ApproveAgain(why: String, scopes: Set<String> = emptySet(), onFailed: (() -> Unit)? = null, onDone: (Boolean) -> Unit) {
    val connection by App.remote.connection.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    val close = { if (failed && onFailed != null) onFailed() else onDone(false) }
    val gone = remember { AtomicBoolean() }
    val others = remember { (OPTIONAL_SCOPES - LOGS_SCOPE).any { it !in scopes && App.lacks(it) } }
    LaunchedEffect(Unit) {
        val before = App.settings.rommToken
        val device = App.settings.rommDeviceId
        val started = withContext(Dispatchers.IO) {
            runCatching { App.askAgain(scopes) }.also {
                // Dismissed while RomM was being asked, which can't be interrupted: nobody is left to approve it.
                if (it.isSuccess && gone.get()) App.remote.cancelPairing()
            }
        }
        started.exceptionOrNull()?.let { failed = true; error = it.said(); return@LaunchedEffect }
        val ended = App.remote.connection.first { it.pairing == null }
        when {
            App.settings.rommToken != before -> {
                App.approvedAgain(before, device)
                if (scopes.none { App.lacks(it) }) onDone(true)
                else error = "The permission is still missing. An admin must approve it in full."
            }
            ended.error != null -> error = ended.error
            else -> onDone(false)
        }
    }
    DisposableEffect(Unit) { onDispose { gone.set(true); if (App.remote.connection.value.pairing != null) App.remote.cancelPairing() } }
    val pairing = connection.pairing
    CompositionLocalProvider(LocalFocusSpots provides null) {
        AlertDialog(
            onDismissRequest = close,
            // As wide as Material lets it be: a handheld has little height for the code.
            modifier = Modifier.padding(16.dp), properties = DialogProperties(usePlatformDefaultWidth = false),
            title = { Text("One more permission") },
            text = {
                SizedBox {
                    val wide = maxWidth >= 440.dp
                    val scroll = rememberScrollState()
                    Column(Modifier.dpadScroll(scroll).verticalScroll(scroll)) {
                        Muted(if (others) "$why This also covers platforms, settings, scans and compression." else why)
                        Spacer(Modifier.height(16.dp))
                        error?.let { Muted(it, color = MaterialTheme.colorScheme.error) }
                        if (pairing != null && error == null) {
                            val links = remember(pairing.verifyUrl) { App.pairingLinks(pairing.verifyUrl) }
                            var pick by remember(pairing.verifyUrl) { mutableIntStateOf(links.indexOfFirst { it.second == pairing.verifyUrl }.coerceAtLeast(0)) }
                            val link = links.getOrNull(pick)?.second ?: pairing.verifyUrl
                            val details = @Composable { PairingDetails(pairing.code, link, links, pick, { pick = it }, pairing.expiresAt, Alignment.Start) }
                            if (wide) Row {
                                QrCode(link, Modifier.size(150.dp))
                                Spacer(Modifier.width(20.dp))
                                Column(Modifier.weight(1f)) { details() }
                            } else {
                                QrCode(link, Modifier.size(170.dp).align(Alignment.CenterHorizontally))
                                Spacer(Modifier.height(16.dp))
                                details()
                            }
                        } else if (error == null) Muted("Asking RomM…")
                    }
                }
            },
            confirmButton = { if (pairing == null) Btn("Close", close, kind = BtnKind.TEXT) },
        )
    }
}

/**
 * A way to do something that wants permission [scope] in RomM: at once if the sign-in has it (or it isn't
 * known), else after asking for it, saying [why]. Without it, it's done all the same if [regardless].
 */
@Composable
fun rememberAsking(scope: String, why: String, regardless: Boolean): (() -> Unit) -> Unit = rememberAsking(setOf(scope), why, regardless)

/** [rememberAsking] for several permissions at once. */
@Composable
fun rememberAsking(scopes: Set<String>, why: String, regardless: Boolean): (() -> Unit) -> Unit {
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    waiting?.let { action ->
        ApproveAgain(why, scopes, onFailed = { waiting = null }) { ok ->
            waiting = null
            if (!ok) App.declined += scopes
            if (ok || regardless) action()
        }
    }
    return remember(scopes) { { action -> if (scopes.any { App.lacks(it) && !(regardless && it in App.declined) }) waiting = action else action() } }
}

/** [rememberAsking] for uploads, which RomM lists only once it has scanned for them. */
@Composable
fun rememberAskingToScan() = rememberAsking(
    "tasks.run", "RomM must scan to show uploads, which needs an admin's approval. Close this to upload anyway and scan in RomM yourself.", regardless = true,
)
