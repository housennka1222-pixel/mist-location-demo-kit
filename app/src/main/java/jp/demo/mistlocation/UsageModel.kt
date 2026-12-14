package jp.demo.mistlocation

/**
 * 利用状況の画面に出すデータ（実データでもデモでも同じ形）。
 * 一覧画面で作ったものを UsageRepository に置き、会議室の詳細画面からも使う。
 */
data class Attendee(
    val name: String,
    val email: String? = null,
    /** その部屋に入った時刻。null なら未着 */
    val since: Long? = null,
)

data class MeetingInfo(
    val subject: String,
    val start: Long,
    val end: Long,
    val invited: Int,
    val joinUrl: String? = null,
)

/** 会議室の予約（自分の予定、または会議室の空き時間情報から） */
data class Booking(val start: Long, val end: Long, val subject: String? = null)

data class RoomStatus(
    val name: String,
    /** いまその部屋にいる人数 */
    val people: Int,
    /** 会議の内容と招待者（自分が招待されている会議のときだけ分かる） */
    val meeting: MeetingInfo? = null,
    val booking: Booking? = null,
    val present: List<Attendee> = emptyList(),
    val absent: List<Attendee> = emptyList(),
    /** 入退室の記録（時刻, 名前, 入室/退室） */
    val entries: List<Triple<Long, String, String>> = emptyList(),
) {
    val isBusy: Boolean get() = people > 0

    /** 予約があるのに誰も来ていない（空予約の可能性） */
    fun isNoShow(now: Long): Boolean = people == 0 && booking != null && now >= booking.start && now < booking.end

    /** 予約者が来なかったときに解放する時刻（開始から RELEASE_AFTER_MS） */
    fun releaseAt(): Long? = booking?.let { it.start + RELEASE_AFTER_MS }

    companion object {
        /** 予約の開始から何分たっても誰も来なければ解放する、というルール */
        const val RELEASE_AFTER_MS = 15 * 60 * 1000L
    }
}

data class DeptStat(val name: String, val present: Int, val total: Int)
data class ZoneCount(val name: String, val people: Int)

data class UsageSnapshot(
    val departments: List<DeptStat>,
    val presentCount: Int,
    val employeeCount: Int,
    val rooms: List<RoomStatus>,
    val zones: List<ZoneCount>,
    val people: List<String>,
    val updatedAt: Long,
    val teamsNote: String? = null,
)

object UsageRepository {
    @Volatile
    var latest: UsageSnapshot? = null
}
