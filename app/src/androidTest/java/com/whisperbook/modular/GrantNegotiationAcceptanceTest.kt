package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GrantNegotiationAcceptanceTest {
    private val feature = "grants.dereferenced.v1"
    private fun profile(version: String = "1.0.0", supported: Boolean = true) = JSONObject()
        .put("profile_id", "default").put("adapter_id", "whisperbook-conductor").put("adapter_version", version)
        .put("features", JSONArray(if (supported) listOf(feature) else emptyList<String>()))
    private fun operation(id: String = "conductor.plan_window", supported: Boolean = true,
                          selected: JSONObject = profile(), version: Int = 1) = JSONObject()
        .put("operation_id", id).put("operation_versions", JSONArray().put(version))
        .put("features", JSONArray(if (supported) listOf(feature) else emptyList<String>()))
        .put("profiles", JSONArray().put(selected))
    private fun accepts(vararg operations: JSONObject) = NativeComposition.operationSupportsFeature(
        JSONObject().put("operations", JSONArray(operations.toList())), "conductor.plan_window", feature, profile())

    @Test fun exactOperationAndSelectedProfileCanAdvertiseDirectGrants() {
        assertTrue(accepts(operation()))
    }

    @Test fun AnotherOperationsCapabilityCannotEnableWindowDirectGrants() {
        assertFalse(accepts(operation("conductor.plan"), operation(supported = false)))
    }

    @Test fun UnsupportedProfileOrAdapterVersionKeepsClosureFallback() {
        assertFalse(accepts(operation(selected = profile(supported = false))))
        assertFalse(accepts(operation(selected = profile(version = "2.0.0"))))
        assertFalse(accepts(operation(selected = profile().put("profile_id", "another"))))
    }

    @Test fun UnsupportedOperationVersionAndMissingAdvertisementKeepClosureFallback() {
        assertFalse(accepts(operation(version = 2)))
        assertFalse(accepts())
        assertFalse(accepts(operation().put("features", JSONArray())))
    }
}
