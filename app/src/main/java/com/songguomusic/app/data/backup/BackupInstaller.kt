package com.songguomusic.app.data.backup

import com.songguomusic.app.data.db.AppDatabase
import java.io.File
import java.io.FileOutputStream

/** Runs in attachBaseContext, before Room, DataStore, providers or player are created. */
internal object BackupInstaller {
    const val DATABASE_PATH = "databases/${AppDatabase.FILE_NAME}"
    val stores = listOf("settings", "listening_stats", "playback_session", "search_preferences",
        "mine_layout", "recommendation_layout", "library_history", "netease_auth", "platform_accounts", "spotify_session")
    // Include device-local sidecars and SQLite journals so restore swaps them atomically and rolls back cleanly.
    val targets = stores.map { "files/datastore/$it.preferences_pb" } +
        listOf(
            "files/datastore/playback_progress.preferences_pb",
            DATABASE_PATH,
            "$DATABASE_PATH-wal",
            "$DATABASE_PATH-shm",
            "$DATABASE_PATH-journal",
        )

    fun folder(dataDir: File) = File(dataDir, "no_backup/local_restore")
    fun write(file: File, bytes: ByteArray) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
    }
    fun install(dataDir: File) {
        val root = folder(dataDir)
        if (!File(root, "ready").exists()) return
        val rollback = File(root, "rollback")
        // If the process stopped between replacements, restore the complete old snapshot first.
        if (File(root, "applying").exists()) {
            rollback(dataDir, rollback)
            check(File(root, "ready").delete()) { "Cannot finalize restore rollback" }
            root.deleteRecursively()
            feedback(dataDir, "恢复中断，已还原原有数据")
            return
        }
        var committed = false
        try {
            for (path in targets) {
                val old = File(dataDir, path)
                if (old.exists()) write(File(rollback, path), old.readBytes())
            }
            write(File(root, "applying"), byteArrayOf(1))
            for (path in targets) {
                val staged = File(root, "new/$path")
                val target = File(dataDir, path)
                if (staged.exists()) replace(target, staged.readBytes())
                else check(!target.exists() || target.delete())
            }
            // Removing this marker commits the transaction. Leftover rollback files are harmless.
            check(File(root, "ready").delete())
            committed = true
            feedback(dataDir, "数据已恢复，账号若已过期需重新登录")
        } catch (error: Exception) {
            if (!committed) {
                if (File(root, "applying").exists()) rollback(dataDir, rollback)
                check(File(root, "ready").delete()) { "Cannot finalize restore rollback" }
            }
            feedback(dataDir, if (committed) "数据已恢复，账号若已过期需重新登录" else "恢复未完成，已保留原有数据")
        }
        root.deleteRecursively()
    }
    private fun feedback(dataDir: File, message: String) {
        // The transaction's ready marker already decides its outcome. Feedback cannot undo it.
        try { write(File(dataDir, "no_backup/restore_result"), message.toByteArray()) }
        catch (_: Exception) { }
    }
    private fun rollback(dataDir: File, backup: File) {
        for (path in targets) {
            val old = File(backup, path)
            val target = File(dataDir, path)
            if (old.exists()) replace(target, old.readBytes()) else check(!target.exists() || target.delete())
        }
    }
    private fun replace(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, target.name + ".restore")
        write(temp, bytes)
        check(temp.renameTo(target)) { "Cannot replace local data" }
    }
}
