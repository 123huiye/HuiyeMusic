package com.songguomusic.app.visual.emily

import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** No account identifiers or credentials leave the VM through this snapshot. */
internal data class EmilyAnalysisAuthority(
    val epoch: Long,
    val knownSources: Set<String>,
    val rightsDeadlineMs: Long = Long.MAX_VALUE,
) {
    companion object {
        private val sequence = AtomicLong()
        fun nextEpoch(): Long = sequence.incrementAndGet()
    }
}

/** Renderer-owned encoded bytes only. A candidate is never proof until HTTP revalidates it. */
internal class VerifiedAnalysisMediaStore(
    private val directory: File,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val maxBytes: Long = 64L * 1024 * 1024,
    private val maxEntryBytes: Long = 32L * 1024 * 1024,
    private val maxEntries: Int = 4,
    private val ttlMs: Long = 600_000,
) {
    data class Candidate internal constructor(
        val key: String, val etag: String, val requestIdentity: String,
        val digest: String, val bytes: Long, val mime: String,
        internal val file: File, internal val storedAt: Long,
    )
    data class Proof(val ticket: String, val digest: String, val bytes: Long)
    private data class Ticket(val entry: Candidate, val owner: Long, val expires: Long)
    private val entries = LinkedHashMap<String, Candidate>(4, .75f, true)
    private val tickets = LinkedHashMap<String, Ticket>()
    private val readers = LinkedHashMap<InputStream, Candidate>()
    private var revision = 0L
    private var retainedBytes = 0L
    private var reservedBytes = 0L
    private var inFlight = 0
    private var stores = 0L
    private var proofs = 0L
    private var misses = 0L

    init {
        // Metadata is intentionally process-local; orphaned private bytes are never reusable.
        directory.listFiles()?.filter { it.name.endsWith(".part") || it.name.endsWith(".encoded") }
            ?.forEach { it.delete() }
    }

    @Synchronized fun candidate(key: String): Candidate? {
        prune()
        return entries[key]?.also { if (!it.file.isFile || it.file.length() != it.bytes) remove(it) }
            ?.takeIf { entries[key] === it && now() - it.storedAt <= ttlMs }
    }

    /** Caller has received 304 for the same request and strong validator and rechecked its scope. */
    @Synchronized fun proof(entry: Candidate, owner: Long): Proof? {
        prune()
        if (entries[entry.key] !== entry || now() - entry.storedAt > ttlMs || tickets.size + readers.size >= 2) { misses++; return null }
        val token = UUID.randomUUID().toString()
        tickets[token] = Ticket(entry, owner, now() + 20_000)
        proofs++
        return Proof(token, entry.digest, entry.bytes)
    }

    @Synchronized fun open(ticket: String, owner: Long): Pair<InputStream, Candidate>? {
        prune()
        val lease = tickets.remove(ticket)?.takeIf { it.owner == owner } ?: return null
        val entry = lease.entry
        if (entries[entry.key] !== entry || !entry.file.isFile || entry.file.length() != entry.bytes) return null
        val raw = runCatching { entry.file.inputStream() }.getOrNull() ?: return null
        val input = object : FilterInputStream(raw) {
            private var closed = false
            override fun close() {
                if (closed) return
                closed = true
                try { super.close() } finally { synchronized(this@VerifiedAnalysisMediaStore) {
                    readers.remove(this); prune()
                } }
            }
        }
        readers[input] = entry
        return input to entry
    }

    @Synchronized fun release(ticket: String, owner: Long) {
        if (tickets[ticket]?.owner == owner) tickets.remove(ticket)
        prune()
    }

    @Synchronized fun discard(key: String) {
        tickets.entries.removeAll { it.value.entry.key == key }
        readers.filterValues { it.key == key }.keys.toList().forEach { runCatching { it.close() } }
        entries[key]?.let(::remove)
    }

    fun tee(input: InputStream, key: String, etag: String, requestIdentity: String,
        mime: String, expectedBytes: Long?, current: () -> Boolean): InputStream {
        if (expectedBytes != null && expectedBytes > maxEntryBytes) return input
        val reservation = expectedBytes?.takeIf { it > 0 } ?: maxEntryBytes
        val epoch = synchronized(this) {
            prune()
            if (inFlight >= 2) return input
            val pinned = pinnedKeys()
            while (retainedBytes + reservedBytes + reservation > maxBytes) {
                val victim = entries.values.firstOrNull { it.key !in pinned } ?: break
                remove(victim)
            }
            if (retainedBytes + reservedBytes + reservation > maxBytes) return input
            reservedBytes += reservation
            inFlight++
            revision
        }
        var released = false
        fun releaseReservation() = synchronized(this) {
            if (!released) { released = true; reservedBytes -= reservation; inFlight-- }
        }
        val part = runCatching { directory.mkdirs(); File.createTempFile("analysis-", ".part", directory) }.getOrNull()
            ?: run { releaseReservation(); return input }
        val output = runCatching { part.outputStream() }.getOrElse { part.delete(); releaseReservation(); return input }
        val hash = MessageDigest.getInstance("SHA-256")
        return object : FilterInputStream(input) {
            var count = 0L; var valid = true; var ended = false; var closed = false
            fun abandon() { if (valid) { valid = false; runCatching { output.close() }; part.delete(); releaseReservation() } }
            fun accept(buffer: ByteArray, offset: Int, size: Int) {
                count += size
                if (valid && (count > reservation || !current())) abandon()
                if (valid) try { output.write(buffer, offset, size); hash.update(buffer, offset, size) }
                catch (_: Exception) { abandon() } // Optional retention must never fail the original stream.
            }
            fun eof() {
                if (ended) return
                ended = true
                if (!valid || count <= 0 || expectedBytes != null && count != expectedBytes || !current()) { abandon(); return }
                try {
                    output.close()
                    val digest = hash.digest().joinToString("") { "%02x".format(it) }
                    synchronized(this@VerifiedAnalysisMediaStore) {
                        if (epoch != revision || !current()) { abandon(); return }
                        prune()
                        val pinned = pinnedKeys()
                        if (key in pinned) { abandon(); return }
                        entries[key]?.let(::remove)
                        while (entries.size >= maxEntries || retainedBytes + count > maxBytes) {
                            val victim = entries.values.firstOrNull { it.key !in pinned } ?: break
                            remove(victim)
                        }
                        if (entries.size >= maxEntries || retainedBytes + count > maxBytes) { abandon(); return }
                        val file = File(directory, UUID.randomUUID().toString() + ".encoded")
                        if (!part.renameTo(file)) { abandon(); return }
                        entries[key] = Candidate(key, etag, requestIdentity, digest, count, mime, file, now())
                        releaseReservation(); retainedBytes += count; stores++
                    }
                } catch (_: Exception) { abandon() }
            }
            override fun read(): Int = try {
                `in`.read().also { if (it < 0) eof() else accept(byteArrayOf(it.toByte()), 0, 1) }
            } catch (error: Exception) { abandon(); throw error }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = try {
                `in`.read(buffer, offset, length).also { if (it < 0) eof() else if (it > 0) accept(buffer, offset, it) }
            } catch (error: Exception) { abandon(); throw error }
            override fun skip(length: Long): Long { abandon(); return `in`.skip(length) }
            override fun close() {
                if (closed) return
                closed = true
                if (!ended) abandon()
                try { super.close() } finally { runCatching { output.close() }; part.delete(); releaseReservation() }
            }
        }
    }

    @Synchronized fun clear() {
        revision++; tickets.clear()
        readers.keys.toList().forEach { runCatching { it.close() } }
        entries.values.toList().forEach(::remove)
    }
    @Synchronized fun state(): Map<String, Long> = mapOf("entries" to entries.size.toLong(),
        "bytes" to retainedBytes, "reservedBytes" to reservedBytes, "inFlight" to inFlight.toLong(),
        "tickets" to (tickets.size + readers.size).toLong(), "stores" to stores,
        "proofs" to proofs, "misses" to misses)
    private fun prune() {
        val time = now()
        tickets.entries.removeAll { it.value.expires < time }
        val pinned = pinnedKeys()
        entries.values.toList().filter { time - it.storedAt > ttlMs && it.key !in pinned }.forEach(::remove)
    }
    private fun remove(entry: Candidate) {
        if (entries.remove(entry.key, entry)) { retainedBytes -= entry.bytes; entry.file.delete() }
    }
    private fun pinnedKeys(): Set<String> = tickets.values.map { it.entry.key }.toSet() + readers.values.map { it.key }
    companion object {
        fun permits(etag: String?, cacheControl: String?, vary: String?): Boolean =
            etag != null && etag.length in 2..512 && etag.first() == '"' && etag.last() == '"' &&
                etag.substring(1, etag.lastIndex).none { it == '"' || it.code < 0x21 || it.code > 0x7e } &&
                cacheControl.orEmpty().split(',').none { it.trim().substringBefore('=').equals("no-store", true) } &&
                vary.isNullOrBlank()
        fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
