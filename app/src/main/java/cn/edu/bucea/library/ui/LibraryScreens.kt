package cn.edu.bucea.library.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.edu.bucea.library.AccountSummary
import cn.edu.bucea.library.AppThemeColor
import cn.edu.bucea.library.CampusAccess
import cn.edu.bucea.library.LibraryUiState
import cn.edu.bucea.library.data.AccessRoute
import cn.edu.bucea.library.data.models.RegionOverviewState
import cn.edu.bucea.library.data.models.RegionSeatOverview
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val ProjectUrl = "https://github.com/miofelix/bucea-library-seat"
private const val OfficialLibraryUrl = "https://lib.bucea.edu.cn/"
private val ShanghaiZone = ZoneId.of("Asia/Shanghai")

@Composable
internal fun FeatureLoginPrompt(state: LibraryUiState, modifier: Modifier, onLogin: () -> Unit,
    onCheckCampus: () -> Unit, onRoute: (AccessRoute) -> Unit, onAccounts: () -> Unit) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = LibrarySpacing.pageHorizontal, vertical = LibrarySpacing.pageVertical),
        verticalArrangement = Arrangement.spacedBy(LibrarySpacing.sectionGap)) {
        LibraryPageHeader("欢迎来到图书馆", "为专注，找一个好位置。")
        AccessRouteSelector(state.route, state.canChooseRoute, onRoute)
        if (state.viaVpn) {
            WebVpnCard(state, onLogin, onAccounts)
            return@Column
        }
        CampusAccessNotice(state, onCheckCampus)
        LibraryEmptyState("登录后使用图书馆功能", "保存图书馆账号，即可选座和查看预约。", icon = Icons.Outlined.Person)
        Text(state.status, color = Muted, style = MaterialTheme.typography.bodySmall)
        Button(onClick = if (state.activeAccountId == null) onAccounts else onLogin,
            enabled = !state.busy && (state.activeAccountId == null || state.campusAccess == CampusAccess.REACHABLE),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
            Text(if (state.accounts.isEmpty()) "添加账号" else if (state.activeAccountId == null) "选择账号" else "登录图书馆")
        }
    }
}

