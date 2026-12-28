package ext.fake

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Response

class FakeFactory : SourceFactory {
    override fun createSources(): List<Source> = List(600) { Fake(it) }
}

class Fake(number: Int) : HttpSource() {
    override val name = "Fake$number"
    override val lang = "en"
    override val supportsLatest = false
    override val baseUrl = "http://10.0.2.2:8000"
    override fun pageListParse(response: Response): List<Page> = List(6) { Page(it, "", "$baseUrl/p${it + 1}.png") }
}
