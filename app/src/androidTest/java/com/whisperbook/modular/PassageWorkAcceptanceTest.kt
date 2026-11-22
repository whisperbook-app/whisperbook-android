package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PassageWorkAcceptanceTest {
    private fun work(settings: String, semanticKey: String = "semantic") = JSONObject(
        """{"logical_utterance_id":"lu-1","semantic_key":"$semanticKey","operation_id":"voice.prepare",
           "execution_profile":{"profile_id":"supertonic","settings":$settings}}"""
    )

    @Test
    fun anItemsSeedAndVariantAreItsCallsSettings() {
        val loop = JSONObject("""{"sample_rate":44100,"seed":1,"variant_id":"old"}""")
        val mine = PassageWork.applySettings(loop, work("""{"seed":7,"variant_id":"v2"}"""))
        assertEquals(7, mine.getInt("seed"))
        assertEquals("v2", mine.getString("variant_id"))
        assertEquals(44100, mine.getInt("sample_rate"))
    }

    @Test
    fun aSeedStaysUntilAnItemNamesAnotherAndAVariantOnlyWhileItIsNamed() {
        val loop = JSONObject("""{"sample_rate":44100,"seed":1,"variant_id":"old"}""")
        val mine = PassageWork.applySettings(loop, work("""{}"""))
        assertEquals(1, mine.getInt("seed"))
        assertFalse(mine.has("variant_id"))
        assertFalse(loop.has("variant_id"))
    }

    @Test
    fun anItemsSettingsDoNotChangeWhenTheLoopMovesOn() {
        val loop = JSONObject("""{"sample_rate":44100,"seed":1}""")
        val first = PassageWork.applySettings(loop, work("""{"seed":2}"""))
        PassageWork.applySettings(loop, work("""{"seed":3,"variant_id":"v"}"""))
        assertEquals(2, first.getInt("seed"))
        assertFalse(first.has("variant_id"))
        assertEquals(3, loop.getInt("seed"))
    }

    @Test
    fun restoringPutsBackTheLoopsSettingsAsTheyWere() {
        val loop = JSONObject("""{"sample_rate":44100,"seed":1,"variant_id":"old"}""")
        val before = JSONObject(loop.toString())
        PassageWork.applySettings(loop, work("""{"seed":9}"""))
        PassageWork.restore(loop, before)
        assertEquals(NativeComposition.canonical(before), NativeComposition.canonical(loop))
    }

    @Test
    fun theSameItemHasTheSameKeyWhateverItsKeyOrder() {
        val one = JSONObject("""{"a":1,"b":{"c":2,"d":3}}""")
        val other = JSONObject("""{"b":{"d":3,"c":2},"a":1}""")
        assertEquals(PassageWork.key(one), PassageWork.key(other))
    }

    @Test
    fun anyChangeToAnItemChangesItsKey() {
        assertNotEquals(PassageWork.key(work("{}", "one")), PassageWork.key(work("{}", "two")))
        assertNotEquals(PassageWork.key(work("""{"seed":1}""")), PassageWork.key(work("""{"seed":2}""")))
    }
}
