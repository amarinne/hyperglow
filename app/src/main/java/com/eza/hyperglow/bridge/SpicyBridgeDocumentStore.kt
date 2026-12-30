package com.eza.hyperglow.bridge

import android.os.Bundle
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.abs

data class SpicyBridgeWord(
    val text: String,
    val romanized: String,
    val startMs: Long,
    val endMs: Long,
    val boundaryAfter: Boolean,
    val sourceStart: Int = -1,
    val sourceEnd: Int = -1
)

internal fun normalizeSpicySourceRange(textLength: Int, start: Int, end: Int): Pair<Int, Int> =
    if (start == -1 && end == -1 || start >= 0 && start < end && end <= textLength) {
        start to end
    } else {
        -1 to -1
    }

internal fun normalizeSpicyBoundaryAfter(
    documentVersion: Int,
    boundaryAfter: Boolean?,
    legacyPartOfWord: Boolean?
): Boolean? = if (documentVersion >= 2) boundaryAfter else legacyPartOfWord?.not()

data class SpicyBridgeRuby(val start: Int, val end: Int, val reading: String)

data class SpicyBridgeLayoutGroup(
    val start: Int,
    val end: Int,
    val kind: String,
    val keepTogether: Boolean,
    val confidence: Double
)

/** Sung lines kept on screen at once: the primary plus one overlapping line. */
internal const val MAX_CONCURRENT_LYRIC_LINES = 2
internal const val SPICY_ROW_ROLE_INTERLUDE = "INTERLUDE"
/**
 * Minimum shared window for incidental lead-line overlaps. Explicit backing vocals retain
 * their authored shared window, including short responses below one second.
 */
internal const val MIN_CONCURRENT_OVERLAP_MS = 1_000L

data class SpicyBridgeRow(
    val role: String,
    val startMs: Long,
    val endMs: Long,
    val fillEndMs: Long,
    val alignedRight: Boolean,
    val text: String,
    val romanized: String,
    val translated: String,
    val words: List<SpicyBridgeWord>,
    val ruby: List<SpicyBridgeRuby> = emptyList(),
    val layoutGroups: List<SpicyBridgeLayoutGroup> = emptyList()
)

