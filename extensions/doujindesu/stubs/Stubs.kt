// Compile-only stubs matching Mihon extension-lib 1.6 signatures.
// NOT packaged into the APK; Mihon provides the real classes at runtime.
package eu.kanade.tachiyomi.source.model

import java.io.Serializable

interface SManga : Serializable {
    var url: String
    var title: String
    var thumbnail_url: String?
    var artist: String?
    var author: String?
    var status: Int
    var description: String?
    var genre: String?
    var initialized: Boolean
    companion object {
        const val UNKNOWN = 0
        const val ONGOING = 1
        const val COMPLETED = 2
        const val LICENSED = 3
        const val PUBLISHING_FINISHED = 4
        const val CANCELLED = 5
        const val ON_HIATUS = 6
        fun create(): SManga = throw UnsupportedOperationException()
    }
}

interface SChapter : Serializable {
    var url: String
    var name: String
    var chapter_number: Float
    var scanlator: String?
    var date_upload: Long
    companion object {
        fun create(): SChapter = throw UnsupportedOperationException()
    }
}

open class Page(val url: String = "", var imageUrl: String? = null, var musicKey: String? = null)

class MangasPage(val mangas: List<SManga>, val hasNextPage: Boolean)

open class Filter<T>(val name: String, var state: T)

class FilterList(vararg filters: Filter<*>) : List<Filter<*>> by filters.toList()
