package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.Reader
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/** Immutable authored JSON files only: these tests do not load any native module or book state. */
@RunWith(AndroidJUnit4::class)
class GrantDiscoveryAcceptanceTest {
    private val directory =
        File(
                ApplicationProvider.getApplicationContext<Context>().cacheDir,
                "grant-discovery-${UUID.randomUUID()}",
            )
            .apply { check(mkdirs()) }

    @After
    fun removeAuthoredFiles() {
        check(directory.deleteRecursively())
    }

    @Test
    fun multiRootDiamondResolvesEveryFullReferenceOnceAndPreservesLegacyDfsOrder() {
        val fixture = Fixture(directory)
        val d = fixture.node("d")
        val b = fixture.node("b", d)
        val c = fixture.node("c", d)
        val a = fixture.node("a", b, c)
        val roots = listOf(a, b, c, d)
        val discovery = GrantDiscovery(fixture::resolve)
        val actual = discovery.discover(roots)
        assertEquals(listOf(a, b, d, c).map(::key), actual.map(::key))
        assertEquals(legacyClosure(fixture, roots).map(::key), actual.map(::key))
        assertEquals(4, fixture.resolutions.size)
        assertTrue(fixture.resolutions.values.all { it == 1 })
        fixture.resolutions.clear()
        assertEquals(actual.map(::key), discovery.discover(roots).map(::key))
        assertEquals(
            "A warm adjacency cache still verifies every reached file",
            4,
            fixture.resolutions.size,
        )
        assertTrue(fixture.resolutions.values.all { it == 1 })
    }

    @Test
    fun fullTupleAliasesRemainDistinctAndAnInvalidSameShaLengthIsNotDropped() {
        val fixture = Fixture(directory)
        val root = fixture.node("root")
        val schemaAlias = JSONObject(root.toString()).put("schema_id", "whisperbook.another_schema")
        val versionAlias = JSONObject(root.toString()).put("schema_version", 2)
        val mediaAlias = JSONObject(root.toString()).put("media_type", "application/octet-stream")
        val discovery = GrantDiscovery(fixture::resolve)
        val aliases = listOf(root, schemaAlias, versionAlias, mediaAlias)
        assertEquals(aliases.map(::key), discovery.discover(aliases).map(::key))
        assertEquals(4, fixture.resolutions.size)
        assertTrue(fixture.resolutions.values.all { it == 1 })
        fixture.resolutions.clear()
        val wrongLength =
            JSONObject(root.toString()).put("byte_length", root.getLong("byte_length") + 1)
        assertTrue(runCatching { discovery.discover(listOf(root, wrongLength)) }.isFailure)
        assertEquals(1, fixture.resolutions[key(root)])
        assertEquals(
            "The mismatched full reference must reach verification",
            1,
            fixture.resolutions[key(wrongLength)],
        )
        assertEquals(0 to 0, discovery.cacheUsage())
    }

    @Test
    fun cachedChildrenAreReverifiedOnEveryCallAndTamperingClearsAdjacency() {
        val fixture = Fixture(directory)
        val child = fixture.node("child")
        val root = fixture.node("root", child)
        val discovery = GrantDiscovery(fixture::resolve)
        discovery.discover(listOf(root))
        assertTrue(discovery.cacheUsage().first > 0)
        val file = fixture.file(child)
        val original = file.readBytes()
        file.writeBytes(ByteArray(original.size) { 'x'.code.toByte() })
        fixture.resolutions.clear()
        assertTrue(runCatching { discovery.discover(listOf(root)) }.isFailure)
        assertEquals(1, fixture.resolutions[key(root)])
        assertEquals(1, fixture.resolutions[key(child)])
        assertEquals(0 to 0, discovery.cacheUsage())
        file.writeBytes(original)
        fixture.resolutions.clear()
        assertEquals(listOf(root, child).map(::key), discovery.discover(listOf(root)).map(::key))
        assertTrue(fixture.resolutions.values.all { it == 1 })
    }

    @Test
    fun callerMutationCannotPoisonCachedFullReferencesAndClearDropsAllAdjacency() {
        val fixture = Fixture(directory)
        val child = fixture.node("child")
        val root = fixture.node("root", child)
        val expected = listOf(root, child).map(::key)
        val discovery = GrantDiscovery(fixture::resolve)
        val first = discovery.discover(listOf(root))
        first[0].put("media_type", "mutated").put("schema_version", 100)
        first[1].put("sha256", "0".repeat(64)).put("byte_length", 0)
        assertEquals(expected, discovery.discover(listOf(root)).map(::key))
        val originalRoot = JSONObject(root.toString())
        root.put("byte_length", root.getLong("byte_length") + 1)
        assertTrue(runCatching { discovery.discover(listOf(root)) }.isFailure)
        assertEquals(0 to 0, discovery.cacheUsage())
        assertEquals(expected, discovery.discover(listOf(originalRoot)).map(::key))
        discovery.clear()
        assertEquals(0 to 0, discovery.cacheUsage())
        fixture.resolutions.clear()
        assertEquals(expected, discovery.discover(listOf(originalRoot)).map(::key))
        assertTrue(fixture.resolutions.values.all { it == 1 })
    }

