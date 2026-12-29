package com.example

import com.vplayer.core.data.local.mediastore.Custom1JsonTagUpdater
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Custom1JsonTagUpdaterTest {

    @Test
    fun `title edit updates metaLastModified only and preserves other keys and tags`() {
        val originalJson = """{"rating":5,"source":"sync","metaLastModified":1000,"metaCoverLastModified":2000}"""
        val existingMap = hashMapOf(
            "TITLE" to arrayOf("Old Title"),
            "ARTIST" to arrayOf("Test Artist"),
            "ALBUM" to arrayOf("Test Album"),
            "apple.iTunes:CUSTOM1" to arrayOf(originalJson),
        )
        val nowMs = 1_750_000_123_456L

        val result = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
            existingMap = existingMap,
            newTitle = "New Title",
            coverChanged = false,
            nowMs = nowMs,
        )

        assertNotNull(result)
        result!!
        assertEquals("apple.iTunes:CUSTOM1", result.updatedCustom1Key)
        assertArrayEquals(arrayOf("New Title"), result.propertyMap["TITLE"])
        assertArrayEquals(arrayOf("Test Artist"), result.propertyMap["ARTIST"])
        assertArrayEquals(arrayOf("Test Album"), result.propertyMap["ALBUM"])

        val updatedJson = JSONObject(result.propertyMap["apple.iTunes:CUSTOM1"]!!.single())
        assertEquals(nowMs, updatedJson.getLong("metaLastModified"))
        assertEquals(2000L, updatedJson.getLong("metaCoverLastModified"))
        assertEquals(5, updatedJson.getInt("rating"))
        assertEquals("sync", updatedJson.getString("source"))
    }

    @Test
    fun `cover edit without title change updates both timestamps and preserves tags`() {
        val originalJson = """{"custom":"keep","metaLastModified":1000,"metaCoverLastModified":2000}"""
        val existingMap = hashMapOf(
            "TITLE" to arrayOf("Keep Title"),
            "ARTIST" to arrayOf("Keep Artist"),
            "apple.iTunes:CUSTOM1" to arrayOf(originalJson, "trailing-value"),
        )
        val nowMs = 1_750_000_999_888L

        val result = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
            existingMap = existingMap,
            newTitle = null,
            coverChanged = true,
            nowMs = nowMs,
        )

        assertNotNull(result)
        result!!
        assertEquals("apple.iTunes:CUSTOM1", result.updatedCustom1Key)
        assertArrayEquals(arrayOf("Keep Title"), result.propertyMap["TITLE"])
        assertArrayEquals(arrayOf("Keep Artist"), result.propertyMap["ARTIST"])

        val values = result.propertyMap["apple.iTunes:CUSTOM1"]!!
        assertEquals(2, values.size)
        assertEquals("trailing-value", values[1])

        val updatedJson = JSONObject(values[0])
        assertEquals(nowMs, updatedJson.getLong("metaLastModified"))
        assertEquals(nowMs, updatedJson.getLong("metaCoverLastModified"))
        assertEquals("keep", updatedJson.getString("custom"))
    }

    @Test
    fun `supports alternate key casings and prefixes while preserving original key`() {
        val keys = listOf(
            "apple.iTunes:CUSTOM1",
            "APPLE.ITUNES:CUSTOM1",
            "com.apple.iTunes:CUSTOM1",
            "----:apple.iTunes:CUSTOM1",
            "----:com.apple.iTunes:CUSTOM1",
        )
        val nowMs = 1_750_000_555_000L

        for (key in keys) {
            val existingMap = hashMapOf(
                key to arrayOf("""{"a":1}"""),
            )
            val result = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
                existingMap = existingMap,
                newTitle = "Updated",
                coverChanged = true,
                nowMs = nowMs,
            )
            assertNotNull("Expected update for key=$key", result)
            assertEquals(key, result!!.updatedCustom1Key)
            assertTrue("Expected original key '$key' preserved", result.propertyMap.containsKey(key))
            val parsed = JSONObject(result.propertyMap[key]!!.single())
            assertEquals(nowMs, parsed.getLong("metaLastModified"))
            assertEquals(nowMs, parsed.getLong("metaCoverLastModified"))
            assertEquals(1, parsed.getInt("a"))
        }
    }

    @Test
    fun `missing tag is never added on title or cover edit`() {
        val existingMap = hashMapOf(
            "TITLE" to arrayOf("Old"),
            "ARTIST" to arrayOf("Artist"),
        )

        val titleEdit = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
            existingMap = existingMap,
            newTitle = "New",
            coverChanged = false,
            nowMs = 1234L,
        )
        assertNotNull(titleEdit)
        assertNull(titleEdit!!.updatedCustom1Key)
        assertFalse(titleEdit.propertyMap.keys.any { it.contains("CUSTOM1", ignoreCase = true) })
        assertArrayEquals(arrayOf("New"), titleEdit.propertyMap["TITLE"])
        assertArrayEquals(arrayOf("Artist"), titleEdit.propertyMap["ARTIST"])

        val coverOnlyEdit = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
            existingMap = existingMap,
            newTitle = null,
            coverChanged = true,
            nowMs = 1234L,
        )
        assertNull(coverOnlyEdit)
    }

    @Test
    fun `invalid or blank json leaves existing tag untouched`() {
        val invalidMap = hashMapOf(
            "TITLE" to arrayOf("Old"),
            "apple.iTunes:CUSTOM1" to arrayOf("not valid json"),
        )
        val blankMap = hashMapOf(
            "apple.iTunes:CUSTOM1" to arrayOf("   "),
        )

        val titleEditInvalid = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
            existingMap = invalidMap,
            newTitle = "New",
            coverChanged = false,
            nowMs = 5678L,
        )
        assertNotNull(titleEditInvalid)
        assertNull(titleEditInvalid!!.updatedCustom1Key)
        assertArrayEquals(arrayOf("not valid json"), titleEditInvalid.propertyMap["apple.iTunes:CUSTOM1"])
        assertArrayEquals(arrayOf("New"), titleEditInvalid.propertyMap["TITLE"])

        val coverEditInvalid = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
            existingMap = invalidMap,
            newTitle = null,
            coverChanged = true,
            nowMs = 5678L,
        )
        assertNull(coverEditInvalid)

        val coverEditBlank = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
            existingMap = blankMap,
            newTitle = null,
            coverChanged = true,
            nowMs = 5678L,
        )
        assertNull(coverEditBlank)
    }

    @Test
    fun `no-op edit with neither title nor cover change returns null even if tag exists`() {
        val existingMap = hashMapOf(
            "TITLE" to arrayOf("Same"),
            "apple.iTunes:CUSTOM1" to arrayOf("""{"metaLastModified":100}"""),
        )

        val result = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
            existingMap = existingMap,
            newTitle = null,
            coverChanged = false,
            nowMs = 9999L,
        )

        assertNull(result)
    }

    @Test
    fun `title edit without prior metaCoverLastModified does not add it`() {
        val existingMap = hashMapOf(
            "TITLE" to arrayOf("Old"),
            "apple.iTunes:CUSTOM1" to arrayOf("""{"metaLastModified":100,"note":"hi"}"""),
        )
        val nowMs = 2000L

        val result = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
            existingMap = existingMap,
            newTitle = "New",
            coverChanged = false,
            nowMs = nowMs,
        )

        assertNotNull(result)
        val json = JSONObject(result!!.propertyMap["apple.iTunes:CUSTOM1"]!!.single())
        assertEquals(nowMs, json.getLong("metaLastModified"))
        assertFalse(json.has("metaCoverLastModified"))
        assertEquals("hi", json.getString("note"))
    }
}
