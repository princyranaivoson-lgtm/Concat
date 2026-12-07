// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor

import android.util.Log
import android.media.MediaExtractor
import android.media.MediaFormat
import app.concat.editor.api.CaptionSegment
import app.concat.editor.api.Commands
import app.concat.editor.api.ClipKind
import app.concat.editor.export.ExportChoice
import app.concat.editor.export.ExportQuality
import app.concat.editor.export.ExportState
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The export CI's emulators drive (scripts/ci/smoke-android.sh --export):
 * only in a build made with `-Psmoke=true`, and only when a clip named
 * `smoke-export.*` waits in the app's files folder or its media folder.
 * It makes a project, imports the clip, puts it on the timeline and exports
 * it through the same calls the screens make, then says how it ended in
 * the log under the tag the script reads.
 */
object Smoke {
    private const val TAG = "concat"
    private var ran = false

    /** Once a process, from the activity's first start. */
    fun run(app: ConcatApplication) {
        if (!BuildConfig.SMOKE || ran) return
        ran = true
        // Asking for the files folder makes it, which the script waits for.
        val files = app.getExternalFilesDir(null)
        val folders = listOfNotNull(files, app.externalMediaDirs.firstOrNull())
        val clip = folders.firstNotNullOfOrNull { folder ->
            folder.listFiles()?.firstOrNull { it.isFile && it.nameWithoutExtension == "smoke-export" }
        }
        if (clip == null) {
            Log.i(TAG, "smoke: no smoke-export clip in ${folders.joinToString()}; an ordinary launch")
            return
        }
        app.scope.launch {
            try {
                Log.i(TAG, "smoke: exporting ${clip.absolutePath}")
                File(app.projectsDir, "smoke").deleteRecursively()
                val path = app.api.createProject(app.projectsDir.absolutePath, "smoke", 1080, 1920, 30)
                val imported = app.api.import(path, clip.absolutePath)
                val media = imported.media.firstOrNull { it.path == clip.absolutePath } ?: imported.media.first()
                val placed = app.api.apply(path, Commands.addClipsInSequence(listOf(media.id), 0.0))
                val sourceClip = placed.clips.first { it.mediaId == media.id }
                val style = app.api.captionStyles("en").firstOrNull()?.id ?: error("no caption style is available")
                val captionDuration = sourceClip.duration.coerceAtMost(1.0).coerceAtLeast(0.05)
                val captioned = app.api.captionsPlace(
                    path,
                    sourceClip.id,
                    listOf(CaptionSegment(0.0, captionDuration, "Concat export smoke")),
                    "bottom",
                    "medium",
                    style,
                    null,
                )
                check(captioned.clips.any { it.kind == ClipKind.Text }) { "captions.place did not add a text clip to the timeline" }
                Log.i(TAG, "smoke: caption is on the timeline (${captioned.clips.count { it.kind == ClipKind.Text }} text clips)")
                app.api.save(path)
                app.exports.start(path, "smoke", 1080, 1920, ExportChoice(720, null, ExportQuality.Smaller)).getOrThrow()
                when (val end = app.exports.state.first { it is ExportState.Done || it is ExportState.Failed }) {
                    is ExportState.Done -> {
                        val extractor = MediaExtractor()
                        try {
                            extractor.setDataSource(end.file.absolutePath)
                            val video = (0 until extractor.trackCount).asSequence()
                                .map(extractor::getTrackFormat)
                                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                                ?: error("export has no video track")
                            val width = video.getInteger(MediaFormat.KEY_WIDTH)
                            val height = video.getInteger(MediaFormat.KEY_HEIGHT)
                            val duration = video.getLong(MediaFormat.KEY_DURATION)
                            check(width == 720 && height == 1280) { "export is ${width}x$height, expected 720x1280" }
                            check(duration > 0L) { "export video track has no duration" }
                            Log.i(TAG, "smoke: export finished; verified MP4 video track ${width}x$height, ${duration}us, ${end.file.length()} bytes: ${end.file}")
                        } finally {
                            extractor.release()
                        }
                    }
                    is ExportState.Failed -> Log.e(TAG, "smoke: the export run failed: ${end.message}")
                    else -> Unit
                }
            } catch (error: Exception) {
                Log.e(TAG, "smoke: the export run failed: ${error.message}", error)
            }
        }
    }
}
