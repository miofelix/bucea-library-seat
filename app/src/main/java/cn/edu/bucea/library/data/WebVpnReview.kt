package cn.edu.bucea.library.data

import cn.edu.bucea.library.data.models.LibraryHistoryItem
import cn.edu.bucea.library.data.models.ReservationSelection
import java.util.Locale

/** A record of the user's choice, never a repeatable request. No form token or proof is saved. */
internal data class WebVpnReview(
    val date: String, val room: String, val seat: String, val start: String, val end: String,
    val accepted: Boolean = false,
) {
    val summary: String get() = "$date  $start – $end\n$room · $seat"

    fun message(confirmed: Boolean = false): String {
        val title = when {
            confirmed -> "已在我的预约中核对成功"
            accepted -> "学校返回预约成功，请核对下方记录"
            else -> "预约结果待核对，请勿重复提交"
        }
        return "$title\n$summary"
    }

    /** Any matching non-terminal row should stop a second booking, even if the list has duplicates. */
    fun alreadyListed(items: List<LibraryHistoryItem>): Boolean =
        items.any { !ReservationStatuses.isInactive(it.status) && matches(it) }

    /** A dynamic start or several matching rows need the user's review after a submission. */
    fun confirmedBy(items: List<LibraryHistoryItem>): Boolean = start != "现在" &&
        items.singleOrNull { !ReservationStatuses.isInactive(it.status) && matches(it) }
            ?.let(CurrentReservationDetails::isAwaitingCheckIn) == true

    private fun matches(item: LibraryHistoryItem): Boolean {
        val schedule = item.schedule
        if (room.isBlank() || seat.isBlank() || schedule.date != date || schedule.end != end ||
            (start != "现在" && schedule.begin != start)) return false
        val places = ReservationHistoryDetails.canonical(item.details).filter { placeField.containsMatchIn(it) }
        val numbers = places.flatMap { line ->
            seatNumber.findAll(line).map { it.groupValues[1].ifBlank { it.groupValues[2] } }
        }.distinct()
        if (numbers.singleOrNull() != seat) return false
        return places.any { line ->
            val location = seatNumber.replace(placeField.replaceFirst(line, ""), "")
                .trim(' ', '，', ',', '、', '/', '-', '号')
            normalizedReservationRoom(location) == normalizedReservationRoom(room) || location.endsWith("图书馆$room") ||
                listOf(" ", "，", ",", "、", "/").any { location.endsWith(it + room) }
        }
    }

    companion object {
        private val placeField = Regex("""^\s*(?:位置|地点|房间|区域|座位(?:号)?)\s*[:：]\s*""")
        private val seatNumber = Regex("""座位(?:号)?\s*[：:]?\s*([0-9A-Za-z-]+)|(?<![0-9A-Za-z-])([0-9A-Za-z-]+)\s*号(?:座位)?""")

        fun from(selection: ReservationSelection) = WebVpnReview(
            selection.onDate, selection.seat.room, selection.seat.label,
            clock(selection.start.value), clock(selection.end.value),
        )

        private fun clock(value: String): String {
            if (value == "now") return "现在"
            val minutes = value.toInt()
            return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)
        }
    }
}
