package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.injectLazy

// KMK -->
/**
 * Garasu: gives a downloaded chapter back to its chapter when the source changed the chapter so that its folder name
 * doesn't match any more (a new URL, which the name's hash follows, or a new scanlator, or a scanlator where there
 * was none). Such a download is otherwise lost to the app: the chapter shows as not downloaded, Delete after reading
 * can't find it, and it stays under Downloads → On device.
 *
 * A download no chapter matches is matched by the chapter's name (with or without a scanlator before it and a hash
 * after it) to the one chapter that fits and isn't downloaded, and renamed for it. One that's read is then deleted
 * where Delete after reading would have deleted it (the bookmark and category exceptions still apply).
 */
object GarasuDownloadRelinker {

    private val provider: DownloadProvider by injectLazy()
    private val cache: DownloadCache by injectLazy()
    private val downloadManager: DownloadManager by injectLazy()
    private val downloadPreferences: DownloadPreferences by injectLazy()

    /** A folder name's hash of the chapter URL. */
    private val urlHash = Regex("_[0-9a-f]{6}$")

    private val mutex = Mutex()

    @Volatile
    private var lastAll = 0L

    /** Every library title with downloads (at most once a minute). */
    suspend fun relinkAll() {
        val now = System.currentTimeMillis()
        if (now - lastAll < 60_000) return
        lastAll = now
        val sourceManager: SourceManager by injectLazy()
        val getFavorites: GetFavorites by injectLazy()
        val getChapters: GetChaptersByMangaId by injectLazy()
        try {
            for (manga in getFavorites.await()) {
                if (downloadManager.getDownloadCount(manga) == 0) continue
                val source = sourceManager.get(manga.source) ?: continue
                relink(manga, getChapters.await(manga.id), source)
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Garasu: couldn't look over the downloads" }
        }
    }

    /** [manga]'s downloads that none of its [chapters] matches; how many were given back to their chapter. */
    suspend fun relink(manga: Manga, chapters: List<Chapter>, source: Source): Int = mutex.withLock {
        if (source.isLocal()) return@withLock 0
        val names = cache.garasuChapterDirNames(manga)
        if (names.isEmpty()) return@withLock 0
        // The names each chapter's download can have, and the chapters downloaded
        val matched = HashSet<String>()
        val downloaded = HashSet<Long>()
        for (chapter in chapters) {
            val valid = provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                .map { it.removeSuffix(".cbz") }
            if (valid.any { it in names }) downloaded += chapter.id
            matched += valid
        }
        val unmatched = names.filter { it !in matched }
        if (unmatched.isEmpty()) return@withLock 0
        val mangaDir = provider.findMangaDir(manga.ogTitle, source) ?: return@withLock 0
        val keys = chapters.associate { it.id to keysOf(it) }

        var relinked = 0
        val read = mutableListOf<Chapter>()
        for (name in unmatched) {
            val cores = setOf(name, name.replace(urlHash, ""))
            val free = chapters.filter { it.id !in downloaded }
            // The same name; otherwise the same name after a scanlator that isn't the chapter's now
            val fits = free.filter { chapter -> keys[chapter.id]!!.any { it in cores } }
                .ifEmpty {
                    free.filter { chapter ->
                        keys[chapter.id]!!.any { key -> cores.any { it.endsWith("_$key") } }
                    }
                }
            val chapter = fits.singleOrNull() ?: continue
            val file = mangaDir.findFile(name) ?: mangaDir.findFile("$name.cbz") ?: continue
            val newBase = provider.getChapterDirName(chapter.name, chapter.scanlator, chapter.url)
            val newName = if (file.isFile && file.extension == "cbz") "$newBase.cbz" else newBase
            if (mangaDir.findFile(newName) != null) continue
            if (!file.renameTo(newName)) {
                logcat(LogPriority.WARN) { "Garasu: couldn't give the download $name back to its chapter" }
                continue
            }
            logcat { "Garasu: download $name is ${chapter.name} again" }
            cache.garasuRemoveChapterDirName(manga, name)
            cache.addChapter(newBase, mangaDir, manga)
            downloaded += chapter.id
            relinked++
            if (deletedAfterReading(chapter, chapters)) read += chapter
        }
        if (read.isNotEmpty()) downloadManager.deleteChapters(read, manga, source)
        relinked
    }

    /** The names [chapter]'s download could have had, before a scanlator and a hash. */
    private fun keysOf(chapter: Chapter): Set<String> = buildSet {
        for (ascii in listOf(false, true)) {
            for (scanlator in listOf(chapter.scanlator, null)) {
                add(
                    provider.getChapterDirName(
                        chapter.name,
                        scanlator,
                        chapter.url,
                        disallowNonAsciiFilenames = ascii,
                        includeChapterUrlHash = false,
                    ),
                )
            }
        }
    }

    /**
     * Whether Delete after reading would have deleted [chapter] by now: it's read, and so are as many chapters after
     * it as the setting keeps.
     */
    private fun deletedAfterReading(chapter: Chapter, chapters: List<Chapter>): Boolean {
        val slots = downloadPreferences.removeAfterReadSlots.get()
        if (slots < 0 || !chapter.read) return false
        return chapters.count { it.read && it.chapterNumber > chapter.chapterNumber } >= slots
    }
}
// KMK <--
