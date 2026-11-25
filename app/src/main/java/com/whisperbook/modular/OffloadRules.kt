package com.whisperbook.modular

import java.io.IOException

/** What a paired server has already been sent for one book; never holds a token. */
internal interface UploadJournal {
    fun uploaded(): Set<String>

    fun record(sha: String)

    fun clear()
}

/** The decisions of a companion call, in plain Kotlin so they run on the JVM. */
internal object Offload {
    const val FRENCH_VOICE_PROFILE = "piper-fr-v1"
    const val FRENCH_REFUSAL = "French voices stay on the phone"

    private val LOST_CODES = setOf("undeclared_artifact", "forbidden")

    /** The adapter that runs [operation]; anything but document, cast and voice is refused. */
    fun adapterFor(operation: String): String =
        when (operation.substringBefore('.', "")) {
            "document" -> "whisperbook-document"
            "cast" -> "whisperbook-cast"
            "voice" -> "whisperbook-voice"
            else ->
                throw IllegalArgumentException(
                    "Only document, cast and voice stages can be offloaded"
                )
        }.also { require(operation.substringAfter('.', "").isNotEmpty()) { "Unknown operation" } }

    /** The largest artifact the phone uploads or downloads (64 MiB). */
    const val UPLOAD_CAP_BYTES = 64L * 1024 * 1024

    /**
     * A reference's length is fine when it is positive and, unless the server already holds the
     * file as a resident model asset (never uploaded), within [UPLOAD_CAP_BYTES].
     */
    fun referenceSizeOk(byteLength: Long, resident: Boolean): Boolean =
        if (resident) byteLength > 0 else byteLength in 0..UPLOAD_CAP_BYTES

    /**
     * A reference's `schema_version` is valid when it is an integer of 1 or more: a version-2
     * `cast_candidates` or `voice_library` passes like a version 1.
     */
    fun schemaVersionOk(stated: Any?): Boolean =
        (stated is Int && stated >= 1) || (stated is Long && stated >= 1)

    /** What to do with a reference found inside a downloaded JSON output. */
    enum class Nested {
        /**
         * A model file of the request's profile that the server holds: checked, never downloaded.
         */
        HELD,
        /** Any other reference within the cap: downloaded and verified. */
        FETCH,
        /** Over the cap and not held: refused. */
        REFUSED,
    }

    fun nestedReference(sha256: String, byteLength: Long, held: Set<String>): Nested =
        when {
            sha256 in held && referenceSizeOk(byteLength, resident = true) -> Nested.HELD
            referenceSizeOk(byteLength, resident = false) -> Nested.FETCH
            else -> Nested.REFUSED
        }

    /**
     * A failed execution is retried (a new attempt of the same execution) when the server says it
     * can be and fewer than [maxAttempts] attempts have run. No limit stated, no retry.
     */
    fun shouldRetry(retryable: Boolean, attempt: Int, maxAttempts: Int): Boolean =
        retryable && attempt < maxAttempts

    /**
     * A pairing as this phone knows it: the client it pairs as, and the pinned certificate of the
     * server, which is the server's identity (its address may change; another server may answer at
     * the same address, but not with the same certificate).
     */
    data class Pairing(val clientId: String, val pin: String)

    /**
     * Whether pairing as [next] is pairing as [known] again: the same client with the same server.
     */
    fun samePairing(known: Pairing?, next: Pairing): Boolean =
        known != null &&
            known.clientId == next.clientId &&
            known.pin.equals(next.pin, ignoreCase = true)

    /**
     * The pairing id a pairing as [next] gets: that of the pairing it repeats ([samePairing]), the
     * most recent first among [known] (the current pairing and earlier ones, each with its id), so
     * books' routes and owed deletions carry over (Companion's `invite` rotation keeps the client's
     * books), and the stories of a server paired again resume; [fresh] for a new pairing.
     */
    fun pairingIdFor(
        known: List<Pair<Pairing, String>>,
        next: Pairing,
        fresh: () -> String,
    ): String =
        known.lastOrNull { (pairing, id) -> id.isNotEmpty() && samePairing(pairing, next) }?.second
            ?: fresh()

    /** Whether pairing as [next] replaces the [current] pairing with another. */
    fun replacesPairing(current: Pairing?, next: Pairing): Boolean =
        current != null && !samePairing(current, next)

    /** What a client does with an execution the server reports failed or cancelled. */
    enum class AfterFailure {
        /** A new attempt of the same execution. */
        RETRY,
        /**
         * Thrown, and the saved execution forgotten: no output exists, so the next try submits a
         * new execution instead of observing this failure again.
         */
        FORGET,
        /** Thrown as it is: the attempt a retry was just sent for, seen again; its next may run. */
        KEEP,
    }

