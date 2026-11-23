package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StageRouteJsonTest {
    @Test
    fun route_round_trips_and_absent_is_local() {
        val route = StageRoute(setOf(Stage.CAST, Stage.VOICE), "pairing-1")
        val json = route.json()
        assertEquals(2, json.getJSONArray("remote").length())
        assertEquals("pairing-1", json.getString("pairing_id"))
        assertEquals(route, StageRoute.parse(JSONObject(json.toString())))
        assertEquals(StageRoute.LOCAL, StageRoute.parse(null))
        assertEquals(StageRoute.LOCAL, StageRoute.parse(JSONObject()))
        assertEquals(
            StageRoute.LOCAL,
            StageRoute.parse(JSONObject().put("companion", JSONObject().put("remote", "x"))),
        )
        assertEquals(StageRoute.LOCAL, StageRoute.parse(StageRoute.LOCAL.json()))
        val unknown = JSONObject("""{"remote":["cast","bogus"],"pairing_id":"p"}""")
        assertEquals(StageRoute(setOf(Stage.CAST), "p"), StageRoute.parse(unknown))
    }
}
