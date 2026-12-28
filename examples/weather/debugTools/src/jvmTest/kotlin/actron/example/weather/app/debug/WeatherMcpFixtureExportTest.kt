package actron.example.weather.app.debug

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WeatherMcpFixtureExportTest {
    @Test
    fun approvedFixtureRetainsActualCommittedDisplaysAndAnExplicitGapWithoutPayloads() =
        runTest {
            val receipt = captureWeatherMcpFixture()
            val frames = receipt.getValue("frames").jsonArray.map { it.jsonObject }
            assertEquals(listOf("Loading", "Success"), frames.map { it.getValue("phase").jsonPrimitive.content })
            assertEquals(
                listOf("Loading", "Success"),
                frames.map {
                    it
                        .getValue("active")
                        .jsonArray
                        .single()
                        .jsonPrimitive.content
                },
            )
            assertTrue(
                frames
                    .first()
                    .getValue("ordinal")
                    .jsonPrimitive.long > 1,
            )
            assertEquals(
                listOf("6"),
                frames
                    .last()
                    .getValue("transitions")
                    .jsonArray
                    .map { it.jsonPrimitive.content },
            )
            val delivery = receipt.getValue("delivery").jsonObject
            assertEquals("closed", delivery.getValue("kind").jsonPrimitive.content)
            assertEquals(frames.last().getValue("ordinal"), delivery.getValue("through"))
            val wire = receipt.toString()
            listOf("PRIVATE-MCP", "61.123456", "-73.654321", "query", "revision", "results").forEach { assertFalse(it in wire) }
        }
}