    @Test
    fun malformedCompleteReferenceAbortsAndClearsPreviouslyVerifiedAdjacency() {
        val fixture = Fixture(directory)
        val child = fixture.node("child")
        val root = fixture.node("root", child)
        val discovery = GrantDiscovery(fixture::resolve)
        discovery.discover(listOf(root))
        val malformed = JSONObject(child.toString()).put("extra", true)
        val invalid = fixture.node("invalid", malformed)
        assertTrue(runCatching { discovery.discover(listOf(invalid)) }.isFailure)
        assertEquals(0 to 0, discovery.cacheUsage())
        assertEquals(listOf(root, child).map(::key), discovery.discover(listOf(root)).map(::key))
    }

    @Test
    fun visitorStreamsFirstNestedReferenceBeforeReadingThe129000RowSuffix() {
        val fixture = Fixture(directory)
        val reference = fixture.node("leaf")
        var generated = 0
        val input =
            ChunkReader(
                sequence {
                        yield("""{"rows":[""")
                        repeat(129_000) { index ->
                            if (index > 0) yield(",")
                            generated++
                            yield("""{"evidence":[{"mentions":$reference}]}""")
                        }
                        yield("]}")
                    }
                    .iterator()
            )
        var received = 0
        val stopped =
            runCatching {
                    ArtifactReferences.forEach(input) {
                        assertEquals(key(reference), key(it))
                        received++
                        throw StopScanning()
                    }
                }
                .exceptionOrNull()
        assertTrue(stopped is StopScanning)
        assertEquals(1, received)
        assertTrue(
            "Parent arrays must not collect the full reference suffix before emitting",
            generated <= 2,
        )
        assertTrue(input.closed)
        val second = fixture.node("second")
        val reservedContainers =
            JSONObject()
                .put("items", JSONArray().put(reference))
                .put("media_type", JSONObject().put("asset", second))
        val emitted = mutableListOf<JSONObject>()
        ArtifactReferences.forEach(reservedContainers.toString().reader()) { emitted.add(it) }
        assertEquals(listOf(reference, second).map(::key), emitted.map(::key))
        assertEquals(
            emitted.map(::key),
            ArtifactReferences.scan(reservedContainers.toString().reader()).map(::key),
        )
        val malformedContainer =
            JSONObject(reference.toString()).put("media_type", JSONObject().put("asset", second))
        assertTrue(
            runCatching { ArtifactReferences.forEach(malformedContainer.toString().reader()) {} }
                .isFailure
        )
    }

