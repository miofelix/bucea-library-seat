package cn.edu.bucea.library.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import cn.edu.bucea.library.LibraryFeatureViewModel
import cn.edu.bucea.library.MainViewModel
import cn.edu.bucea.library.NativeAccountViewModel
import cn.edu.bucea.library.NativeMapViewModel
import cn.edu.bucea.library.NativeVerificationViewModel
import cn.edu.bucea.library.RegionOverviewViewModel
import cn.edu.bucea.library.data.AccessRoute
import cn.edu.bucea.library.data.models.ReservationMapTarget
import cn.edu.bucea.library.update.UpdateViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect

@Composable
fun LibraryApp(viewModel: MainViewModel, features: LibraryFeatureViewModel, regions: RegionOverviewViewModel, maps: NativeMapViewModel,
    nativeAccount: NativeAccountViewModel, verification: NativeVerificationViewModel,
    updates: UpdateViewModel, onInstallUpdate: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val vpnSignIn by viewModel.vpnSignIn.collectAsStateWithLifecycle()
    val seatState by features.search.collectAsStateWithLifecycle()
    val hubState by features.hub.collectAsStateWithLifecycle()
    val reviewRequested by features.reviewRequested.collectAsStateWithLifecycle()
    val favoriteSeatIds by features.favoriteSeatIds.collectAsStateWithLifecycle()
    val regionState by regions.state.collectAsStateWithLifecycle()
    val extensionOptions by features.extensionTimes.collectAsStateWithLifecycle()
    val mutating by features.mutationBusy.collectAsStateWithLifecycle()
    val mapState by maps.mapState.collectAsStateWithLifecycle()
    val accountState by nativeAccount.state.collectAsStateWithLifecycle()
    val verificationState by verification.state.collectAsStateWithLifecycle()
    val updateState by updates.state.collectAsStateWithLifecycle()
    val interactions = remember { BusinessInteractions() }
    var lastTouch by remember { mutableLongStateOf(0L) }
    var updateIdle by remember { mutableStateOf(false) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var layoutSelected by rememberSaveable { mutableStateOf(false) }
    var vpnOpened by rememberSaveable(state.activeAccountId, state.route) { mutableStateOf(false) }
    var keepDestinationFor by rememberSaveable { mutableStateOf<String?>(null) }
    var previousSection by rememberSaveable { mutableStateOf(HubSection.RESERVATIONS) }
    var reservationMapReturnTab by rememberSaveable(state.activeAccountId, state.authenticated) { mutableStateOf<Int?>(null) }
    var signOutOpen by remember { mutableStateOf(false) }
    var accountMessage by remember { mutableStateOf<String?>(null) }
    var verificationOrigin by remember { mutableStateOf("search") }
    var refreshRegionsAfterSync by remember { mutableStateOf(false) }
    val context = LocalContext.current
    fun canChangeConnection() = !features.mutationBusy.value && !features.search.value.reservationBusy &&
        !nativeAccount.state.value.busy && viewModel.vpnSignIn.value == null
    fun changeConnection(change: () -> Unit) {
        val current = viewModel.state.value
        if (!canChangeConnection()) return
        change()
        if (viewModel.state.value.route != current.route) {
            keepDestinationFor = current.activeAccountId.takeIf { current.authenticated }
            previousSection = features.hub.value.section
            verification.dismiss()
            features.bindAccount(null, false)
            regions.bindAccount(null, false)
            maps.bindAccount(null, false)
            nativeAccount.bindAccount(null, false)
            reservationMapReturnTab = null
            accountMessage = null
            refreshRegionsAfterSync = false
        }
    }
    val onRoute: (AccessRoute) -> Unit = { route -> changeConnection { viewModel.setRoute(route) } }
    val openReservations: () -> Unit = {
        features.dismissReservation()
        if (features.hub.value.section != HubSection.RESERVATIONS) features.selectHubSection(HubSection.RESERVATIONS)
        tab = 2
    }
    val locateReservation: (ReservationMapTarget) -> Unit = { target ->
        if (state.authenticated && !state.busy && !mutating && !seatState.reservationBusy && !accountState.busy) {
            features.dismissRecord()
            features.dismissReservation()
            reservationMapReturnTab = tab
            maps.openReservation(target)
            layoutSelected = true
            tab = 1
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapVisible = tab == 1 && layoutSelected && state.authenticated
    fun refreshMap() {
        val draft = features.vpnDraft
        if (state.viaVpn && draft != null && draft.accountId == state.activeAccountId)
            maps.reopen(draft) { features.resumeVpnSelection(draft, it) }
        else maps.refresh()
    }
    LaunchedEffect(state.vpnExpired, state.loginPrompt, state.busy, seatState.reservationBusy, mutating, accountState.busy) {
        if (state.vpnExpired && state.loginPrompt == null && !state.busy && !seatState.reservationBusy && !mutating && !accountState.busy) {
            features.rememberVpnSelection(maps.mapState.value)
            keepDestinationFor = state.activeAccountId
            previousSection = features.hub.value.section
            viewModel.renewVpn()
        }
    }
    LaunchedEffect(features, lifecycleOwner, context) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            features.feedback.collect { message ->
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
    val businessBusy = state.busy || state.loginPrompt != null || vpnSignIn != null || mutating ||
        seatState.loading || seatState.roomsLoading || hubState.loading || mapState.loading || regionState.loading ||
        seatState.reservationBusy || accountState.busy || interactions.focusedInputs.intValue > 0 ||
        seatState.selectedSeat != null || hubState.selectedRecord != null || mapVisible || signOutOpen ||
        verificationState.context != null || extensionOptions.isNotEmpty() || interactions.dialogs.intValue > 0
    LaunchedEffect(businessBusy, lastTouch, lifecycleState) {
        updateIdle = false
        if (!businessBusy && lifecycleState == Lifecycle.State.RESUMED) {
            delay(1500)
            updateIdle = true
        }
    }
    val destinations = listOf("首页" to Icons.Outlined.Home, "选座" to Icons.Outlined.GridView,
        "我的" to Icons.Outlined.AutoStories, "账号" to Icons.Outlined.Person, "设置" to Icons.Outlined.Settings)
    LaunchedEffect(state.activeAccountId, state.authenticated, state.route) {
        val returning = keepDestinationFor != null && keepDestinationFor == state.activeAccountId
        features.bindAccount(state.activeAccountId, state.authenticated,
            if (returning && tab == 2) previousSection else HubSection.RESERVATIONS)
        regions.bindAccount(state.activeAccountId, state.authenticated)
        maps.bindAccount(state.activeAccountId, state.authenticated)
        nativeAccount.bindAccount(state.activeAccountId, state.authenticated)
        verification.dismiss()
        if (!state.authenticated) {
            if (keepDestinationFor == null) layoutSelected = false
            signOutOpen = false
            vpnOpened = false
        } else {
            if (state.viaVpn && !vpnOpened) {
                vpnOpened = true
                if (!features.reviewRequested.value &&
                    (features.vpnDraft != null || !returning)) {
                    layoutSelected = true
                    tab = 1
                }
            }
            keepDestinationFor = null
        }
    }
    LaunchedEffect(reviewRequested, state.authenticated, state.vpnExpired, seatState.reservationBusy) {
        if (state.authenticated && reviewRequested && !state.vpnExpired && !seatState.reservationBusy) {
            if (tab == 2 && !features.hub.value.loading) features.refreshHub() else tab = 2
            features.reviewOpened()
        }
    }
    val activeAccountLabel = state.accounts.firstOrNull { it.id == state.activeAccountId }?.label
    LaunchedEffect(state.activeAccountId, activeAccountLabel, state.authenticated) {
        features.bindAccount(state.activeAccountId, state.authenticated)
        nativeAccount.bindAccount(state.activeAccountId, state.authenticated)
    }
    LaunchedEffect(tab, layoutSelected, state.activeAccountId, state.authenticated, state.route) {
        if (state.authenticated && tab == 1 && !layoutSelected) features.loadSearch()
        if (state.authenticated && tab == 2 && !features.hub.value.loading) features.refreshHub()
        if (mapVisible && !features.reviewRequested.value) refreshMap()
    }
    LaunchedEffect(tab, state.activeAccountId, state.authenticated, state.busy,
        mutating, seatState.reservationBusy, accountState.busy, lifecycleState, refreshRegionsAfterSync) {
        if (!state.busy && !state.authenticated) refreshRegionsAfterSync = false
        if (tab == 0 && state.authenticated && !state.busy && !mutating &&
            !seatState.reservationBusy && !accountState.busy && lifecycleState == Lifecycle.State.RESUMED) {
            regions.bindAccount(state.activeAccountId, state.authenticated)
            features.refreshHome()
            if (refreshRegionsAfterSync) {
                refreshRegionsAfterSync = false
                regions.refresh()
            } else regions.ensureFresh()
        }
    }
    LaunchedEffect(seatState.verificationRequired, mapState.verificationRequired, state.activeAccountId, mapVisible) {
        val id = state.activeAccountId
        if (state.authenticated && id != null && verificationState.context == null) {
            if (mapVisible && mapState.verificationRequired) { verificationOrigin = "map"; verification.begin(id, mapState.verificationUserId) }
            else if (seatState.verificationRequired) { verificationOrigin = "search"; verification.begin(id, seatState.verificationUserId) }
        }
    }
    val verifySearch: () -> Unit = { state.activeAccountId?.let { verificationOrigin = "search"; verification.begin(it, seatState.verificationUserId) } }
    BackHandler(enabled = tab != 0) {
        if (!mutating && !seatState.reservationBusy && !accountState.busy && !state.busy && verificationState.context == null) {
            features.dismissRecord()
            tab = 0
        }
    }
    CompositionLocalProvider(LocalBusinessInteractions provides interactions) {
    LibraryTheme(state.themeColor) {
        Scaffold(modifier = Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial)
                    lastTouch = android.os.SystemClock.elapsedRealtime()
                }
            }
        }, containerColor = Paper, bottomBar = {
            Surface(modifier = Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
                shape = RoundedCornerShape(20.dp), color = Color.White, border = BorderStroke(1.dp, Line),
                tonalElevation = 0.dp, shadowElevation = 0.dp) {
                Row(Modifier.fillMaxWidth().selectableGroup().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    destinations.forEachIndexed { index, (label, icon) ->
                        val selected = tab == index
                        Column(modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                            .background(if (selected) SoftAccent else Color.Transparent)
                            .selectable(selected = selected, role = Role.Tab,
                                enabled = !state.busy && !mutating && !seatState.reservationBusy && !accountState.busy && verificationState.context == null,
                                onClick = { features.dismissRecord(); reservationMapReturnTab = null; tab = index })
                            .heightIn(min = 48.dp).padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Icon(icon, null, Modifier.size(20.dp), tint = if (selected) Accent else Muted)
                            Text(label, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1, color = if (selected) Accent else Muted,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
        }) { padding ->
            LibraryDestinationState(tab, state.activeAccountId, state.authenticated) {
            when {
                tab == 0 -> Dashboard(state.copy(busy = state.busy || mutating || seatState.reservationBusy || accountState.busy), hubState, Modifier.padding(padding), viewModel::login,
                    onRefresh = {
                        if (state.authenticated && state.viaVpn) {
                            regions.refresh()
                        } else {
                            refreshRegionsAfterSync = true
                            viewModel.refresh()
                        }
                        if (state.authenticated) features.refreshHome(force = true)
                    },
                    onReservations = openReservations, onAccounts = { tab = 3 },
                    regions = regionState, onRefreshRegions = regions::refresh,
                    onVerifyRegions = { state.activeAccountId?.let {
                        verificationOrigin = "regions"; verification.begin(it, regionState.verificationUserId)
                    } }, onRegion = { region ->
                        reservationMapReturnTab = null
                        maps.selectRegion(region)
                        tab = 1
                        layoutSelected = true
                    }, onLocateSeat = locateReservation, onRoute = onRoute)
                tab == 1 -> if (state.authenticated) key(state.activeAccountId, state.route) {
                    val selectionEnabled = !state.busy && !mutating && !seatState.reservationBusy &&
                        !accountState.busy && verificationState.context == null
                    val backFromSeats: () -> Unit = {
                        if (selectionEnabled) {
                            features.dismissReservation()
                            tab = reservationMapReturnTab ?: 0
                            if (reservationMapReturnTab != null) maps.showRegionSelector()
                            reservationMapReturnTab = null
                        }
                    }
                    SeatSelectionScreen(
                        layoutSelected = layoutSelected,
                        onSelectLayout = { selected ->
                            features.dismissReservation()
                            reservationMapReturnTab = null
                            if (selected) maps.showRegionSelector()
                            layoutSelected = selected
                        },
                        onRefresh = { if (layoutSelected) refreshMap() else features.refreshSearch() },
                        modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                        enabled = selectionEnabled,
                        refreshEnabled = selectionEnabled && !(if (layoutSelected) mapState.loading else seatState.loading || seatState.roomsLoading),
                        searchContent = {
                            SeatSearchScreen(seatState, features::setFilter, features::searchSeats, features::nextPage, features::previousPage,
                                features::selectSeat, onBack = backFromSeats, onToggleFavorite = features::toggleFavorite,
                                onSelectStart = features::selectStart, onSelectEnd = features::selectEnd, onConfirmReservation = features::confirmReservation,
                                onDismissReservation = features::dismissReservation, onVerify = verifySearch,
                                onRetrySearch = features::retrySearch, onRetryRooms = features::retryRooms,
                                onOpenReservations = openReservations)
                        },
                        layoutContent = {
                            NativeMapScreen(mapState, onFilter = maps::onFilter, onRefresh = { refreshMap() }, onLoadRoom = maps::loadRoom,
                                onListMode = maps::setListMode, onSeat = features::selectMappedSeat, onBack = backFromSeats,
                                onVerify = { state.activeAccountId?.let { verificationOrigin = "map"; verification.begin(it, mapState.verificationUserId) } },
                                showHeader = false, favoriteSeatIds = favoriteSeatIds,
                                onToggleFavorite = features::toggleFavorite,
                                onRestoreLayout = {
                                    reservationMapReturnTab = null
                                    maps.showRegionSelector()
                                    maps.refresh()
                                })
                            seatState.selectedSeat?.let { seat -> NativeReservationDialog(seatState, seat, features::selectStart,
                                features::selectEnd, features::confirmReservation, features::dismissReservation, verifySearch,
                                onOpenReservations = openReservations) }
                        },
                    )
                } else FeatureLoginPrompt(state, Modifier.padding(padding), viewModel::login, viewModel::refresh, onRoute) { tab = 3 }
                tab == 2 -> if (state.authenticated) LibraryHubScreen(hubState, Modifier.padding(padding), features::refreshHub,
                    features::selectHubSection, features::loadMoreHistory, onSearch = { layoutSelected = false; tab = 1 },
                    onFavorite = features::prepareFavoriteBooking,
                    onRemoveFavorite = features::removeFavorite, onAction = features::performAction,
                    onCancelRecord = if (state.viaVpn) null else features::cancelRecord,
                    onOpenRecord = features::openRecord, onDismissRecord = features::dismissRecord,
                    routeSelector = { AccessRouteMenu(state.route,
                        state.canChooseRoute && !seatState.reservationBusy && !mutating && !accountState.busy,
                        compact = true, onRoute = onRoute) },
                    onReviewChecked = features::acknowledgeReview,
                    onLocateSeat = locateReservation,
                    onLocateRecord = { record -> features.locateRecord(record, locateReservation) },
                    favoriteBooking = FavoriteBookingActions(seatState, features::selectFavoriteDate, features::refreshSearch,
                        features::selectStart, features::selectEnd, features::confirmReservation, features::dismissReservation,
                        verifySearch, onOpenReservations = openReservations))
                else FeatureLoginPrompt(state, Modifier.padding(padding), viewModel::login, viewModel::refresh, onRoute) { tab = 3 }
                tab == 3 -> AccountsScreen(state.copy(busy = state.busy || seatState.reservationBusy || mutating || accountState.busy),
                    Modifier.padding(padding), viewModel::saveAccount, viewModel::selectAccount, viewModel::deleteAccount, viewModel::login,
                    onRename = viewModel::renameAccount,
                    onRoute = onRoute, onVpnLogin = viewModel::loginVpn,
                    onChangePassword = {
                        accountMessage = "修改密码当前未实现"
                        Toast.makeText(context, "修改密码当前未实现", Toast.LENGTH_SHORT).show()
                    }, onLogout = { signOutOpen = true }, onCheckCampus = viewModel::refresh, message = accountMessage)
                else -> SettingsScreen(state, Modifier.padding(padding), viewModel::setAutoLogin, viewModel::setAutoSwitch,
                    viewModel::setThemeColor) {
                    UpdateSettings(updateState, updates.installedVersionName, updates.coordinator)
                }
            }
            }
        }
        state.loginPrompt?.takeIf { vpnSignIn == null }?.let { destination ->
            AccountEditor(state.activeAccount, destination, state.busy, onDismiss = viewModel::dismissLogin) { id, password, label, remember ->
                changeConnection { viewModel.submitLogin(id, password, label, remember) }
            }
        }
        vpnSignIn?.let { request -> key(request) { WebVpnSignInDialog(request, viewModel) } }
        if (signOutOpen) SignOutDialog(accountState.accountLabel, state.busy,
            onConfirm = { signOutOpen = false; viewModel.logout() }, onDismiss = { if (!state.busy) signOutOpen = false })
        NativeVerificationDialog(verificationState, verification::refresh, verification::dismiss, onVerified = { proof ->
            features.verificationCompleted(proof, resumeSearch = verificationOrigin == "search")
            verification.dismiss()
            if (verificationOrigin == "map") refreshMap()
            if (verificationOrigin == "regions") regions.onVerified()
        })
        if (extensionOptions.isNotEmpty()) {
            var selected by remember(extensionOptions) { mutableStateOf<String?>(null) }
            val maximumHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.45f).coerceAtMost(360.dp)
            BusinessSelectionSheet(onDismissRequest = features::dismissExtension, title = { Text("续约至") },
                text = { Column(Modifier.fillMaxWidth().heightIn(max = maximumHeight).verticalScroll(rememberScrollState())) {
                    extensionOptions.forEach { option -> TextButton(onClick = { selected = option.value }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (selected == option.value) "✓ ${option.label}" else option.label)
                    } }
                } }, confirmButton = { TextButton(enabled = selected != null, onClick = { selected?.let(features::extendReservation) }) { Text("确认续约") } },
                dismissButton = { TextButton(onClick = features::dismissExtension) { Text("取消") } })
        }
        UpdateDialogs(updateState, updateIdle && !businessBusy && lifecycleState == Lifecycle.State.RESUMED &&
            android.os.SystemClock.elapsedRealtime() - lastTouch >= 1500,
            updates.coordinator, onInstallUpdate)
    }
    }
}
