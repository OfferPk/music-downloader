package com.offerpk.musicdownloader.ai

import android.content.Context
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song

/**
 * Category move migration (v3.71): when the user moves a
 * library song to another section, every AI trace of that
 * song moves with it — the AI entry (tag + hisaab +
 * source score), the play record, the scoped tombstone
 * and the index tombstone. Before this, the entry stayed
 * in the old section, read as deleted there, and taught
 * dislike for a song the user had only re-filed.
 *
 * Zero deletion: rows merge, tombstone keys are added,
 * nothing is removed. A failure in one store never
 * blocks the others or the library move itself.
 */
object AiCategoryMove {

    /** True when every store migrated (or had nothing). */
    fun migrate(
        context: Context,
        song: Song,
        from: ContentCategory,
        to: ContentCategory,
    ): Boolean {
        if (from == to) return true
        var ok = true
        fun step(block: () -> Unit) {
            if (runCatching(block).isFailure) ok = false
        }
        step {
            AiSongsStore(context).migrateCategory(
                song.videoId, from, to,
            )
        }
        step {
            AiRecordStore(context).migrateCategory(
                song.videoId, from, to,
            )
        }
        step {
            AiGeminiIdeasStore(context)
                .migrateTombstoneCategory(
                    song.title, song.uploader, from, to,
                    song.durationSec,
                )
        }
        step {
            AiIndexStore(context).migrateDeletedCategory(
                song.title, song.uploader, from, to,
                    song.durationSec,
            )
        }
        return ok
    }
}