data class SpicyBridgeDocument(
    val producerId: String,
    val generation: Int,
    val trackUri: String,
    val provider: String,
    val language: String,
    val type: String,
    val durationMs: Long,
    val processingVersion: Int,
    val rows: List<SpicyBridgeRow>,
    val responseCredit: String = ""
) {
    /**
     * A held document stays usable while it describes the same track within
     * [DOCUMENT_DURATION_TOLERANCE_MS] of the state's duration.
     *
     * `producerId` and `generation` are session bookkeeping the producer advances while a document
     * for the previous value is still in flight. Requiring them to match threw away a document that
     * nothing re-requests, which left the rest of the song untimed: no animated fill, and keepalive
     * reduced to the song-change lease. The arrival path still commits only a document whose bundle
     * metadata matched the state, so this gate only decides whether an already-committed document
     * belongs to the track the state is playing.
     */
    fun matches(state: SpicyBridgeState): Boolean =
        trackUri == state.trackUri && documentDurationsAgree(durationMs, state.durationMs)

    fun primaryRowAt(positionMs: Long): SpicyBridgeRow? {
        var lead: SpicyBridgeRow? = null
        var sung: SpicyBridgeRow? = null
        var interlude: SpicyBridgeRow? = null
        for (row in rows) {
            if (positionMs < row.startMs || positionMs >= row.endMs) continue
            if (row.role == "LEAD") {
                if (lead == null || row.startMs >= lead.startMs) lead = row
            } else if (row.role == SPICY_ROW_ROLE_INTERLUDE) {
                // Keep an instrumental row as the fallback only. Producers can briefly overlap
                // an interlude boundary with a BACKGROUND line; treating the first non-LEAD row
                // as primary made that overlap look like a permanent instrumental scene.
                if (interlude == null || row.startMs >= interlude.startMs) interlude = row
            } else if (sung == null || row.startMs >= sung.startMs) {
                sung = row
            }
        }
        return lead ?: sung ?: interlude
    }

    /**
     * Other sung lines shown while [primary] shows: duet/layered rows whose
     * shared window with the primary is positive for explicit backing vocals, or reaches
     * [MIN_CONCURRENT_OVERLAP_MS] for incidental lead-line overlaps.
     * Instrumental-gap rows never join a lyric scene. A still-running overlap
     * joins latest-started first, bounded so the canvas splits into at most
     * [MAX_CONCURRENT_LYRIC_LINES] sections. Otherwise the most recently
     * ended overlap waits for the survivor instead of vanishing mid-duet, so
     * both fade out together. Otherwise, while the primary is solo, the
     * earliest overlap starting inside its window pre-joins as an invisible
     * placeholder, so the pair lays out at duet size before the first sung
     * word and the join itself moves and resizes nothing.
     */
    fun concurrentRowsAt(positionMs: Long, primary: SpicyBridgeRow?): List<SpicyBridgeRow> {
        if (primary == null || primary.role == SPICY_ROW_ROLE_INTERLUDE) return emptyList()
        val covering = rows.asSequence()
            .filter {
                it !== primary && it.role != SPICY_ROW_ROLE_INTERLUDE &&
                    positionMs >= it.startMs && positionMs < it.endMs &&
                    joinsConcurrentScene(primary, it)
            }
            .sortedByDescending { it.startMs }
            .take((MAX_CONCURRENT_LYRIC_LINES - 1).coerceAtLeast(0))
            .toList()
        if (covering.isNotEmpty()) return covering
        rows.asSequence()
            .filter {
                it !== primary && it.role != SPICY_ROW_ROLE_INTERLUDE &&
                    it.endMs <= positionMs && joinsConcurrentScene(primary, it)
            }
            .maxByOrNull { it.endMs }
            ?.let { return listOf(it) }
        return rows.asSequence()
            .filter {
                it !== primary && it.role != SPICY_ROW_ROLE_INTERLUDE &&
                    it.startMs > positionMs && it.startMs < primary.endMs &&
                    joinsConcurrentScene(primary, it)
            }
            .minByOrNull { it.startMs }
            ?.let { listOf(it) } ?: emptyList()
    }

    private fun joinsConcurrentScene(first: SpicyBridgeRow, second: SpicyBridgeRow): Boolean {
        val overlap = minOf(first.endMs, second.endMs) - maxOf(first.startMs, second.startMs)
        return overlap > 0L && (first.role == "BACKGROUND" || second.role == "BACKGROUND" ||
            overlap >= MIN_CONCURRENT_OVERLAP_MS)
    }
}
/**
 * Which identity field stops a held document from belonging to the producer state, or null when it
 * still matches. Duration is reported last because it is the field that diverges without any visible
 * song change: a document parsed before the track metadata settled keeps a stale duration and is
 * discarded for the rest of the song.
 */
internal fun spicyBridgeDocumentMismatch(
    document: SpicyBridgeDocument,
    state: SpicyBridgeState
): String? = when {
    document.matches(state) -> null
    document.trackUri != state.trackUri ->
        "track document=${document.trackUri} state=${state.trackUri}"
    else -> "duration document=${document.durationMs} state=${state.durationMs} " +
        "track=${state.trackUri}"
}

/**
 * The producer reports the track length rounded to the whole second (`281000`), while the state
 * carries the measured duration (`280757`). Observed documents diverged by 54-486 ms, so an exact
 * comparison rejected 50 of 53 of them, and a rejected document is dropped for the rest of the song.
 */
internal const val DOCUMENT_DURATION_TOLERANCE_MS = 1_000L

/**
 * Whether a document's own duration agrees with the accepted state.
 *
 * A document that declares no usable duration (`0`, or a producer revision whose track metadata has
 * not settled) does not disagree: the state's measured duration is what bounds the rows, and the
 * document's identity is its track URI. A real duration still has to be within
 * [DOCUMENT_DURATION_TOLERANCE_MS].
 */
internal fun documentDurationsAgree(documentMs: Long, stateMs: Long): Boolean =
    stateMs > 0L && (documentMs <= 0L || abs(documentMs - stateMs) <= DOCUMENT_DURATION_TOLERANCE_MS)

internal fun isValidSpicyBridgeDocumentTiming(
    document: SpicyBridgeDocument,
    acceptedDurationMs: Long
): Boolean = spicyBridgeDocumentTimingFault(document, acceptedDurationMs) == null

