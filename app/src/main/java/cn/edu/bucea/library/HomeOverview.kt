package cn.edu.bucea.library

import cn.edu.bucea.library.data.models.RegionOverviewState

internal data class HomeOverview(
    val free: Int?,
    val inUse: Int?,
    val reserved: Int?,
    val fromRegions: Boolean = false,
    val loading: Boolean = false,
    val stale: Boolean = false,
)

/** Prefer the school's overview. Keep its three metrics together, even if one of them is missing. */
internal fun LibraryUiState.homeOverview(regions: RegionOverviewState, today: String): HomeOverview {
    val reported = HomeOverview(overview?.available?.takeIf { it >= 0 }, overview?.inUse?.takeIf { it >= 0 },
        overview?.awaitingSignIn?.takeIf { it >= 0 }, loading = busy, stale = overviewStale)
    if (!authenticated || reported.free != null || reported.inUse != null || reported.reserved != null) return reported
    if (regions.loading) return reported.copy(loading = true)
    if (!regions.discoveryComplete || regions.discoveryErrors.isNotEmpty() || regions.error != null ||
        regions.verificationRequired || regions.stale || regions.date != today || regions.totalRegions <= 0 ||
        regions.totalRegions != regions.regions.size || regions.completedRegions != regions.totalRegions) return reported

    val seen = mutableSetOf<Pair<String, String>>()
    var free = 0L
    var inUse = 0L
    var reserved = 0L
    for (room in regions.regions) {
        val counts = room.counts ?: return reported
        if (room.date != today || room.loading || room.stale || room.error != null || room.id.isBlank() ||
            room.buildingId.isBlank() || !seen.add(room.buildingId to room.id)) return reported
        val categories = listOf(counts.free, counts.inUse, counts.reserved, counts.away, counts.unavailable,
            counts.unknown, counts.localOnly)
        if (counts.total <= 0 || categories.any { it < 0 } || categories.sumOf { it.toLong() } != counts.total.toLong() ||
            counts.unknown > 0) return reported
        free += counts.free
        inUse += counts.inUse
        reserved += counts.reserved
    }
    if (maxOf(free, inUse, reserved) > Int.MAX_VALUE) return reported
    return HomeOverview(free.toInt(), inUse.toInt(), reserved.toInt(), fromRegions = true, loading = busy)
}