    @Test
    fun actual129000RowProposalCachesOnlyIts36UniqueImmediateReferences() {
        val fixture = Fixture(directory)
        val mentions = (0 until 36).map { fixture.node("mentions-$it") }
        val source = File(directory, "proposal-input.json")
        source.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(
                """{"schema_id":"whisperbook.cast_candidates","schema_version":1,"mention_sets":${JSONArray(mentions)},"candidates":["""
            )
            repeat(129_000) { index ->
                if (index > 0) writer.write(",")
                writer.write(
                    """{"candidate_id":"candidate-$index","labels":[],"evidence":[{"mention_id":"mention-$index","mentions":${mentions[index % mentions.size]}}]}"""
                )
            }
            writer.write("],\"base_cast\":null}")
        }
        val proposal = fixture.store(source, "whisperbook.cast_candidates")
        val discovery = GrantDiscovery(fixture::resolve)
        val grants = discovery.discover(listOf(proposal) + mentions)
        assertEquals((listOf(proposal) + mentions).map(::key), grants.map(::key))
        assertEquals(37, grants.size)
        assertTrue(fixture.resolutions.values.all { it == 1 })
        assertEquals(
            "Repeated evidence refs consume unique adjacency slots only",
            36,
            discovery.cacheUsage().second,
        )
        assertTrue(discovery.cacheUsage().first <= 256)
        fixture.resolutions.clear()
        assertEquals(grants.map(::key), discovery.discover(listOf(proposal)).map(::key))
        assertEquals(37, fixture.resolutions.size)
        assertTrue(fixture.resolutions.values.all { it == 1 })
    }

    @Test
    fun aLongBooksClosureStaysCachedBetweenCalls() {
        // A 201-chapter book's candidates reach 201 mention sets, 201 segmentations and the
        // book: about 400 JSON files, each scanned again on every call once they no longer fit.
        val fixture = Fixture(directory)
        val book = fixture.node("book")
        val segmentations = (0 until 201).map { fixture.node("segmentation-$it", book) }
        val mentions = segmentations.mapIndexed { i, s -> fixture.node("mentions-$i", book, s) }
        val candidates = fixture.node("candidates", *mentions.toTypedArray())
        val discovery = GrantDiscovery(fixture::resolve)
        val first = discovery.discover(listOf(candidates)).map(::key)
        assertEquals(404, first.size)
        assertEquals(404, discovery.cacheUsage().first)
        fixture.resolutions.clear()
        assertEquals(first, discovery.discover(listOf(candidates)).map(::key))
        assertTrue(fixture.resolutions.values.all { it == 1 })
    }

    @Test
    fun boundedAdjacencyEvictionPreservesTheCompleteUnion() {
        val fixture = Fixture(directory)
        val children = (0 until 300).map { fixture.node("child-$it") }
        val root = fixture.node("root", *children.toTypedArray())
        val discovery = GrantDiscovery(fixture::resolve, maxEntries = 256, maxChildren = 4096)
        val expected = (listOf(root) + children).map(::key)
        assertEquals(expected, discovery.discover(listOf(root)).map(::key))
        assertTrue(discovery.cacheUsage().first <= 256)
        assertTrue(discovery.cacheUsage().second <= 4096)
        fixture.resolutions.clear()
        assertEquals(expected, discovery.discover(listOf(root)).map(::key))
        assertEquals(301, fixture.resolutions.size)
        assertTrue(fixture.resolutions.values.all { it == 1 })
    }

    private fun context() = ApplicationProvider.getApplicationContext<Context>()

    /** A model file of the voice pack's catalog, which the emulator's store must not hold. */
    private fun catalogModel(module: String = "voice"): JSONObject {
        val ref = ModelPacks(context()).refs(module).first()
        val file = File(NativeComposition(context()).store, "objects/${ref.getString("sha256")}")
        assumeFalse("the $module pack's file is installed here", file.exists())
        return ref
    }

    private fun book(vararg remote: String): JSONObject =
        JSONObject().put("language", "en").apply {
            if (remote.isNotEmpty())
                put("route", JSONObject().put("remote", JSONArray(remote.toList())).put("pairing_id", "p"))
        }

    private fun grants(book: JSONObject, ref: JSONObject): List<JSONObject> {
        val host = NativeComposition(context())
        return host.operationGrants(JSONObject().put("model", ref), host.unheldModels(book))
    }

    private fun assertIntegrityFailure(block: () -> Unit) {
        val failure = runCatching(block).exceptionOrNull()
        assertNotNull(failure)
        assertTrue(failure!!.message!!.contains("Artifact integrity check failed"))
    }

    @Test
    fun unheld_catalog_model_is_granted_without_file() {
        val ref = catalogModel()
        assertEquals(listOf(key(ref)), grants(book("voice"), ref).map(::key))
    }

    @Test
    fun unheld_unknown_model_still_fails() {
        val ref =
            JSONObject(catalogModel().toString())
                .put("sha256", "d".repeat(64))
        assertIntegrityFailure { grants(book("voice"), ref) }
    }

    @Test
    fun present_model_file_is_still_verified() {
        val ref = catalogModel()
        val file = File(NativeComposition(context()).store, "objects/${ref.getString("sha256")}")
        file.parentFile!!.mkdirs()
        file.writeBytes(byteArrayOf(1, 2, 3))
        try {
            assertIntegrityFailure { grants(book("voice"), ref) }
        } finally {
            file.delete()
        }
    }

    @Test
    fun aNoRouteBookWithAnAbsentCatalogModelStillFails() {
        val ref = catalogModel()
        assertIntegrityFailure { grants(book(), ref) }
        // A bare call, with no book, grants nothing unheld either.
        assertIntegrityFailure {
            NativeComposition(context()).operationGrants(JSONObject().put("model", ref))
        }
        // A route that runs only Document remotely names no model file.
        assertIntegrityFailure { grants(book("document"), ref) }
    }

    @Test
    fun aRemoteBooksAbsentModelOutsideItsPinnedProfileIsNotGranted() {
        // A catalog file of the Cast ranker pack, in a book whose route runs only Voice.
        val ref = catalogModel("cast-ranker")
        assertIntegrityFailure { grants(book("voice"), ref) }
    }

    @Test
    fun aRemoteCastBookGrantsItsPinnedCastProfilesAbsentModel() {
        val ref = catalogModel("cast-ranker")
        val cast = JSONObject().put("model_assets", JSONArray().put(ref))
        val remote = book("cast").put("cast_profile", cast)
        assertEquals(listOf(key(ref)), grants(remote, ref).map(::key))
    }

    @Test
    fun pinnedProfileNeedsNoInstalledMarker() {
        val packs = ModelPacks(context())
        val module = CastRouting.RANKER
        assertFalse(packs.installed(module))
        val profile = packs.pinnedProfile(module, JSONObject())
        val assets = profile.getJSONArray("model_assets")
        assertEquals(packs.refs(module).map(::key), (0 until assets.length()).map { key(assets.getJSONObject(it)) })
    }

    @Test
    fun anUnheldPredicateSkipsResolutionOfThatReferenceOnly() {
        val fixture = Fixture(directory)
        val model =
            JSONObject()
                .put("sha256", "e".repeat(64))
                .put("byte_length", 10)
                .put("media_type", "application/octet-stream")
                .put("schema_id", "whisperbook.model_asset")
                .put("schema_version", 1)
        val root = fixture.node("root", model)
        val discovery = GrantDiscovery(fixture::resolve)
        val unheld = { ref: JSONObject -> ref.getString("sha256") == "e".repeat(64) }
        assertEquals(listOf(root, model).map(::key), discovery.discover(listOf(root), unheld).map(::key))
        assertNull(fixture.resolutions[key(model)])
        // The predicate is per call: the next call, with none, fails as before on the shared cache.
        assertTrue(runCatching { discovery.discover(listOf(root)) }.isFailure)
    }

    private fun legacyClosure(fixture: Fixture, roots: List<JSONObject>): List<JSONObject> {
        val refs = linkedMapOf<String, JSONObject>()
        fun visitValue(value: Any?) {
            when (value) {
                is JSONObject ->
                    if (
                        listOf("sha256", "byte_length", "media_type", "schema_id").all {
                            value.has(it)
                        }
                    ) {
                        if (
                            refs.putIfAbsent(key(value), value) == null &&
                                value.getString("media_type") == "application/json"
                        )
                            visitValue(JSONObject(fixture.file(value).readText()))
                    } else value.keys().forEach { visitValue(value.get(it)) }
                is JSONArray -> repeat(value.length()) { visitValue(value.get(it)) }
            }
        }
        roots.forEach { visitValue(it) }
        return refs.values.toList()
    }

    private class Fixture(private val directory: File) {
        val resolutions = linkedMapOf<String, Int>()

        fun node(marker: String, vararg children: JSONObject): JSONObject {
            val value =
                JSONObject()
                    .put("schema_id", "whisperbook.fixture")
                    .put("schema_version", 1)
                    .put("marker", marker)
                    .put("children", JSONArray(children.toList()))
            val file = File(directory, "input-${UUID.randomUUID()}.json")
            file.writeText(value.toString())
            return store(file, "whisperbook.fixture")
        }

        fun store(source: File, schemaId: String): JSONObject {
            val sha = digest(source)
            val target = File(directory, sha)
            source.copyTo(target, overwrite = true)
            source.delete()
            return JSONObject()
                .put("sha256", sha)
                .put("byte_length", target.length())
                .put("media_type", "application/json")
                .put("schema_id", schemaId)
                .put("schema_version", 1)
        }

        fun file(ref: JSONObject) = File(directory, ref.getString("sha256"))

        fun resolve(ref: JSONObject): File {
            val identity = key(ref)
            resolutions[identity] = resolutions.getOrDefault(identity, 0) + 1
            val file = file(ref)
            check(
                file.length() == ref.getLong("byte_length") &&
                    digest(file) == ref.getString("sha256")
            ) {
                "Artifact integrity check failed"
            }
            return file
        }
    }

    private class StopScanning : RuntimeException()

    private class ChunkReader(private val chunks: Iterator<String>) : Reader() {
        private var chunk = ""
        private var position = 0
        var closed = false
            private set

        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            check(!closed)
            if (length == 0) return 0
            while (position == chunk.length) {
                if (!chunks.hasNext()) return -1
                chunk = chunks.next()
                position = 0
            }
            val count = minOf(length, chunk.length - position)
            chunk.toCharArray(buffer, offset, position, position + count)
            position += count
            return count
        }

        override fun close() {
            closed = true
        }
    }

    private companion object {
        fun key(ref: JSONObject): String =
            listOf("sha256", "byte_length", "media_type", "schema_id", "schema_version")
                .joinToString("\u0000") { ref.get(it).toString() }

        fun digest(file: File): String {
            val hash = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    hash.update(buffer, 0, read)
                }
            }
            return hash.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