/**
 * Why a document's timing cannot be trusted against the accepted state, or null when it can.
 *
 * The reason is reported rather than folded into a boolean because a rejected document is dropped
 * for the rest of the song: nothing re-requests it, so the difference between "the producer sent a
 * duration the state does not agree with" and "one row runs past the end of the track" is the whole
 * diagnosis when keepalive silently falls back to the song-change lease.
 *
 * A sub-second duration disagreement is rounding, not a fault, so the duration is compared within
 * [DOCUMENT_DURATION_TOLERANCE_MS] and the rows are bounded by the larger of the two durations. A
 * document that declares no usable duration is bounded by the state's measured duration instead,
 * because the producer publishes a document before its own track metadata settles. A different
 * track, a larger duration disagreement, or a row past both durations still discards the document.
 */
internal fun spicyBridgeDocumentTimingFault(
    document: SpicyBridgeDocument,
    acceptedDurationMs: Long
): String? {
    if (acceptedDurationMs <= 0L) return "state-duration=$acceptedDurationMs"
    if (!documentDurationsAgree(document.durationMs, acceptedDurationMs)) {
        return "duration document=${document.durationMs} state=$acceptedDurationMs"
    }
    val limitMs = maxOf(document.durationMs, acceptedDurationMs)
    document.rows.forEachIndexed { index, row ->
        if (row.startMs < 0L || row.endMs !in row.startMs..limitMs) {
            return "row[$index] start=${row.startMs} end=${row.endMs} duration=$limitMs"
        }
        if (row.fillEndMs !in row.startMs..limitMs) {
            return "row[$index] fillEnd=${row.fillEndMs} duration=$limitMs"
        }
        row.words.forEachIndexed { wordIndex, word ->
            if (word.startMs < 0L || word.endMs !in word.startMs..limitMs) {
                return "row[$index].word[$wordIndex] start=${word.startMs} end=${word.endMs} " +
                    "duration=$limitMs"
            }
        }
    }
    return null
}

/**
 * Why a parsed document cannot become the held document, or null when it can.
 *
 * The document can arrive before any state has been accepted: the service accepts state
 * synchronously and parses a document on a worker, so the two are only loosely ordered, and a state
 * whose track metadata is still settling (a zero duration) is rejected as invalid while the lyrics
 * document already carries a real duration. A document dropped here is never re-sent by the
 * producer — a re-publish only happens when the document itself changes — so the rest of the song
 * projects untimed and keepalive falls back to the song-change lease.
 *
 * With no state there is nothing to compare the document against, so it is checked only against its
 * own declared duration. That does not leak content: the projection refuses to use a document that
 * does not match the playing state — [SpicyBridgeDocument.matches] decides on track URI and
 * duration, and the projection clears anything mismatched — so an unvalidated commit is only
 * useful once the matching state arrives, and is discarded otherwise.
 */
internal fun spicyBridgeDocumentCommitFault(
    document: SpicyBridgeDocument,
    state: SpicyBridgeState?
): String? {
    if (state == null) {
        if (document.durationMs <= 0L) return "no-state document-duration=${document.durationMs}"
        return spicyBridgeDocumentTimingFault(document, document.durationMs)
    }
    if (document.producerId != state.producerId ||
        document.generation != state.generation ||
        document.trackUri != state.trackUri
    ) {
        return "state-mismatch document=${document.generation}:${document.trackUri} " +
            "state=${state.generation}:${state.trackUri}"
    }
    return spicyBridgeDocumentTimingFault(document, state.durationMs)
}

internal data class SpicyBridgeDocumentMetadata(
    val documentVersion: Int,
    val producerId: String,
    val generation: Int,
    val trackUri: String,
    val compressedBytes: Int
) {
    val sessionIdentity = SpicyDocumentSessionIdentity(producerId, generation, trackUri)

    companion object {
        fun from(bundle: Bundle): SpicyBridgeDocumentMetadata? {
            val metadata = SpicyBridgeDocumentMetadata(
                documentVersion = bundle.getInt("documentVersion", -1),
                producerId = bundle.getString("producerId").orEmpty(),
                generation = bundle.getInt("generation", -1),
                trackUri = bundle.getString("trackUri").orEmpty(),
                compressedBytes = bundle.getInt("compressedBytes", -1)
            )
            return metadata.takeIf(::isValidSpicyBridgeDocumentMetadata)
        }
    }
}

internal fun isValidSpicyBridgeDocumentMetadata(metadata: SpicyBridgeDocumentMetadata): Boolean =
    metadata.documentVersion in 1..2 &&
        metadata.producerId.isNotBlank() && metadata.producerId.length <= 64 &&
        metadata.generation >= 0 &&
        metadata.trackUri.startsWith("spotify:track:") && metadata.trackUri.length <= 512 &&
        metadata.compressedBytes in 1..MAX_DOCUMENT_COMPRESSED_BYTES

