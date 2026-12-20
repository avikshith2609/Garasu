package mihon.gradle.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

// KMK -->
/** Garasu: the release notes (RELEASE_NOTES.md) as an asset, garasu/release_notes.md, for the app's What's new. */
abstract class GarasuReleaseNotesTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notesFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun action() {
        outputDir.get().file("garasu/release_notes.md").asFile.apply {
            parentFile.mkdirs()
            writeText(notesFile.asFile.get().readText())
        }
    }
}
// KMK <--
