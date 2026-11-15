package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class VoiceReadingPolicyTest {
    private fun entry(id: String, version: String, normalization: String?) =
        mapOf(
            "profile_id" to id,
            "adapter_version" to version,
            "settings" to
                (normalization?.let { mapOf("text_normalization" to it) }
                    ?: emptyMap<String, Any>()),
        )

    private fun doc(vararg operations: List<Any?>) =
        mapOf("operations" to operations.map { mapOf("profiles" to it) })

    private fun decide(
        capabilities: Any?,
        id: String = "supertonic3-v1",
        version: String = "1.1.0",
    ) = VoiceReadingPolicy.textNormalization(capabilities, id, version)

    @Test
    fun v2AdvertisedForThatProfileIsUsed() {
        val d =
            doc(
                listOf(
                    entry("supertonic3-v1", "1.1.0", "enfr-reading-v1"),
                    entry("supertonic3-v1", "1.1.0", "enfr-reading-v2"),
                ),
                listOf(entry("supertonic3-v1", "1.1.0", "enfr-reading-v2")),
            )
        assertEquals("enfr-reading-v2", decide(d))
    }

    @Test
    fun v2AdvertisedOnlyForAnotherProfileStaysV1() {
        val d =
            doc(
                listOf(
                    entry("supertonic3-v1", "1.1.0", "enfr-reading-v1"),
                    entry("piper-fr-v1", "1.1.0", "enfr-reading-v2"),
                )
            )
        assertEquals("enfr-reading-v1", decide(d))
        assertEquals("enfr-reading-v2", decide(d, "piper-fr-v1"))
    }

    @Test
    fun onlyV1StaysV1() {
        val d = doc(listOf(entry("supertonic3-v1", "1.1.0", "enfr-reading-v1")))
        assertEquals("enfr-reading-v1", decide(d))
    }

    @Test
    fun missingCapabilityDocumentStaysV1() {
        assertEquals("enfr-reading-v1", decide(null))
    }

    @Test
    fun malformedDocumentsStayV1() {
        assertEquals("enfr-reading-v1", decide("nope"))
        assertEquals("enfr-reading-v1", decide(mapOf("operations" to "x")))
        assertEquals("enfr-reading-v1", decide(mapOf("operations" to listOf("x"))))
        assertEquals(
            "enfr-reading-v1",
            decide(mapOf("operations" to listOf(mapOf("profiles" to 3)))),
        )
        assertEquals("enfr-reading-v1", decide(doc(listOf("x", null, mapOf("profile_id" to 1)))))
        assertEquals("enfr-reading-v1", decide(doc(emptyList())))
    }

    @Test
    fun adapterVersionMismatchStaysV1() {
        val d = doc(listOf(entry("supertonic3-v1", "1.0.0", "enfr-reading-v2")))
        assertEquals("enfr-reading-v1", decide(d))
    }

    @Test
    fun anOperationListingTheProfileWithoutV2VetoesV2() {
        val d =
            doc(
                listOf(entry("supertonic3-v1", "1.1.0", "enfr-reading-v2")),
                listOf(entry("supertonic3-v1", "1.1.0", "enfr-reading-v1")),
            )
        assertEquals("enfr-reading-v1", decide(d))
    }

    @Test
    fun existingBookNeverGetsANewProfileOrACapabilityLookup() {
        var asked = 0
        assertNull(VoiceReadingPolicy.profileToOpen(mapOf("snapshot" to 1)) { asked++ })
        assertEquals(0, asked)
        assertEquals(
            "fresh",
            VoiceReadingPolicy.profileToOpen(null) {
                asked++
                "fresh"
            },
        )
        assertEquals(1, asked)
    }
}