internal data class SpicyDocumentSessionIdentity(
    val producerId: String,
    val generation: Int,
    val trackUri: String
)

internal class SpicyDocumentCommitOrder {
    private data class ClearFence(val clearedGeneration: Long, val clearRevision: Long)

    private var session: SpicyDocumentSessionIdentity? = null
    private var revision = -1L
    private var arrival = 0L
    private val clearFences = HashMap<String, ArrayList<ClearFence>>()

    /**
     * The arrival revision for the next document.
     *
     * It belongs to the commit order rather than to the service because the service is destroyed
     * and recreated whenever the producer reconnects — turning the bridge off and on does it — while
     * this order survives in the process. A counter scoped to the service restarted at 1 against an
     * already committed revision of 7 for the same session, so the replayed document was rejected as
     * stale and the song ran untimed for the rest of the track.
     */
    @Synchronized
    fun nextArrivalRevision(): Long = ++arrival

    /**
     * Records a synchronous `clearState` fence so an older document still parsing on the worker
     * executor cannot commit after the clear already ran, while a fresh document arriving after
     * the clear (even at the same generation) receives a higher revision and still commits.
     */
    @Synchronized
    fun recordClear(producerId: String, generation: Long) {
        if (producerId.isBlank() || generation < 0L) return
        val fence = ++arrival
        val fences = clearFences.getOrPut(producerId) { ArrayList() }
        fences.removeAll { it.clearedGeneration <= generation }
        fences.add(ClearFence(generation, fence))
        if (fences.size > MAX_CLEAR_FENCES_PER_PRODUCER) {
            fences.removeAt(0)
        }
    }

    @Synchronized
    fun accept(identity: SpicyDocumentSessionIdentity, nextRevision: Long): Boolean {
        if (nextRevision < 0L) return false
        val fences = clearFences[identity.producerId]
        if (fences != null && fences.any {
                nextRevision <= it.clearRevision && identity.generation <= it.clearedGeneration
            }
        ) return false
        if (identity == session && nextRevision <= revision) return false
        session = identity
        revision = nextRevision
        return true
    }

    companion object {
        private const val MAX_CLEAR_FENCES_PER_PRODUCER = 32
    }
}

private const val MAX_DOCUMENT_COMPRESSED_BYTES = 1024 * 1024
private const val MAX_DOCUMENT_UNCOMPRESSED_BYTES = 4 * 1024 * 1024

internal fun readBoundedSpicyDocumentGzip(
    input: InputStream,
    expectedCompressedBytes: Int
): ByteArray {
    if (expectedCompressedBytes !in 1..MAX_DOCUMENT_COMPRESSED_BYTES) {
        throw IOException("invalid compressed document size")
    }
    val exactInput = ExactLengthInputStream(input, expectedCompressedBytes)
    val output = ByteArrayOutputStream()
    GZIPInputStream(exactInput).use { gzip ->
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = gzip.read(buffer)
            if (read < 0) break
            if (output.size() + read > MAX_DOCUMENT_UNCOMPRESSED_BYTES) {
                throw IOException("document exceeds limit")
            }
            output.write(buffer, 0, read)
        }
    }
    if (exactInput.bytesRead != expectedCompressedBytes) {
        throw IOException("compressed document size mismatch")
    }
    return output.toByteArray()
}

private class ExactLengthInputStream(
    private val input: InputStream,
    private val expectedBytes: Int
) : InputStream() {
    var bytesRead: Int = 0
        private set

    override fun read(): Int {
        if (bytesRead >= expectedBytes) return -1
        val value = input.read()
        if (value >= 0) bytesRead++
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (bytesRead >= expectedBytes) return -1
        val remaining = expectedBytes - bytesRead
        val read = input.read(buffer, offset, minOf(length, remaining))
        if (read > 0) bytesRead += read
        return read
    }

    override fun close() {
        input.close()
    }
}

object SpicyBridgeDocumentStore {
    private const val DOCUMENT_VERSION = 2
    private const val MIN_DOCUMENT_VERSION = 1
    private const val MAX_COMPRESSED_BYTES = MAX_DOCUMENT_COMPRESSED_BYTES
    private const val MAX_ROWS = 5_000
    private const val MAX_WORDS = 20_000
    private const val MAX_RUBY = 20_000
    private const val MAX_LAYOUT_GROUPS = 20_000
    private const val MAX_TEXT = 8_192

