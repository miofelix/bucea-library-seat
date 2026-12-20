package cn.edu.bucea.library.ui

import android.webkit.WebView

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import cn.edu.bucea.library.MainViewModel
import cn.edu.bucea.library.data.WebVpnSignIn

@Composable
internal fun WebVpnSignInDialog(request: WebVpnSignIn, viewModel: MainViewModel) {
    val available = remember(request) { runCatching { WebView.getCurrentWebViewPackage() != null }.getOrDefault(false) }
    if (!available) {
        LaunchedEffect(request) {
            viewModel.cancelVpnSignIn(request, "系统 WebView 不可用，请更新或启用后重试，也可切回校园网直连")
        }
        return
    }
    val cancel = { viewModel.cancelVpnSignIn(request) }
    Dialog(onDismissRequest = cancel, properties = DialogProperties(
        usePlatformDefaultWidth = false, dismissOnClickOutside = false, securePolicy = SecureFlagPolicy.SecureOn,
    )) {
        val scope = rememberCoroutineScope()
        var step by remember(request) { mutableStateOf(VpnAuthStep.PORTAL) }
        var origin by remember(request) { mutableStateOf("door.bucea.edu.cn") }
        val auth = remember(request) {
            WebVpnAuthBrowser(request, scope, viewModel::recognizeVpnCode,
                report = { next, host -> step = next; origin = host },
                onMap = { viewModel.finishVpnSignIn(request, it) },
                onError = { viewModel.cancelVpnSignIn(request, it) })
        }
        val manual = step.manual
        Surface(color = Paper, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("学校 WebVPN", color = Ink, style = MaterialTheme.typography.titleMedium)
                        Text(origin, color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = cancel) { Text("取消") }
                }
                if (manual) Text(step.text, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = Accent)
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    AndroidView(factory = auth::create, onRelease = { auth.close() },
                        modifier = Modifier.fillMaxSize().then(if (manual) Modifier
                            else Modifier.alpha(0f).clearAndSetSemantics { }),
                        update = { it.isEnabled = manual })
                    if (!manual) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            CircularProgressIndicator(color = Accent)
                            Text(step.text, color = Ink, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}
