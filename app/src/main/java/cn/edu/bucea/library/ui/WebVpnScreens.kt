package cn.edu.bucea.library.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.edu.bucea.library.LibraryUiState
import cn.edu.bucea.library.data.AccessRoute

@Composable
internal fun AccessRouteSelector(route: AccessRoute, enabled: Boolean, onRoute: (AccessRoute) -> Unit) {
    LibrarySegmentedTabs(
        labels = listOf("校园网直连", "WebVPN"),
        selectedIndex = if (route == AccessRoute.CAMPUS) 0 else 1,
        onSelect = { index ->
            val next = if (index == 0) AccessRoute.CAMPUS else AccessRoute.WEB_VPN
            if (route != next && enabled) onRoute(next)
        },
        enabled = enabled,
    )
}

@Composable
internal fun WebVpnCard(
    state: LibraryUiState, onLogin: () -> Unit, onAccounts: () -> Unit,
    onOpenMap: () -> Unit = {}, onReservations: () -> Unit = {},
) {
    val account = state.accounts.firstOrNull { it.id == state.activeAccountId }
    val bound = account?.hasWebVpn == true
    val needsSelection = account == null && state.accounts.isNotEmpty()
    LibraryCard {
        Text(account?.let { "${it.label.ifBlank { "图书馆账号" }} · ${it.username}" } ?: "校外访问图书馆",
            color = Ink, style = MaterialTheme.typography.titleMedium)
        Text(state.status, color = Muted, style = MaterialTheme.typography.bodyMedium)
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = SoftAccent)
        if (!state.authenticated) {
            Text("使用学校统一身份认证。登录后将核对图书馆学号，直接进入布局选座。",
                color = Muted, style = MaterialTheme.typography.bodySmall)
            Button(onClick = if (needsSelection) onAccounts else onLogin, enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                Text(if (needsSelection) "选择账号" else if (bound) "登录 WebVPN" else "登录")
            }
            if (account != null) TextButton(onClick = onAccounts, enabled = !state.busy,
                modifier = Modifier.fillMaxWidth()) { Text("管理账号与绑定") }
        } else {
            Button(onClick = onOpenMap, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp)) { Text("布局选座") }
            OutlinedButton(onClick = onReservations, enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp)) { Text("我的预约") }
        }
    }
    WebVpnLimits()
}

@Composable
internal fun WebVpnLimits() {
    Text("WebVPN 支持布局选座、预约和查看记录。自选、收藏、取消等功能请切回校园网直连。签到仍需到馆并连接馆内 Wi-Fi。",
        color = Muted, style = MaterialTheme.typography.bodySmall)
}