    private val mutableState = MutableStateFlow<SpicyBridgeDocument?>(null)
    val state = mutableState.asStateFlow()
    private val commitOrder = SpicyDocumentCommitOrder()

    /**
     * The arrival revision for the next document, shared by every service instance in this process.
     * The service asks for it on the binder thread so that arrival order survives the worker queue.
     */
    internal fun nextArrivalRevision(): Long = commitOrder.nextArrivalRevision()


    /** Null when the document was committed; otherwise why it was dropped. */
    internal fun accept(
        metadata: SpicyBridgeDocumentMetadata,
        descriptor: ParcelFileDescriptor,
        arrivalRevision: Long
    ): String? {
        descriptor.use { fd ->
            if (metadata.documentVersion !in MIN_DOCUMENT_VERSION..DOCUMENT_VERSION ||
                metadata.compressedBytes !in 1..MAX_COMPRESSED_BYTES
            ) return "metadata version=${metadata.documentVersion} bytes=${metadata.compressedBytes}"
            val producerId = metadata.producerId
            val generation = metadata.generation
            val trackUri = metadata.trackUri

            val bridgeState = SpicyBridgeStore.state.value
            if (bridgeState != null && (
                    bridgeState.producerId != producerId ||
                        bridgeState.generation != generation ||
                        bridgeState.trackUri != trackUri
                    )
            ) {
                return "state-mismatch document=$generation:$trackUri " +
                    "state=${bridgeState.generation}:${bridgeState.trackUri}"
            }

            val bytes = readBoundedSpicyDocumentGzip(
                ParcelFileDescriptor.AutoCloseInputStream(fd),
                metadata.compressedBytes
            )
            val (document, parseFault) = parseJsonDocument(
                bytes.toString(Charsets.UTF_8),
                metadata
            )
            if (parseFault != null || document == null) return parseFault ?: "parse-failed"
            return commit(metadata, arrivalRevision, document)
        }
    }

