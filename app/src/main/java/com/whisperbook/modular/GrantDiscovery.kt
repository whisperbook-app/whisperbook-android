package com.whisperbook.modular

import java.io.File
import java.util.LinkedHashMap
import org.json.JSONObject

/** Union traversal of immutable artifact dependencies. No accepted authority state is cached. */
internal class GrantDiscovery(
    private val resolve: (JSONObject) -> File,
    private val maxEntries: Int = MAX_CACHED_ENTRIES,
    private val maxChildren: Int = MAX_CACHED_CHILDREN,
) {
    private data class Reference(
        val sha256: String,
        val byteLength: Long,
        val mediaType: String,
        val schemaId: String,
        val schemaVersion: Long,
    ) {
        fun json(): JSONObject =
            JSONObject()
                .put("sha256", sha256)
                .put("byte_length", byteLength)
                .put("media_type", mediaType)
                .put("schema_id", schemaId)
                .put("schema_version", schemaVersion)

        companion object {
            fun from(value: JSONObject): Reference {
                require(value.length() == 5 && FIELDS.all { value.has(it) }) {
                    "Artifact reference has an incompatible shape"
                }
                fun text(field: String): String {
                    val result = value.get(field)
                    require(result is String && result.isNotEmpty()) {
                        "Artifact reference $field must be a nonempty string"
                    }
                    return result
                }
                fun integer(field: String, minimum: Long): Long {
                    val result = value.get(field)
                    require(result is Number) { "Artifact reference $field must be an integer" }
                    val number = result.toLong()
                    require(
                        number in minimum..MAX_SAFE_INTEGER &&
                            result.toDouble() == number.toDouble()
                    ) {
                        "Artifact reference $field must be an exact safe integer"
                    }
                    return number
                }
                return Reference(
                    text("sha256"),
                    integer("byte_length", 0),
                    text("media_type"),
                    text("schema_id"),
                    integer("schema_version", 1),
                )
            }
        }
    }

    // Full reference tuples and child lists are immutable and never exposed to callers.
    private val adjacency = LinkedHashMap<Reference, List<Reference>>(16, 0.75f, true)
    private var cachedChildren = 0

    /**
     * Every unique full reference is resolved once per call, including on an adjacency hit.
     *
     * [unheld] is per call, so the adjacency cache is shared but no book's reach widens another's:
     * whether the phone does not hold a reference's file and is not meant to (a model file of the
     * book's pinned profile, absent from the store). Only asked of non-JSON references; one for
     * which it is true is granted on its pin without resolving. A present file is never unheld.
     */
    @Synchronized
    fun discover(
        roots: List<JSONObject>,
        unheld: (JSONObject) -> Boolean = { false },
    ): List<JSONObject> {
        val visited = linkedSetOf<Reference>()
        fun visit(reference: Reference) {
            if (!visited.add(reference)) return
            if (reference.mediaType != "application/json" && unheld(reference.json())) return
            val file = resolve(reference.json())
            if (reference.mediaType != "application/json") return
            val cached = adjacency[reference]
            if (cached != null) {
                cached.forEach { visit(it) }
                return
            }
            val children = linkedSetOf<Reference>()
            var cacheable = true
            ArtifactReferences.forEach(file.bufferedReader()) { child ->
                val next = Reference.from(child)
                // Deduplicate before charging the cache budget: 129k occurrences of the
                // same 36 refs occupy only 36 immutable child keys.
                if (cacheable && children.add(next) && children.size > maxChildren) {
                    cacheable = false
                    children.clear()
                }
                visit(next)
            }
            if (cacheable) cache(reference, children.toList())
        }
        return try {
            roots.forEach { visit(Reference.from(it)) }
            visited.map { it.json() }
        } catch (failure: Throwable) {
            clear()
            throw failure
        }
    }

    /** Dropping adjacency never weakens the next call's file verification. */
    @Synchronized
    fun clear() {
        adjacency.clear()
        cachedChildren = 0
    }

    /** Bounded metadata accounting for diagnostics and regression checks. */
    @Synchronized fun cacheUsage(): Pair<Int, Int> = adjacency.size to cachedChildren

    private fun cache(reference: Reference, children: List<Reference>) {
        adjacency.remove(reference)?.let { cachedChildren -= it.size }
        while (
            adjacency.isNotEmpty() &&
                (adjacency.size >= maxEntries ||
                    cachedChildren + children.size > maxChildren)
        ) {
            val iterator = adjacency.entries.iterator()
            cachedChildren -= iterator.next().value.size
            iterator.remove()
        }
        adjacency[reference] = children
        cachedChildren += children.size
    }

    private companion object {
        val FIELDS = setOf("sha256", "byte_length", "media_type", "schema_id", "schema_version")
        const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
        // A 201-chapter book's closure is about 400 files and 800 child references; at 256
        // entries every call evicted and re-scanned most of it (2.3 s a call on a phone).
        const val MAX_CACHED_ENTRIES = 4096
        const val MAX_CACHED_CHILDREN = 16_384
    }
}
