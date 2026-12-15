package tachiyomi.domain.history.interactor

import tachiyomi.domain.history.model.ReadingActivity
import tachiyomi.domain.history.repository.HistoryRepository

// KMK -->
class GetReadingActivity(
    private val repository: HistoryRepository,
) {

    suspend fun await(): List<ReadingActivity> {
        return repository.getReadingActivity()
    }
}
// KMK <--