    internal fun parseJsonDocument(
        rawJson: String,
        metadata: SpicyBridgeDocumentMetadata
    ): Pair<SpicyBridgeDocument?, String?> {
        val producerId = metadata.producerId
        val generation = metadata.generation
        val trackUri = metadata.trackUri
        val root = Json.parseToJsonElement(rawJson).jsonObject
        val documentVersion = root.requiredInt("version")
        if (documentVersion != metadata.documentVersion ||
            root.requiredString("producerId") != producerId ||
            root.requiredInt("generation") != generation ||
            root.requiredString("trackUri") != trackUri
        ) return null to "payload-identity-mismatch"

        val rowsJson = root["rows"]?.jsonArray ?: return null to "malformed rows-missing"
        if (rowsJson.size > MAX_ROWS) return null to "oversized rows=${rowsJson.size}"
        var wordCount = 0
        var rubyCount = 0
        var layoutGroupCount = 0
        val rows = rowsJson.map { element ->
            val row = element.jsonObject
            val wordsJson = row["words"]?.jsonArray ?: JsonArray(emptyList())
            wordCount += wordsJson.size
            if (wordCount > MAX_WORDS) return null to "oversized words=$wordCount"
            val startMs = row.requiredLong("startMs")
            val endMs = row.requiredLong("endMs")
            val fillEndMs = row.requiredLong("fillEndMs")
            if (startMs < 0L || endMs < startMs || fillEndMs < startMs) {
                return null to "malformed row start=$startMs end=$endMs fillEnd=$fillEndMs"
            }
            val rowText = row.boundedString("text")
            SpicyBridgeRow(
                role = row.requiredString("role").also {
                    if (it !in setOf("LEAD", "BACKGROUND", "INTERLUDE")) {
                        return null to "malformed role=$it"
                    }
                },
                startMs = startMs,
                endMs = endMs,
                fillEndMs = fillEndMs,
                alignedRight = row.requiredBoolean("alignedRight"),
                text = rowText,
                romanized = row.boundedString("romanized"),
                translated = row.boundedString("translated"),
                words = wordsJson.map { wordElement ->
                    val word = wordElement.jsonObject
                    val wordStart = word.requiredLong("startMs")
                    val wordEnd = word.requiredLong("endMs")
                    if (wordStart < 0L || wordEnd < wordStart) {
                        return null to "malformed word start=$wordStart end=$wordEnd"
                    }
                    val sourceRange = normalizeSpicySourceRange(
                        rowText.length,
                        word.optionalInt("sourceStart", -1),
                        word.optionalInt("sourceEnd", -1)
                    )
                    SpicyBridgeWord(
                        word.boundedString("text"),
                        word.boundedString("romanized"),
                        wordStart,
                        wordEnd,
                        normalizeSpicyBoundaryAfter(
                            documentVersion,
                            word["boundaryAfter"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull(),
                            word["partOfWord"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
                        ) ?: return null to "malformed word-boundary",
                        sourceRange.first,
                        sourceRange.second
                    )
                },
                ruby = (row["furigana"]?.jsonArray ?: JsonArray(emptyList())).map { rubyElement ->
                    rubyCount++
                    if (rubyCount > MAX_RUBY) return null to "oversized furigana=$rubyCount"
                    val ruby = rubyElement.jsonObject
                    val start = ruby.requiredInt("start")
                    val end = ruby.requiredInt("end")
                    if (start < 0 || end < start || end > rowText.length) {
                        return null to "malformed furigana $start..$end"
                    }
                    SpicyBridgeRuby(start, end, ruby.boundedString("reading"))
                },
                layoutGroups = (row["layoutGroups"]?.jsonArray ?: JsonArray(emptyList())).map { groupElement ->
                    layoutGroupCount++
                    if (layoutGroupCount > MAX_LAYOUT_GROUPS) {
                        return null to "oversized layoutGroups=$layoutGroupCount"
                    }
                    val group = groupElement.jsonObject
                    val start = group.requiredInt("start")
                    val end = group.requiredInt("end")
                    if (start < 0 || end <= start || end > rowText.length) {
                        return null to "malformed layoutGroup $start..$end"
                    }
                    val confidence = group.requiredDouble("confidence")
                    if (!confidence.isFinite()) {
                        return null to "malformed layoutGroup confidence"
                    }
                    SpicyBridgeLayoutGroup(
                        start,
                        end,
                        group.boundedString("kind"),
                        group.requiredBoolean("keepTogether"),
                        confidence.coerceIn(0.0, 1.0)
                    )
                }
            )
        }

        val document = SpicyBridgeDocument(
            producerId,
            generation,
            trackUri,
            root.boundedString("provider"),
            root.boundedString("language"),
            root.boundedString("type"),
            root.requiredLong("durationMs"),
            root.requiredInt("processingVersion"),
            rows,
            decodeSpicyResponseCredit(root)
        )
        return document to null
    }

    @Synchronized
    private fun commit(
        metadata: SpicyBridgeDocumentMetadata,
        arrivalRevision: Long,
        document: SpicyBridgeDocument
    ): String? {
        spicyBridgeDocumentCommitFault(document, SpicyBridgeStore.state.value)?.let {
            return "commit-$it"
        }
        if (!commitOrder.accept(metadata.sessionIdentity, arrivalRevision)) {
            return "commit-order revision=$arrivalRevision"
        }
        mutableState.value = document
        return null
    }

    @Synchronized
    fun clear(producerId: String, generation: Long) {
        commitOrder.recordClear(producerId, generation)
        mutableState.value?.let {
            if (it.producerId == producerId && generation >= it.generation) mutableState.value = null
        }
    }

    @Synchronized
    fun clear() {
        mutableState.value = null
    }

    private fun JsonObject.requiredString(key: String): String =
        get(key)?.jsonPrimitive?.contentOrNull ?: error("missing $key")
    private fun JsonObject.boundedString(key: String): String =
        requiredString(key).also { if (it.length > MAX_TEXT) error("oversized $key") }
    private fun JsonObject.requiredLong(key: String): Long =
        get(key)?.jsonPrimitive?.long ?: error("missing $key")
    private fun JsonObject.requiredInt(key: String): Int =
        get(key)?.jsonPrimitive?.int ?: error("missing $key")
    private fun JsonObject.optionalInt(key: String, fallback: Int): Int =
        get(key)?.jsonPrimitive?.int ?: fallback
    private fun JsonObject.requiredBoolean(key: String): Boolean =
        get(key)?.jsonPrimitive?.boolean ?: error("missing $key")
    private fun JsonObject.requiredDouble(key: String): Double =
        get(key)?.jsonPrimitive?.double ?: error("missing $key")
}

/** Optional display text; older documents carry no credit block. */
internal fun decodeSpicyResponseCredit(root: JsonObject): String =
    root["responseCredit"]?.jsonPrimitive?.contentOrNull.orEmpty().also {
        require(it.length <= 8_192) { "oversized responseCredit" }
    }
