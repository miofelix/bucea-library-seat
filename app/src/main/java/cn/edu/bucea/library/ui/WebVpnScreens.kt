package cn.edu.bucea.library.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import cn.edu.bucea.library.AccountSummary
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
    val bound = account?.vpnUsername != null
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
                Text(if (needsSelection) "选择账号" else if (bound) "登录 WebVPN" else "绑定 WebVPN")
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

@Composable
internal fun WebVpnBindingSheet(
    account: AccountSummary?, onDismiss: () -> Unit,
    onBind: (student: String, login: String, password: String, label: String, rememberPassword: Boolean) -> Unit,
    onRename: ((String, String) -> Unit)? = null,
) {
    // Never put an identity, password or pending login into the navigation saved-state bundle.
    val registry = LocalSaveableStateRegistry.current
    var student by remember(account?.id, registry) { mutableStateOf(account?.username.orEmpty()) }
    var login by remember(account?.id, registry) { mutableStateOf(account?.vpnUsername?.takeUnless { it == account.username }.orEmpty()) }
    var password by remember(account?.id, registry) { mutableStateOf("") }
    var label by remember(account?.id, registry) { mutableStateOf(account?.label.orEmpty()) }
    var visible by remember { mutableStateOf(false) }
    var rememberPassword by remember(account?.id, registry) { mutableStateOf(true) }
    val validStudent = student.matches(Regex("[A-Za-z0-9]{4,30}"))
    val validLogin = login.length <= 80 && login.none { it.isISOControl() }
    val shape = RoundedCornerShape(12.dp)
    val editing = account?.vpnUsername != null
    BusinessSelectionSheet(
        secure = true,
        onDismissRequest = onDismiss,
        title = { Text(if (editing) "编辑 WebVPN 绑定" else "绑定 WebVPN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LibrarySpacing.itemGap)) {
                Text("学号用于核对图书馆身份。统一认证账号与学号相同时，第二栏留空即可。",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(student, { student = it.trim() }, label = { Text("图书馆学号") },
                    singleLine = true, readOnly = account != null, shape = shape,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    isError = student.isNotBlank() && !validStudent,
                    modifier = Modifier.fillMaxWidth().pauseUpdatesWhileFocused())
                OutlinedTextField(login, { login = it.trim() }, label = { Text("统一认证账号（选填）") },
                    placeholder = { Text("默认使用图书馆学号") }, singleLine = true, shape = shape,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii), isError = !validLogin,
                    modifier = Modifier.fillMaxWidth().pauseUpdatesWhileFocused())
                OutlinedTextField(password, { password = it }, label = { Text("统一认证密码（选填）") },
                    singleLine = true, shape = shape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { IconButton(onClick = { visible = !visible }) {
                        Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            if (visible) "隐藏密码" else "显示密码")
                    } }, modifier = Modifier.fillMaxWidth().pauseUpdatesWhileFocused())
                OutlinedTextField(label, { label = it }, label = { Text("备注名（可选）") },
                    singleLine = true, shape = shape, modifier = Modifier.fillMaxWidth().pauseUpdatesWhileFocused())
                if (password.isNotBlank()) Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(rememberPassword,
                        role = Role.Checkbox, onValueChange = { rememberPassword = it }),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(rememberPassword, onCheckedChange = null)
                    Text("在本机加密保存统一认证密码", style = MaterialTheme.typography.bodyMedium)
                }
                Text(if (password.isNotBlank() && rememberPassword) "核对图书馆身份成功后保存，用于下次自动登录。"
                    else if (password.isNotBlank()) "密码仅用于这次认证。绑定成功后不保留统一认证密码，会话过期后需重新登录。"
                    else if (editing) "留空将使用学校网页登录。绑定成功后会移除原来保存的统一认证密码，图书馆密码保持不变。"
                    else "密码留空可在学校网页登录。App 仅保存已验证的会话，过期后需要手动登录。",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(onClick = { onBind(student, login.ifBlank { student }, password, label.trim(), password.isNotEmpty() && rememberPassword) },
                enabled = validStudent && validLogin && (password.isEmpty() || password.isNotBlank()),
                modifier = Modifier.heightIn(min = 48.dp), shape = shape) {
                Text(if (password.isEmpty()) "去学校网页登录" else if (rememberPassword) "同意并登录" else "仅本次登录")
            }
        },
        dismissButton = {
            if (account != null && onRename != null && label.trim() != account.label && password.isEmpty()) {
                TextButton(onClick = { onRename(account.id, label.trim()) }) { Text("仅保存备注") }
            } else TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
