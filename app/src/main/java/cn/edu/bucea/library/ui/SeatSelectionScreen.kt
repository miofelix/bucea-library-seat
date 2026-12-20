package cn.edu.bucea.library.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp

/** The two seat selection modes share a fixed header and retain their own UI state. */
@Composable
fun SeatSelectionScreen(
    layoutSelected: Boolean,
    onSelectLayout: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    refreshEnabled: Boolean = true,
    viaVpn: Boolean = false,
    searchContent: @Composable () -> Unit,
    layoutContent: @Composable () -> Unit,
) {
    val contentState = rememberSaveableStateHolder()
    val focusManager = LocalFocusManager.current
    val useLayout = viaVpn || layoutSelected
    Column(modifier.fillMaxSize().background(Paper)) {
        LibraryPageHeader(
            title = if (viaVpn) "布局选座" else "选座",
            subtitle = if (viaVpn) "WebVPN · 自选和收藏需切回校园网直连" else "为专注，找一个喜欢的位置。",
            onRefresh = onRefresh,
            refreshDescription = if (useLayout) "刷新座位地图" else "刷新座位筛选",
            refreshEnabled = refreshEnabled,
            modifier = Modifier.padding(start = LibrarySpacing.pageHorizontal, end = LibrarySpacing.pageHorizontal,
                top = LibrarySpacing.pageVertical, bottom = 10.dp),
        )
        if (!viaVpn) LibrarySegmentedTabs(
            labels = listOf("自选座位", "布局选座"),
            selectedIndex = if (layoutSelected) 1 else 0,
            onSelect = { index ->
                if (layoutSelected != (index == 1)) {
                    focusManager.clearFocus()
                    onSelectLayout(index == 1)
                }
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = LibrarySpacing.pageHorizontal),
            enabled = enabled,
        )
        Box(Modifier.fillMaxWidth().weight(1f)) {
            contentState.SaveableStateProvider(if (useLayout) "layout" else "search") {
                if (useLayout) layoutContent() else searchContent()
            }
        }
    }
}
