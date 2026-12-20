package cn.edu.bucea.library.data.models

import cn.edu.bucea.library.data.AccessRoute

data class LibraryOption(val value: String, val label: String)

data class SeatSearchOptions(
    val dates: List<LibraryOption> = emptyList(),
    val buildings: List<LibraryOption> = emptyList(),
    val rooms: List<LibraryOption> = emptyList(),
    val durations: List<LibraryOption> = emptyList(),
    val startTimes: List<LibraryOption> = emptyList(),
    val endTimes: List<LibraryOption> = emptyList(),
    val powers: List<LibraryOption> = emptyList(),
    val windows: List<LibraryOption> = emptyList(),
)

data class SeatQuery(
    val onDate: String,
    val building: String = "null",
    val room: String = "null",
    val hour: String = "null",
    val power: String = "null",
    val window: String = "null",
    val startMin: String = "null",
    val endMin: String = "null",
    val name: String = "",
)

data class LibrarySeat(
    val id: String,
    val label: String,
    val room: String,
    val status: String,
    val available: Boolean,
)

data class SeatPage(
    val seats: List<LibrarySeat>,
    val seatNum: Int,
    val nextOffset: Int?,
    val verificationRequired: Boolean = false,
    val message: String = "",
    val verificationUserId: String = "",
)

data class SeatTimes(
    val options: List<LibraryOption>,
    val building: String = "",
    val room: String = "",
    val message: String = "",
    val verificationRequired: Boolean = false,
    val verificationUserId: String = "",
)

/** End times the school offers for 续约; [message] explains an empty list, such as a refusal. */
data class ExtensionTimes(val options: List<LibraryOption>, val message: String = "")

data class ReservationSelection(
    val onDate: String,
    val seat: LibrarySeat,
    val start: LibraryOption,
    val end: LibraryOption,
)

data class PreparedReservation(
    val selection: ReservationSelection,
    val fields: Map<String, String>,
    val verificationRequired: Boolean,
    val accountId: String = "",
    val verificationAuthId: String? = null,
    val actionPath: String = "/selfRes",
    val route: AccessRoute = AccessRoute.CAMPUS,
)

data class ReservationReceipt(
    val number: String,
    val onDate: String,
    val begin: String,
    val end: String,
    val location: String,
    val status: String,
)

data class ReservationResult(
    val success: Boolean,
    val message: String,
    val receipt: ReservationReceipt? = null,
    /** The school refused this action because it requires the library's network. */
    val requiresLibraryWifi: Boolean = false,
    val outcomeUncertain: Boolean = false,
)

/** Validated server schedule; absent or ambiguous fields remain unknown. */
data class ReservationSchedule(
    val date: String? = null,
    val begin: String? = null,
    val end: String? = null,
    val dateLabel: String? = null,
)

data class LibraryHistoryItem(
    val id: String,
    val title: String,
    val details: List<String>,
    val status: String,
    val cancelPath: String? = null,
    val cancelMethod: String? = null,
    val reservationId: String? = null,
    val detailPath: String? = null,
    val schedule: ReservationSchedule = ReservationSchedule(),
)

data class ReservationHistory(
    val items: List<LibraryHistoryItem>,
    val nextOffset: Int?,
    val userStatus: String,
    val message: String,
)

data class LibraryUserState(
    val status: String,
    val softMode: Boolean,
    val details: List<String>,
    val actions: List<String>,
    val actionMessage: String = "",
    /** The server reported a location restriction; this does not inspect the phone's Wi-Fi. */
    val requiresLibraryWifi: Boolean = false,
)
