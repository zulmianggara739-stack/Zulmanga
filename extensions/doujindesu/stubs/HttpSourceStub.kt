// Compile-only stub matching Mihon extension-lib 1.6 HttpSource.
// NOT packaged into the APK; Mihon provides the real class at runtime.
package eu.kanade.tachiyomi.source.online

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response

abstract class HttpSource {
    abstract val name: String
    abstract val lang: String
    abstract val baseUrl: String
    open val supportsLatest: Boolean = false
    open val versionId: Int = 1
    open fun getFilterList(): FilterList = FilterList()
    val headers: Headers by lazy { headersBuilder().build() }
    protected open fun headersBuilder(): Headers.Builder = Headers.Builder()
    protected open fun popularMangaRequest(page: Int): Request = throw UnsupportedOperationException()
    protected open fun popularMangaParse(response: Response): MangasPage = throw UnsupportedOperationException()
    protected open fun latestUpdatesRequest(page: Int): Request = throw UnsupportedOperationException()
    protected open fun latestUpdatesParse(response: Response): MangasPage = throw UnsupportedOperationException()
    protected open fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request = throw UnsupportedOperationException()
    protected open fun searchMangaParse(response: Response): MangasPage = throw UnsupportedOperationException()
    open fun mangaDetailsRequest(manga: SManga): Request = throw UnsupportedOperationException()
    protected open fun mangaDetailsParse(response: Response): SManga = throw UnsupportedOperationException()
    open fun chapterListRequest(manga: SManga): Request = throw UnsupportedOperationException()
    protected open fun chapterListParse(response: Response): List<SChapter> = throw UnsupportedOperationException()
    open fun pageListRequest(chapter: SChapter): Request = throw UnsupportedOperationException()
    protected open fun pageListParse(response: Response): List<Page> = throw UnsupportedOperationException()
    protected open fun imageUrlParse(response: Response): String = throw UnsupportedOperationException()
}