    /**
     * A failed execution is retried while [shouldRetry] allows and its [attempt] was not retried
     * yet ([lastRetried]); one that is cancelled, not retryable, or out of attempts is forgotten.
     */
    fun afterFailure(
        cancelled: Boolean,
        retryable: Boolean,
        attempt: Int,
        lastRetried: Int,
        maxAttempts: Int,
    ): AfterFailure =
        when {
            cancelled || !shouldRetry(retryable, attempt, maxAttempts) -> AfterFailure.FORGET
            attempt > lastRetried -> AfterFailure.RETRY
            else -> AfterFailure.KEEP
        }

    /** The attempt number in an attempt id (`<execution>-attempt-<n>`); 1 when it states none. */
    fun attemptOf(attemptId: String?): Int =
        attemptId?.let { Regex("-attempt-(\\d+)$").find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?: 1

    /** Every asset sha256 is resident ([resident] is null when the server lists nothing). */
    fun holds(resident: Set<String>?, assetShas: Collection<String>): Boolean =
        assetShas.isEmpty() || (resident != null && resident.containsAll(assetShas))

    /**
     * Refuses what must not leave the phone: another module's adapter, a French voice, or a pinned
     * profile whose model files the server does not hold. No model or profile fallback.
     */
    fun checkProfile(
        operation: String,
        profileId: String,
        adapterId: String,
        assetShas: List<String>,
        holds: (adapter: String, shas: List<String>) -> Boolean,
    ) {
        val adapter = adapterFor(operation)
        require(!(adapter == "whisperbook-voice" && profileId == FRENCH_VOICE_PROFILE)) {
            FRENCH_REFUSAL
        }
        require(adapterId == adapter) { "Profile adapter does not match the operation" }
        require(assetShas.isEmpty() || holds(adapterId, assetShas)) {
            "The server does not hold this profile's model files"
        }
    }

    /** The inputs the server must be sent: not journaled yet, and not a resident model file. */
    fun inputsToUpload(
        inputs: List<String>,
        journal: Set<String>,
        resident: Set<String>,
    ): List<String> = inputs.distinct().filter { it !in journal && it !in resident }

    /** The server releases collected jobs: Companion 0.3.0 and later list their retention. */
    fun releasesJobs(limitNames: Collection<String>): Boolean =
        "job_retention_seconds" in limitNames

    /**
     * After a completed job's outputs are stored: asks a server that keeps no book state to release
     * the job ([delete]), then forgets the saved job ([forget]). A job the server no longer has
     * ([gone]: expired, or deleted with its book) is forgotten as well. When the server cannot be
     * reached the saved job stays, and the server's own retention ends the job there. Returns
     * whether the saved job was forgotten.
     */
    fun release(
        serverReleases: Boolean,
        delete: () -> Unit,
        gone: (IOException) -> Boolean,
        forget: () -> Unit,
    ): Boolean {
        if (!serverReleases) return false
        try {
            delete()
        } catch (e: IOException) {
            if (!gone(e)) return false
        }
        forget()
        return true
    }

    /**
     * The server forgot a saved execution (its retention ended) and the same submission started it
     * again: the observation cursor saved for the old history no longer applies.
     */
    fun historyRestarted(savedCursor: Long, nextCursor: Long): Boolean = nextCursor < savedCursor

    /** The server no longer has this book's artifacts (or the book): send them again once. */
    fun isLostArtifact(status: Int, code: String?): Boolean =
        status == 404 || (status in 400..499 && code in LOST_CODES)

    /**
     * Prepares the book, uploads what the journal lacks, then sends. When the server says it lost
     * the artifacts, clears the book's journal and does all of it once more; a second answer is
     * final. [prepare] gets true on that second go so the book is made again.
     */
    fun <T> submit(
        inputs: List<String>,
        resident: Set<String>,
        journal: UploadJournal,
        upload: (String) -> Unit,
        prepare: (retry: Boolean) -> Unit,
        send: () -> T,
        lost: (IOException) -> Boolean,
    ): T {
        fun attempt(retry: Boolean): T {
            prepare(retry)
            for (sha in inputsToUpload(inputs, journal.uploaded(), resident)) {
                upload(sha)
                journal.record(sha)
            }
            return send()
        }
        return try {
            attempt(false)
        } catch (e: IOException) {
            if (!lost(e)) throw e
            journal.clear()
            attempt(true)
        }
    }
}
