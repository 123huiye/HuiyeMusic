package com.songguomusic.app.data.listening

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Shared by migration and backup staging; Room still validates every opened database. */
object ListeningRecordSchema {
    val createStatements: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `listening_events` (`eventId` TEXT NOT NULL, `revision` INTEGER NOT NULL, `status` TEXT NOT NULL, `firstActivityDate` TEXT NOT NULL, `trackKey` TEXT NOT NULL, `accountScopeKey` TEXT NOT NULL, `confirmedListenedMs` INTEGER NOT NULL, `recordedOrder` INTEGER NOT NULL, `snapshotJson` TEXT NOT NULL, `metadataJson` TEXT NOT NULL, PRIMARY KEY(`eventId`))",
        "CREATE INDEX IF NOT EXISTS `index_listening_events_firstActivityDate` ON `listening_events` (`firstActivityDate`)",
        "CREATE INDEX IF NOT EXISTS `index_listening_events_trackKey` ON `listening_events` (`trackKey`)",
        "CREATE INDEX IF NOT EXISTS `index_listening_events_accountScopeKey` ON `listening_events` (`accountScopeKey`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_listening_events_recordedOrder` ON `listening_events` (`recordedOrder`)",
        "CREATE TABLE IF NOT EXISTS `listening_segments` (`eventId` TEXT NOT NULL, `ordinal` INTEGER NOT NULL, `date` TEXT NOT NULL, `listenedMs` INTEGER NOT NULL, PRIMARY KEY(`eventId`, `ordinal`))",
        "CREATE INDEX IF NOT EXISTS `index_listening_segments_date` ON `listening_segments` (`date`)",
        "CREATE INDEX IF NOT EXISTS `index_listening_segments_eventId_date` ON `listening_segments` (`eventId`, `date`)",
        "CREATE TABLE IF NOT EXISTS `listening_legacy_days` (`date` TEXT NOT NULL, `listenedMs` INTEGER NOT NULL, `songKeysJson` TEXT NOT NULL, PRIMARY KEY(`date`))",
        "CREATE TABLE IF NOT EXISTS `listening_record_state` (`id` INTEGER NOT NULL, `recordingEnabled` INTEGER NOT NULL, `migrationCompleted` INTEGER NOT NULL, `cutoverEpochMs` INTEGER, `legacyDeviceScopeId` TEXT, `mutationEpoch` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    )

    /** Caller owns a transaction: old/new history and migration state are restored together. */
    fun restoreInto(db: SupportSQLiteDatabase, records: ListeningRecordBackup) {
        check(db.inTransaction()) { "恢复聆听记录需要数据库事务" }
        ListeningRecordCodec.validateBackup(records)
        val json = Json
        db.execSQL("DELETE FROM listening_segments")
        db.execSQL("DELETE FROM listening_events")
        db.execSQL("DELETE FROM listening_legacy_days")
        db.execSQL("DELETE FROM listening_record_state")
        records.events.forEach { row ->
            val snapshot = ListeningRecordCodec.decode(row.snapshotJson)
            val entity = snapshot.toEntity(row.metadata, row.recordedOrder)
            db.execSQL("INSERT INTO listening_events (eventId,revision,status,firstActivityDate,trackKey,accountScopeKey,confirmedListenedMs,recordedOrder,snapshotJson,metadataJson,isEffective,hasTrialPlayback) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any>(entity.eventId, entity.revision, entity.status, entity.firstActivityDate, entity.trackKey, entity.accountScopeKey, entity.confirmedListenedMs, entity.recordedOrder, entity.snapshotJson, entity.metadataJson,
                    if (entity.isEffective) 1 else 0, if (entity.hasTrialPlayback) 1 else 0))
            snapshot.segments.forEach { segment ->
                db.execSQL("INSERT INTO listening_segments (eventId,ordinal,date,listenedMs) VALUES(?,?,?,?)", arrayOf<Any>(snapshot.eventId, segment.ordinal, segment.date, segment.listenedMs))
            }
        }
        records.legacyDays.forEach { day ->
            db.execSQL("INSERT INTO listening_legacy_days (date,listenedMs,songKeysJson) VALUES(?,?,?)", arrayOf<Any>(day.date, day.listenedMs, json.encodeToString(day.songKeys)))
        }
        records.state?.let { state ->
            db.execSQL("INSERT INTO listening_record_state (id,recordingEnabled,migrationCompleted,cutoverEpochMs,legacyDeviceScopeId,mutationEpoch) VALUES(?,?,?,?,?,?)",
                arrayOf<Any?>(1, if (state.recordingEnabled) 1 else 0, if (state.migrationCompleted) 1 else 0, state.cutoverEpochMs, state.legacyDeviceScopeId, state.mutationEpoch))
        }
    }
}
