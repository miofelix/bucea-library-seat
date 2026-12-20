package cn.edu.bucea.library.data

import cn.edu.bucea.library.data.models.LibrarySeat
import cn.edu.bucea.library.data.models.NativeMapRoom
import cn.edu.bucea.library.data.models.NativeMapState
import cn.edu.bucea.library.data.models.SeatTimes

/** Only the user's choices survive reauthentication. No form, credentials or proof is retained. */
internal data class WebVpnDraft(
    val accountId: String,
    val date: String,
    val roomId: String?,
    val room: String,
    val seatId: String,
    val seatLabel: String,
    val start: String?,
    val end: String?,
) {
    fun resolveRoom(rooms: List<NativeMapRoom>): NativeMapRoom? = rooms.singleOrNull { candidate ->
        if (roomId != null) candidate.id == roomId && candidate.name == room
        else candidate.name.isNotBlank() && (room == candidate.name || room.endsWith("图书馆${candidate.name}") ||
            listOf(" ", "，", ",", "、", "/").any { room.endsWith(it + candidate.name) })
    }

    fun recheck(account: SavedAccount, map: NativeMapState): LibrarySeat? {
        if (account.id != accountId || account.route != AccessRoute.WEB_VPN ||
            map.error != null || map.verificationRequired || map.filters["onDate"] != date ||
            map.options.dates.none { it.value == date }) return null
        val layout = map.layout ?: return null
        if (layout.verificationRequired) return null
        if (roomId == null) {
            val resolved = resolveRoom(map.rooms) ?: return null
            if (resolved.id != layout.roomId || resolved.name != layout.roomName) return null
        } else if (layout.roomId != roomId || layout.roomName != room) return null
        val cell = layout.cells.singleOrNull { it.seat?.id == seatId } ?: return null
        return cell.seat?.takeIf { !cell.localOnly && it.available && it.label == seatLabel && it.room == layout.roomName }
    }

    fun validStart(times: SeatTimes) = start?.takeIf { value ->
        !times.verificationRequired && times.options.any { it.value == value }
    }

    fun validEnd(freshStart: String?, times: SeatTimes) = end?.takeIf { value ->
        freshStart != null && start == freshStart && !times.verificationRequired && times.options.any { it.value == value }
    }
}
