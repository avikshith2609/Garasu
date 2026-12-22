package eu.kanade.tachiyomi.data.download

import android.app.Application
import com.hippo.unifile.UniFile
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import mihon.core.archive.archiveReader
import nl.adaptivity.xmlutil.serialization.XML
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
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
 * Garasu: gives a downloaded chapter back to its chapter when its folder's name doesn't match the chapter any more:
 * the source changed the chapter (a new URL, which the name's hash follows, a new scanlator or a new name), or the
 * storage gave a second copy a name of its own ("… (1)"). Such a download is otherwise lost to the app: the chapter
 * shows as not downloaded, Delete after reading can't find it, and it stays under Downloads → On device.
 *
 * A download no chapter matches is matched by the chapter's name (with or without a scanlator before it and a hash
 * after it) to the one chapter that fits and isn't downloaded; otherwise by what the download itself says it is, in its
 * ComicInfo.xml: the chapter's link, or its number. It's renamed for that chapter. One that's read is deleted instead
 * where Delete after reading would have deleted it (the bookmark and category exceptions still apply).
 */
object GarasuDownloadRelinker {

    private val provider: DownloadProvider by injectLazy()
    private val cache: DownloadCache by injectLazy()
    private val downloadManager: DownloadManager by injectLazy()
    private val downloadPreferences: DownloadPreferences by injectLazy()
    private val context: Application by injectLazy()
    private val xml: XML by injectLazy()

    /** A folder name's hash of the chapter URL. */
    private val urlHash = Regex("_[0-9a-f]{6}$")

    private val mutex = Mutex()
    private val allMutex = Mutex()

    @Volatile
    private var lastAll = 0L

    /** Every library title with downloads (at most once a minute, once the downloads are known). */
    suspend fun relinkAll() {
        if (System.currentTimeMillis() - lastAll < 60_000 || !allMutex.tryLock()) return
        val sourceManager: SourceManager by injectLazy()
        val getFavorites: GetFavorites by injectLazy()
        val getChapters: GetChaptersByMangaId by injectLazy()
        try {
            for (manga in getFavorites.await()) {
                if (downloadManager.getDownloadCount(manga) == 0) continue
                lastAll = System.currentTimeMillis()
                val source = sourceManager.get(manga.source) ?: continue
                relink(manga, getChapters.await(manga.id), source)
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Garasu: couldn't look over the downloads" }
        } finally {
            allMutex.unlock()
        }
    }

    /**
     * [manga]'s downloads that none of its [chapters] matches; how many were given back to their chapter, or deleted
     * as read.
     */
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

        var settled = 0
        for (name in unmatched) {
            val file = mangaDir.findFile(name) ?: mangaDir.findFile("$name.cbz")
            if (file == null) {
                // (gone already: only the cache still has it)
                cache.garasuRemoveChapterDirName(manga, name)
                continue
            }
            val cores = setOf(name, name.replace(urlHash, ""))
            val free = chapters.filter { it.id !in downloaded }
            // The same name; otherwise the same name after a scanlator that isn't the chapter's now
            val fits = free.filter { chapter -> keys[chapter.id]!!.any { it in cores } }
                .ifEmpty {
                    free.filter { chapter ->
                        keys[chapter.id]!!.any { key -> cores.any { it.endsWith("_$key") } }
                    }
                }
            // Otherwise what's written in it
            val candidates = if (fits.size == 1) fits else writtenIn(file, chapters, source)
            if (candidates.isEmpty()) {
                logcat { "Garasu: download $name is none of the chapters of ${manga.ogTitle}" }
                continue
            }

            // Whichever of them it is, it's read and would be gone by now
            if (candidates.all { deletedAfterReading(it, chapters) } &&
                downloadManager.garasuDeletable(candidates, manga).size == candidates.size
            ) {
                if (file.delete()) {
                    logcat { "Garasu: download $name was ${candidates.first().name}, which is read: deleted" }
                    cache.garasuRemoveChapterDirName(manga, name)
                    settled++
                }
                continue
            }

            // (a second copy of a chapter that's downloaded stays until the chapter is read)
            val chapter = candidates.singleOrNull()?.takeIf { it.id !in downloaded } ?: continue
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
            settled++
        }
        // (as when a title's last chapter is deleted)
        if (settled > 0 && mangaDir.listFiles()?.isEmpty() == true) {
            downloadManager.deleteManga(manga, source, removeQueued = false)
        }
        settled
    }

    /** A download's name to show: without the hash. */
    fun shownName(name: String): String = name.removeSuffix(".cbz").replace(urlHash, "")

    /** The [chapters] a download can be, going by the ComicInfo.xml it was saved with. */
    private fun writtenIn(file: UniFile, chapters: List<Chapter>, source: Source): List<Chapter> {
        val info = try {
            val text = if (file.isFile) {
                file.archiveReader(context).use { reader ->
                    reader.getInputStream(COMIC_INFO_FILE)?.use { it.readBytes() }
                }
            } else {
                file.findFile(COMIC_INFO_FILE)?.openInputStream()?.use { it.readBytes() }
            } ?: return emptyList()
            xml.decodeFromString(ComicInfo.serializer(), text.decodeToString())
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Garasu: couldn't read which chapter ${file.name} is" }
            return emptyList()
        }
        return chaptersOf(
            number = info.number?.value?.toDoubleOrNull(),
            links = info.web?.value.orEmpty().split(' ').filterTo(HashSet()) { it.isNotBlank() },
            chapters = chapters,
        ) { chapter ->
            try {
                (source as? HttpSource)?.getChapterUrl(chapter.toSChapter())?.trim()
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * The one of the [chapters] with one of the [links] ([linkOf] gives a chapter's); otherwise all with the [number]
     * (several scanlators can have one each), of those with the links if several have them.
     */
    internal fun chaptersOf(
        number: Double?,
        links: Set<String>,
        chapters: List<Chapter>,
        linkOf: (Chapter) -> String?,
    ): List<Chapter> {
        val linked = if (links.isEmpty()) {
            emptyList()
        } else {
            chapters.filter { chapter -> linkOf(chapter)?.let { it in links } == true }
        }
        if (linked.size == 1) return linked
        if (number == null || number < 0) return emptyList()
        return linked.ifEmpty { chapters }.filter { it.chapterNumber == number }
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
