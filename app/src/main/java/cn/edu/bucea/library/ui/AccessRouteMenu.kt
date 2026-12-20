package cn.edu.bucea.library.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.edu.bucea.library.data.AccessRoute

private val AccessRoute.title get() = when (this) {
    AccessRoute.CAMPUS -> "校园网直连"
    AccessRoute.WEB_VPN -> "WebVPN"
}

/** The connection is a preference. Only the sign-in and account surfaces label it persistently. */
@Composable
internal fun AccessRouteMenu(route: AccessRoute, enabled: Boolean, compact: Boolean = false, onRoute: (AccessRoute) -> Unit) {
    var expanded by remember(route, enabled) { mutableStateOf(false) }
    val description = "切换访问方式"
    Box {
        if (compact) {
            LibraryIconButton(Icons.Outlined.SwapHoriz, description, { expanded = true },
                modifier = Modifier.semantics { stateDescription = route.title }, enabled = enabled)
        } else {
            Surface(onClick = { expanded = true }, enabled = enabled, shape = RoundedCornerShape(24.dp),
                color = Color.White, border = BorderStroke(1.dp, Line),
                modifier = Modifier.semantics { contentDescription = description }) {
                Row(Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(route.title, color = if (enabled) Accent else Muted, fontSize = 13.sp)
                    Icon(Icons.Outlined.ExpandMore, null, tint = if (enabled) Accent else Muted, modifier = Modifier.size(18.dp))
                }
            }
        }
        if (expanded) {
            val interactions = LocalBusinessInteractions.current
            DisposableEffect(interactions) {
                interactions?.dialogs?.let { it.intValue++ }
                onDispose { interactions?.dialogs?.let { it.intValue-- } }
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(16.dp), containerColor = Color.White) {
            AccessRoute.entries.forEach { item ->
                val current = route == item
                val campus = item == AccessRoute.CAMPUS
                val color = if (current) Accent else Ink
                DropdownMenuItem(
                    modifier = Modifier.semantics { selected = current },
                    leadingIcon = { Icon(if (campus) Icons.Outlined.Wifi else Icons.Outlined.Language, null, tint = color) },
                    text = {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(item.title, style = MaterialTheme.typography.titleSmall, color = color)
                            Text(if (campus) "校内 · 图书馆密码" else "校外 · 统一认证密码",
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                    },
                    trailingIcon = { if (current) Icon(Icons.Outlined.Check, null, tint = Accent) },
                    enabled = enabled,
                    onClick = {
                        expanded = false
                        if (!current && enabled) onRoute(item)
                    },
                )
            }
        }
    }
}
