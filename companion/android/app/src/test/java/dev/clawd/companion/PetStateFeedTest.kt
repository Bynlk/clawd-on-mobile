package dev.clawd.companion

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class PetStateFeedTest {
    @Test fun failedRequestsClearImmediatelyButReachableDenialsResetTheRetryDelay() {
        val poll = PetPoll()
        val offline = Result.failure<String>(java.io.IOException())
        val denied = Result.failure<String>(LanFailure("denied"))
        assertEquals("working" to 1500L, poll.next(Result.success("working")))
        for (delay in listOf(3000L, 6000L, 12000L, 24000L, 24000L))
            assertEquals("idle" to delay, poll.next(offline))
        repeat(8) { assertEquals("idle" to 2500L, poll.next(denied)) }
        assertEquals("attention" to 1500L, poll.next(Result.success("attention")))
        assertEquals("idle" to 3000L, poll.next(offline))
    }

    @Test fun onlyAcceptsKnownStatesWithoutExtraFieldsAfterEnvelopeCheck() {
        fun read(fields: String) = parsePetState(JsonParser.parseString(
            """{"v":1,"ok":true,$fields}"""
        ).asJsonObject)
        assertEquals("thinking", read(""""state":"thinking""""))
        for (bad in listOf(""""state":"../working"""", """"state":42""",
            """"state":"idle","session":"private"""", """"other":false""")) {
            assertThrows(IllegalArgumentException::class.java) { read(bad) }
        }
    }

    @Test fun prioritizesActiveComputersWithStableTiesAndSafeFallback() {
        val order = listOf("error", "notification", "sweeping", "attention", "carrying",
            "working", "thinking", "idle")
        order.indices.forEach {
            assertEquals(order[it], dominantPetState(order.drop(it).reversed()))
        }
        assertEquals("juggling", dominantPetState(listOf("juggling", "carrying")))
        assertEquals("idle", dominantPetState(listOf("unknown")))
        assertEquals("idle", dominantPetState(emptyList()))
    }
}