@Composable
internal fun Dashboard(state: LibraryUiState, hub: LibraryHubState, modifier: Modifier,
    onLogin: () -> Unit, onRefresh: () -> Unit, onOpenLibrary: () -> Unit,
    onReservations: () -> Unit, onAccounts: () -> Unit, onOpenMap: () -> Unit, onFavorites: () -> Unit,
    regions: RegionOverviewState = RegionOverviewState(), onRefreshRegions: () -> Unit = onRefresh,
    onVerifyRegions: () -> Unit = {}, onRegion: (RegionSeatOverview) -> Unit = {},
    onLocateSeat: ((cn.edu.bucea.library.data.models.ReservationMapTarget) -> Unit)? = null,
    onRoute: ((AccessRoute) -> Unit)? = null) {
    val account = state.accounts.firstOrNull { it.id == state.activeAccountId }
    val name = state.overview?.displayName?.takeIf(String::isNotBlank)
        ?: account?.label?.takeIf(String::isNotBlank) ?: "同学"
    val now = java.time.ZonedDateTime.now(ShanghaiZone)
    val greeting = when (now.hour) { in 5..10 -> "早上好"; in 11..13 -> "中午好"; in 14..17 -> "下午好"; else -> "晚上好" }
    var noticesExpanded by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = LibrarySpacing.pageHorizontal, vertical = LibrarySpacing.pageVertical),
        verticalArrangement = Arrangement.spacedBy(LibrarySpacing.sectionGap)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(now.toLocalDate().format(DateTimeFormatter.ofPattern("M 月 d 日 · EEEE", Locale.CHINA)), color = Accent,
                    fontSize = 10.sp, lineHeight = 14.sp, letterSpacing = 1.sp)
                Text(if (state.authenticated) "$greeting，$name" else "给专注，留一席。",
                    style = MaterialTheme.typography.headlineMedium, color = Ink)
                Text("北建大图书馆 · 今天也给专注留一点时间。", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            LibraryIconButton(Icons.Outlined.Person, "管理账号", onAccounts, enabled = !state.busy)
        }
        if (onRoute != null && (!state.authenticated || state.viaVpn || state.campusAccess == CampusAccess.UNREACHABLE))
            AccessRouteSelector(state.route, state.canChooseRoute, onRoute)
        if (state.viaVpn) {
            WebVpnCard(state, onLogin, onAccounts, onOpenMap, onReservations)
            return@Column
        }
        CampusAccessNotice(state, onRefresh)
        HomeOverviewCard(state, onRefresh)
        if (state.authenticated && hub.currentStatus.isNotBlank() && hub.currentStatus != "NO_RESERVATION") {
            HubCurrentReservation(hub.copy(loading = hub.loading || state.busy), onRefresh,
                onConfirmAction = { onReservations() }, onOpenDetails = onReservations, onLocateSeat = onLocateSeat)
        } else if (!state.authenticated && account != null) SessionCard(state, account, onLogin)
        RegionOverviewSection(regions, onRefreshRegions, onVerifyRegions, authenticated = state.authenticated,
            enabled = !state.busy && state.campusAccess == CampusAccess.REACHABLE, onRegion = onRegion)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.Wifi, null, tint = Muted, modifier = Modifier.size(15.dp))
            Text(when (state.campusAccess) {
                CampusAccess.REACHABLE -> "校园网络已连接"
                CampusAccess.UNREACHABLE -> "等待图书馆连接"
                CampusAccess.CHECKING -> "正在检测连接"
                CampusAccess.UNKNOWN -> "等待连接校园网络"
            },
                color = Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
        }
        val notices = state.overview?.notices.orEmpty()
        if (notices.isNotEmpty()) {
            HorizontalDivider(color = Line)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("馆内公告", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { noticesExpanded = !noticesExpanded }) { Text(if (noticesExpanded) "收起" else "查看", fontSize = 12.sp) }
            }
            if (noticesExpanded) LibraryCard {
                notices.forEachIndexed { index, notice ->
                    if (index > 0) HorizontalDivider(color = Line)
                    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.padding(top = 8.dp).size(5.dp).clip(CircleShape).background(Accent))
                        Text(notice, style = MaterialTheme.typography.bodySmall, color = Muted,
                            lineHeight = 20.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.Info, null, tint = Muted, modifier = Modifier.size(16.dp))
            Text("到馆后请连接图书馆内部 Wi-Fi 签到。", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

@Composable
private fun HomeOverviewCard(state: LibraryUiState, onRefresh: () -> Unit) {
    val values = listOf(state.overview?.available, state.overview?.inUse, state.overview?.awaitingSignIn)
        .map { it?.takeIf { count -> count >= 0 } }
    val complete = values.all { it != null }
    val hasData = values.any { it != null }
    val status = when {
        state.busy -> "正在同步"
        !hasData -> "尚未同步"
        state.overviewStale -> "上次数据"
        !complete -> "部分数据待同步"
        else -> "最新同步"
    }
    val configuration = LocalConfiguration.current
    val stackedMetrics = configuration.screenWidthDp < 340 || configuration.fontScale > 1.25f
        || values.any { it != null && it.toString().length > 5 }
    val metricColors = listOf(MaterialTheme.colorScheme.tertiary, Color(0xFF868993), Color(0xFFB28A32))
    LibraryCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.AutoStories, null, tint = Accent, modifier = Modifier.size(17.dp))
            Text("当前馆内概况", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f))
            LibraryIconButton(Icons.Outlined.Refresh, "刷新馆内概况", onRefresh,
                enabled = !state.busy && state.campusAccess != CampusAccess.CHECKING)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(
                when { state.busy -> Accent; !hasData -> Muted; state.overviewStale -> metricColors[2]; else -> Color(0xFF176B48) }))
            Text(status, color = if (state.overviewStale && hasData) Color(0xFF8C631B) else Muted, fontSize = 11.sp, lineHeight = 16.sp)
        }
        if (stackedMetrics) {
            Column(verticalArrangement = Arrangement.spacedBy(LibrarySpacing.itemGap)) {
                HomeOverviewMetric("空闲座位", values[0], metricColors[0], true, Modifier.fillMaxWidth(), horizontal = true)
                HomeOverviewMetric("正在使用", values[1], metricColors[1], false, Modifier.fillMaxWidth(), horizontal = true)
                HomeOverviewMetric("等待签到", values[2], metricColors[2], false, Modifier.fillMaxWidth(), horizontal = true)
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HomeOverviewMetric("空闲座位", values[0], metricColors[0], true, Modifier.weight(1.3f))
            HomeOverviewMetric("正在使用", values[1], metricColors[1], false, Modifier.weight(1f))
            HomeOverviewMetric("等待签到", values[2], metricColors[2], false, Modifier.weight(1f))
        }
        // This is a distribution of the three reported states, never a capacity or occupancy estimate.
        val reportedTotal = if (complete) values.sumOf { requireNotNull(it).toLong() } else 0L
        if (reportedTotal > 0) {
            Row(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(6.dp))
                .semantics { contentDescription = "馆内状态分布：空闲${values[0]}席，使用${values[1]}席，等待签到${values[2]}席" }) {
                values.forEachIndexed { index, value ->
                    if (requireNotNull(value) > 0) Box(Modifier.weight(value.toFloat() / reportedTotal.toFloat())
                        .fillMaxHeight().background(metricColors[index]))
                }
            }
        }
        Text(when {
            !hasData -> "同步后查看馆内情况。"
            state.overviewStale -> "上次同步的数据，刷新后查看最新情况。"
            !complete -> "部分馆内数据尚未同步，请刷新后查看。"
            else -> "馆内状态一眼可见，选一个适合的位置。"
        }, color = Muted, fontSize = 11.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun HomeOverviewMetric(title: String, value: Int?, markerColor: Color, prominent: Boolean,
    modifier: Modifier, horizontal: Boolean = false) {
    val number = value?.toString() ?: "—"
    val valueColor = if (prominent && value != null) Accent else if (value == null) Muted else Ink
    val fontSize = if (horizontal) 26.sp else if (prominent) 34.sp else 25.sp
    if (horizontal) Row(modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(markerColor))
        Text(title, color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(number, color = valueColor, fontSize = fontSize, fontWeight = FontWeight.SemiBold)
    } else Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(number, color = valueColor, fontSize = fontSize, lineHeight = if (prominent) 38.sp else 32.sp,
            fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.size(5.dp).clip(CircleShape).background(markerColor))
            Text(title, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
private fun SessionCard(state: LibraryUiState, account: AccountSummary, onLogin: () -> Unit) {
    LibraryCard {
        Text(account.label.ifBlank { account.username }, color = Ink, style = MaterialTheme.typography.titleMedium)
        Text(state.status, style = MaterialTheme.typography.bodySmall, color = Muted)
        Button(onClick = onLogin, enabled = !state.busy && (state.viaVpn || state.campusAccess == CampusAccess.REACHABLE),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
            if (state.busy) { CircularProgressIndicator(Modifier.size(16.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
            Text(when {
                state.busy -> "正在登录…"
                state.viaVpn -> "登录 WebVPN"
                else -> "登录图书馆"
            })
        }
    }
}

@Composable
internal fun AccountsScreen(state: LibraryUiState, modifier: Modifier, onSave: (String, String, String) -> Unit,
    onSelect: (String) -> Unit, onDelete: (String) -> Unit, onLogin: () -> Unit,
    onChangePassword: () -> Unit, onLogout: () -> Unit, onCheckCampus: () -> Unit,
    onRename: (String, String) -> Unit, message: String? = null,
    onRoute: ((AccessRoute) -> Unit)? = null,
    onVpnLogin: ((String, String, String, Boolean) -> Unit)? = null) {
    var editingAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var showEditor by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<AccountSummary?>(null) }
    val active = state.accounts.firstOrNull { it.id == state.activeAccountId }
    val editing = state.accounts.firstOrNull { it.id == editingAccountId }
    LaunchedEffect(editingAccountId, state.accounts) {
        if (editingAccountId != null && editing == null) showEditor = false
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = LibrarySpacing.pageHorizontal, vertical = LibrarySpacing.pageVertical),
        verticalArrangement = Arrangement.spacedBy(LibrarySpacing.sectionGap)) {
        LibraryPageHeader("账号管理", "你的登录信息，仅保存在本机。")
        if (onRoute != null) AccessRouteSelector(state.route, state.canChooseRoute, onRoute)
        if (!state.viaVpn) CampusAccessNotice(state, onCheckCampus)
        else if (state.authenticated || active == null) Text(state.status, color = Muted, style = MaterialTheme.typography.bodySmall)
        if (active != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Avatar(active.label.ifBlank { active.username }, 52)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(active.label.ifBlank { "图书馆账号" }, style = MaterialTheme.typography.titleLarge, color = Ink)
                Text("当前使用 · ${active.username} · ${if (state.authenticated) "已登录" else "未登录"}", color = Muted, fontSize = 12.sp)
            }
        }
        LibrarySectionTitle("已保存的账号", actionLabel = "添加", onAction = { editingAccountId = null; showEditor = true }, actionEnabled = !state.busy)
        if (state.accounts.isEmpty()) LibraryEmptyState("添加第一个账号",
            if (state.viaVpn) "使用学号和学校统一认证密码登录。" else "保存图书馆账号，连接校园网后自动登录。", icon = Icons.Outlined.Person)
        state.accounts.forEach { account ->
            AccountCard(account, selected = account.id == state.activeAccountId, busy = state.busy,
                viaVpn = state.viaVpn,
                onSelect = { onSelect(account.id) }, onEdit = { editingAccountId = account.id; showEditor = true },
                onDelete = { deleting = account })
        }
        Button(onClick = { editingAccountId = null; showEditor = true }, enabled = !state.busy, shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(Icons.Outlined.Add, null, Modifier.size(19.dp)); Spacer(Modifier.width(8.dp)); Text("添加账号")
        }
        if (state.authenticated) SettingsGroup {
            if (!state.viaVpn) {
                SettingsEntry(Icons.Outlined.Password, "修改图书馆密码", "当前版本暂不支持", onClick = onChangePassword, enabled = !state.busy)
                HorizontalDivider(color = Line)
            }
            SettingsEntry(Icons.Outlined.Logout, "退出登录", "账号仍会保存在本机", onClick = onLogout, enabled = !state.busy)
        } else if (active != null) SessionCard(state, active, onLogin)
        message?.let { Text(it, color = Accent, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.Shield, null, tint = Muted, modifier = Modifier.size(17.dp))
            Text("账号与密码加密保存在本机，验证码在设备上识别。", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
    if (showEditor && (editingAccountId == null || editing != null)) {
        val rename = { id: String, label: String -> onRename(id, label); showEditor = false }
        AccountEditor(editing, state.route, state.busy, { showEditor = false }, onRename = rename) { username, password, label, remember ->
            showEditor = false
            if (state.viaVpn) onVpnLogin?.invoke(username, password, label, remember)
            else onSave(username, password, label)
        }
    }
    deleting?.let { account -> BusinessAlertDialog(onDismissRequest = { deleting = null },
        title = { Text("删除保存的账号") }, text = { Text("将从此设备删除 ${account.username} 的登录信息、WebVPN 绑定和收藏。") },
        confirmButton = { Button(onClick = { onDelete(account.id); deleting = null }, enabled = !state.busy,
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            shape = RoundedCornerShape(12.dp), modifier = Modifier.heightIn(min = 48.dp)) { Text("删除") } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } }) }
}

@Composable
private fun AccountCard(account: AccountSummary, selected: Boolean, busy: Boolean, viaVpn: Boolean, onSelect: () -> Unit,
    onEdit: () -> Unit, onDelete: () -> Unit) {
    val largeText = LocalConfiguration.current.fontScale > 1.25f
    Surface(onClick = onSelect, enabled = !busy, modifier = Modifier.fillMaxWidth().semantics { this.selected = selected },
        shape = RoundedCornerShape(18.dp), color = if (selected) SoftAccent else Color.White,
        border = BorderStroke(1.dp, if (selected) Accent.copy(alpha = .20f) else Line)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val separateActions = maxWidth < 300.dp || largeText
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Avatar(account.label.ifBlank { account.username }, 36)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(account.label.ifBlank { "图书馆账号" }, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                            maxLines = if (separateActions) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                        Text(account.username, color = Muted, fontSize = 12.sp)
                        if (viaVpn && !account.hasWebVpn) Text("尚未登录 WebVPN", color = Muted, fontSize = 12.sp)
                        if (!viaVpn && !account.hasLibraryPassword) Text("编辑以补填图书馆密码", color = Muted, fontSize = 12.sp)
                    }
                    if (!separateActions) {
                        IconButton(onClick = onEdit, enabled = !busy, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.Edit, "修改 ${account.username}", tint = Muted, modifier = Modifier.size(19.dp))
                        }
                        IconButton(onClick = onDelete, enabled = !busy, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.DeleteOutline, "删除 ${account.username}", tint = Muted, modifier = Modifier.size(19.dp))
                        }
                    }
                }
                if (separateActions) {
                    HorizontalDivider(color = Line)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onEdit, enabled = !busy,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = "修改 ${account.username}" }) {
                            Icon(Icons.Outlined.Edit, null, Modifier.size(19.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("修改")
                        }
                        TextButton(onClick = onDelete, enabled = !busy,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = "删除 ${account.username}" }) {
                            Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(19.dp), tint = Muted)
                            Spacer(Modifier.width(8.dp))
                            Text("删除", color = Muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Avatar(label: String, size: Int) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(SoftAccent), contentAlignment = Alignment.Center) {
        Text(label.take(1), color = Accent, fontSize = (size / 2.5).sp, fontWeight = FontWeight.Medium)
    }
}

/** One protected editor for both routes. The application never copies a password between them. */
@Composable
internal fun AccountEditor(
    account: AccountSummary?, route: AccessRoute, busy: Boolean, onDismiss: () -> Unit,
    onRename: ((String, String) -> Unit)? = null,
    onSave: (username: String, password: String, label: String, rememberPassword: Boolean) -> Unit,
) {
    val vpn = route == AccessRoute.WEB_VPN
    val registry = LocalSaveableStateRegistry.current
    var username by remember(account?.id, registry) { mutableStateOf(account?.username.orEmpty()) }
    var password by remember(account?.id, route, registry) { mutableStateOf("") }
    var label by rememberSaveable(account?.id) { mutableStateOf(account?.label.orEmpty()) }
    var visible by remember(account?.id, route, registry) { mutableStateOf(false) }
    var rememberPassword by remember(account?.id, route, registry) { mutableStateOf(true) }
    val editing = account != null && onRename != null
    val renameOnly = editing && password.isEmpty() && (!vpn || label.trim() != account?.label)
    val validUsername = username.matches(Regex("[A-Za-z0-9]{4,30}"))
    val validPassword = password.isNotBlank() || (password.isEmpty() && (vpn || renameOnly))
    val shape = RoundedCornerShape(12.dp)
    val title = when {
        editing -> "编辑账号"
        vpn -> "登录 WebVPN"
        account != null -> "登录图书馆"
        else -> "添加图书馆账号"
    }
    val passwordLabel = when {
        vpn -> "统一认证密码"
        editing && account?.hasLibraryPassword == true -> "密码（留空不修改）"
        else -> "图书馆密码"
    }
    val action = when {
        renameOnly -> "保存备注"
        !vpn -> if (editing || account == null) "保存账号" else "保存并登录"
        password.isEmpty() -> "去学校网页登录"
        rememberPassword -> "同意并登录"
        else -> "仅本次登录"
    }
    BusinessSelectionSheet(onDismissRequest = onDismiss, secure = true, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(LibrarySpacing.itemGap)) {
            Text(when {
                vpn && editing -> "WebVPN 使用学校统一认证。修改备注时可将密码留空。"
                vpn -> "使用学校统一身份认证，密码留空可在学校页面登录。"
                account == null -> "使用与图书馆网站相同的账号和密码。"
                !account.hasLibraryPassword -> "补填图书馆密码即可使用校园网直连。WebVPN 密码保持不变。"
                else -> "备注可直接保存。如需更新密码，请填写新密码。"
            }, color = Muted, style = MaterialTheme.typography.bodySmall)
            if (account == null) {
                OutlinedTextField(username, { username = it.trim() }, label = { Text("学号 / 账号") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii), enabled = !busy,
                    isError = username.isNotEmpty() && !validUsername,
                    modifier = Modifier.fillMaxWidth().pauseUpdatesWhileFocused(), shape = shape)
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Avatar(account.label.ifBlank { username }, 36)
                    Text(username, color = Ink, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                }
            }
            OutlinedTextField(password, { password = it }, label = { Text(passwordLabel) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), enabled = !busy,
                visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { IconButton(onClick = { visible = !visible }) { Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    if (visible) "隐藏密码" else "显示密码") } },
                modifier = Modifier.fillMaxWidth().pauseUpdatesWhileFocused(), shape = shape)
            if (editing || account == null) {
                OutlinedTextField(label, { label = it }, label = { Text("备注名（可选）") }, singleLine = true, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().pauseUpdatesWhileFocused(), shape = shape)
            }
            if (vpn && password.isNotBlank()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(rememberPassword, enabled = !busy,
                    role = Role.Checkbox, onValueChange = { rememberPassword = it }),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(rememberPassword, onCheckedChange = null)
                    Text("在本机加密保存统一认证密码", style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (vpn && !renameOnly && (password.isNotBlank() || account?.hasWebVpn == true)) {
                Text(when {
                    password.isNotBlank() && rememberPassword -> "核对学号后保存，可用于下次自动登录。"
                    account?.hasWebVpn == true -> "本次登录成功后将移除原有的统一认证密码，图书馆密码保持不变。"
                    else -> "本次登录不保存密码，会话过期后需重新登录。"
                }, color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }, confirmButton = {
        Button(onClick = {
            if (renameOnly) onRename?.invoke(requireNotNull(account).id, label.trim())
            else onSave(username, password, label.trim(), password.isNotBlank() && rememberPassword)
        }, enabled = !busy && validUsername && validPassword, shape = shape,
            modifier = Modifier.heightIn(min = 48.dp)) { Text(action) }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@Composable
internal fun SettingsScreen(state: LibraryUiState, modifier: Modifier, onAutoLogin: (Boolean) -> Unit,
    onAutoSwitch: (Boolean) -> Unit, onThemeColor: (AppThemeColor) -> Unit, updateContent: @Composable () -> Unit) {
    var showColors by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    var updatesExpanded by rememberSaveable { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = LibrarySpacing.pageHorizontal, vertical = LibrarySpacing.pageVertical),
        verticalArrangement = Arrangement.spacedBy(LibrarySpacing.sectionGap)) {
        LibraryPageHeader("设置", "简单一点，刚刚好。")
        SettingsGroup {
            SettingsEntry(Icons.Outlined.Refresh, "应用更新", "检查并管理新版本", onClick = { updatesExpanded = !updatesExpanded }, expanded = updatesExpanded)
            if (updatesExpanded) Box(Modifier.padding(vertical = 8.dp)) { updateContent() }
            HorizontalDivider(color = Line)
            SettingsEntry(Icons.Outlined.Palette, "主题颜色", state.themeColor.label, onClick = { showColors = true }, trailing = {
                Box(Modifier.size(16.dp).clip(CircleShape).background(MaterialTheme.colorScheme.tertiary))
            })
        }
        Column {
            LibrarySectionTitle("登录偏好")
            SettingsGroup {
                PreferenceRow("自动恢复登录", if (state.viaVpn) "会话过期时，使用已保存的统一认证密码登录" else "下次打开时恢复会话", state.autoLogin, onAutoLogin)
                HorizontalDivider(color = Line)
                PreferenceRow("失败时自动切换账号", if (state.viaVpn) "WebVPN 仅支持手动换号" else "使用下一个已保存账号",
                    state.autoSwitch && !state.viaVpn, onAutoSwitch, enabled = !state.viaVpn)
            }
        }
        SettingsGroup {
            SettingsEntry(Icons.Outlined.Language, "官方网站", "北京建筑大学图书馆",
                onClick = { uriHandler.openUri(OfficialLibraryUrl) })
            HorizontalDivider(color = Line)
            SettingsEntry(Icons.Outlined.Info, "关于这个客户端", "北建大图书馆选座", onClick = { showAbout = true })
            HorizontalDivider(color = Line)
            SettingsEntry(Icons.Outlined.Edit, "问题与建议", "分享你的使用体验", onClick = { uriHandler.openUri("$ProjectUrl/issues") })
            HorizontalDivider(color = Line)
            CommunityGroupEntry()
            HorizontalDivider(color = Line)
            SettingsEntry(Icons.Outlined.Code, "开源许可", "MIT 许可与第三方组件", onClick = { showLicenses = true })
        }
        Text("BUCEA-LIBRARY-SEAT · 非官方客户端", color = Muted, fontSize = 11.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally))
    }
    if (showColors) BusinessSelectionSheet(onDismissRequest = { showColors = false }, title = { Text("主题颜色") },
        text = { ThemeColorPicker(state.themeColor, onThemeColor) },
        confirmButton = { Button(onClick = { showColors = false }, shape = RoundedCornerShape(12.dp), modifier = Modifier.heightIn(min = 48.dp)) { Text("完成") } })
    if (showAbout) AboutSheet { showAbout = false }
    if (showLicenses) OpenSourceLicensesSheet { showLicenses = false }
}

@Composable
private fun SettingsGroup(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = Color.White,
        border = BorderStroke(1.dp, Line)) { Column(Modifier.padding(horizontal = LibrarySpacing.cardPadding)) { content() } }
}

@Composable
private fun SettingsEntry(icon: ImageVector, title: String, detail: String, onClick: () -> Unit,
    enabled: Boolean = true, trailing: (@Composable () -> Unit)? = null, expanded: Boolean? = null) {
    Row(Modifier.fillMaxWidth().semantics { if (expanded != null) stateDescription = if (expanded) "已展开" else "已收起" }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 64.dp).padding(vertical = LibrarySpacing.itemGap),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = Accent, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = Ink, style = MaterialTheme.typography.titleSmall)
            Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (trailing != null) trailing() else Icon(
            if (expanded == null) Icons.AutoMirrored.Outlined.ArrowForward else if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            null, tint = Muted, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun PreferenceRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .heightIn(min = 64.dp).padding(vertical = LibrarySpacing.itemGap),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = Ink, style = MaterialTheme.typography.titleSmall)
            Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun AboutSheet(onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    BusinessSelectionSheet(onDismissRequest = onDismiss, title = { Text("关于这个客户端") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(LibrarySpacing.sectionGap)) {
            Text("为建大同学准备的图书馆入口", style = MaterialTheme.typography.titleMedium, color = Ink)
            Text("更方便地选座、查看地图和管理预约。此应用为第三方客户端。", style = MaterialTheme.typography.bodySmall, color = Muted)
            Text("开发：bucea-library-seat 全体贡献者", color = Ink, fontSize = 14.sp)
            Text("欢迎分享使用体验、反馈问题，也欢迎安利给同学。", style = MaterialTheme.typography.bodySmall, color = Muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { uriHandler.openUri(ProjectUrl) }) { Text("GitHub 项目") }
                TextButton(onClick = { uriHandler.openUri("$ProjectUrl/graphs/contributors") }) { Text("贡献者") }
                TextButton(onClick = { uriHandler.openUri("$ProjectUrl/issues") }) { Text("提交问题") }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } })
}

@Composable
internal fun CommunityGroupEntry(
    onOpen: (() -> Unit)? = null,
    onCopy: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().combinedClickable(
        role = Role.Button,
        onClickLabel = "打开 QQ 加群页面",
        onLongClickLabel = "复制 QQ 群号",
        onClick = onOpen ?: { openCommunityGroup(context) },
        onLongClick = onCopy ?: { copyCommunityGroup(context) },
    ).heightIn(min = 64.dp).padding(vertical = LibrarySpacing.itemGap), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Outlined.Groups, null, tint = Accent, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("QQ 交流群：$CommunityGroup", color = Ink, style = MaterialTheme.typography.titleSmall)
            Text("点击打开 QQ · 长按复制", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, tint = Muted, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun CampusAccessNotice(state: LibraryUiState, onCheckCampus: () -> Unit) {
    if (state.campusAccess == CampusAccess.REACHABLE) return
    val context = LocalContext.current
    val unavailable = state.campusAccess == CampusAccess.UNREACHABLE
    val checking = state.campusAccess == CampusAccess.CHECKING
    Surface(modifier = Modifier.fillMaxWidth().semantics { liveRegion = if (unavailable) LiveRegionMode.Assertive else LiveRegionMode.Polite },
        color = if (unavailable) MaterialTheme.colorScheme.errorContainer.copy(alpha = .35f) else SoftAccent,
        shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(LibrarySpacing.cardPadding), verticalArrangement = Arrangement.spacedBy(LibrarySpacing.itemGap)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Icon(Icons.Outlined.Wifi, null, tint = if (unavailable) MaterialTheme.colorScheme.error else Accent, modifier = Modifier.size(20.dp))
                Text(when { unavailable -> "暂时无法访问图书馆"; checking -> "正在检测校园网"; else -> "登录需要校园网" },
                    color = Ink, style = MaterialTheme.typography.titleSmall)
            }
            Text(if (unavailable) "校园网络或图书馆服务可能暂时无法连通。请重新检测连接，或稍后重试。"
                else "请连接可访问图书馆的校园 Wi-Fi，再检测连接。", color = Muted, style = MaterialTheme.typography.bodySmall)
            if (checking) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Accent, strokeWidth = 2.dp)
                Text("正在检查连接…", color = Muted, fontSize = 12.sp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }) { Text("连接校园 Wi-Fi", fontSize = 12.sp) }
                TextButton(onClick = onCheckCampus, enabled = !state.busy && !checking) { Text("重新检测连接", fontSize = 12.sp) }
            }
        }
    }
}
