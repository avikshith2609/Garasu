package tachiyomi.domain.history.model

// KMK -->
/**
 * One chapter's reading, for Garasu's reading insights.
 *
 * @param readAt when the chapter was last read (epoch millis).
 * @param readDuration how long it was read, all sessions together (millis).
 * @param mangaId the entry the chapter belongs to.
 */
data class ReadingActivity(
    val readAt: Long,
    val readDuration: Long,
    val mangaId: Long,
)
// KMK <--
