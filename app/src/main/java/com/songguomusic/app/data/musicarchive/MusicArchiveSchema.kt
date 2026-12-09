package com.songguomusic.app.data.musicarchive

import androidx.sqlite.db.SupportSQLiteDatabase

object MusicArchiveSchema {
    val createStatements = listOf(
        "CREATE TABLE IF NOT EXISTS `music_archive_memories` (`id` TEXT NOT NULL, `date` TEXT NOT NULL, `story` TEXT NOT NULL, `mood` TEXT, `pinned` INTEGER NOT NULL, `trackReferenceJson` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        "CREATE INDEX IF NOT EXISTS `index_music_archive_memories_date` ON `music_archive_memories` (`date`)",
        "CREATE INDEX IF NOT EXISTS `index_music_archive_memories_pinned_date_updatedAt` ON `music_archive_memories` (`pinned`,`date`,`updatedAt`)",
    )

    /** Memories are a separate archive; the caller restores all backup sections in one transaction. */
    fun restoreInto(db: SupportSQLiteDatabase, backup: MusicArchiveBackup) {
        check(db.inTransaction()) { "恢复音乐记忆需要数据库事务" }
        MusicArchiveCodec.validateBackup(backup)
        db.execSQL("DELETE FROM music_archive_memories")
        backup.memories.forEach { memory ->
            db.execSQL("INSERT INTO music_archive_memories (id,date,story,mood,pinned,trackReferenceJson,createdAt,updatedAt) VALUES(?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(memory.id, memory.date, memory.story, memory.mood, if (memory.pinned) 1 else 0,
                    memory.track?.let(MusicArchiveCodec::encodeTrack), memory.createdAt, memory.updatedAt))
        }
    }
}
