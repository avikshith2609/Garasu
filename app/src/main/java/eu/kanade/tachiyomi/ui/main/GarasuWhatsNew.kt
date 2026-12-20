package eu.kanade.tachiyomi.ui.main

import android.content.Context
import androidx.compose.runtime.Immutable
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

// KMK -->
/**
 * Garasu: the What's new shown at the first launch after an update. Its notes are the release notes
 * (RELEASE_NOTES.md, bundled as an asset by the build), and it shows only those not shown on this device before.
 * A note is known by its bold title, so rewording one doesn't show it again, while a new change (a new title) does.
 */
object GarasuWhatsNew {

    private const val ASSET = "garasu/release_notes.md"

    @Immutable
    data class Note(val title: String?, val text: String) {
        val key: String get() = (title ?: text).lowercase()
    }

    private val seen by lazy {
        Injekt.get<PreferenceStore>().getStringSet(Preference.appStateKey("garasu_seen_release_notes"), emptySet())
    }

    /** The notes in this build, in their order. */
    fun read(context: Context): List<Note> = try {
        context.assets.open(ASSET).bufferedReader().use { parse(it.readText()) }
    } catch (_: IOException) {
        emptyList()
    }

    /**
     * The notes' bullets ("- " lines, and the indented lines continuing them); a bullet starting with a bold part
     * ("**Title:** text") has it as its title. Headings and other lines are left out.
     */
    fun parse(markdown: String): List<Note> {
        val bullets = mutableListOf<StringBuilder>()
        var inBullet = false
        markdown.lineSequence().forEach { line ->
            when {
                line.startsWith("- ") -> {
                    bullets += StringBuilder(line.removePrefix("- ").trim())
                    inBullet = true
                }
                inBullet && line.startsWith("  ") && line.isNotBlank() -> bullets.last().append(' ').append(line.trim())
                else -> inBullet = false
            }
        }
        return bullets.map { bullet ->
            val text = bullet.toString()
            val title = TITLE.find(text)
            if (title != null) {
                Note(
                    title = title.groupValues[1].trim().trimEnd(':', '.').trim(),
                    text = text.substring(title.range.last + 1).trim(),
                )
            } else {
                Note(title = null, text = text)
            }
        }
    }

    private val TITLE = Regex("""^\*\*(.+?)\*\*""")

    /**
     * The notes to show now: those not shown before. On a new install ([firstLaunch]) nothing is: every note is
     * taken as shown.
     */
    fun unseen(context: Context, firstLaunch: Boolean): List<Note> {
        val notes = read(context)
        if (firstLaunch) {
            markSeen(notes)
            return emptyList()
        }
        val shown = seen.get()
        return notes.filter { it.key !in shown }
    }

    fun markSeen(notes: List<Note>) {
        if (notes.isEmpty()) return
        seen.set(seen.get() + notes.map { it.key })
    }
}
// KMK <--
