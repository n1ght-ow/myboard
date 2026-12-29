package dev.cheng.keyboard

import dev.cheng.keyboard.data.DictPackStore
import dev.cheng.keyboard.data.HotPackUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HotPackUpdaterTest {

    @Test
    fun parseManifestSelectsSubscribedHotPackEntry() {
        val json = """
            {
              "schema": 1,
              "packs": [
                {
                  "id": "other_pack",
                  "name": "Other",
                  "version": 100,
                  "url": "https://example.com/other.tsv"
                },
                {
                  "id": "sub_hot_live",
                  "name": "在线热词",
                  "version": 20261230,
                  "updatedAt": "2026-12-30T04:00:00Z",
                  "wordCount": 1800,
                  "size": 60123,
                  "sha256": "abcdef0123456789",
                  "url": "https://github.com/n1ght-ow/myboard/releases/download/hot-pack-latest/hot_live.tsv"
                }
              ]
            }
        """.trimIndent()
        val entry = HotPackUpdater.parseManifest(json)
        assertNotNull(entry)
        assertEquals("sub_hot_live", entry!!.id)
        assertEquals("在线热词", entry.name)
        assertEquals(20261230, entry.version)
        assertEquals("2026-12-30T04:00:00Z", entry.updatedAt)
        assertEquals(1800, entry.wordCount)
        assertEquals(60123L, entry.size)
        assertEquals("abcdef0123456789", entry.sha256)
    }

    @Test
    fun parseManifestRejectsMalformedOrIncompleteJson() {
        assertNull(HotPackUpdater.parseManifest("not json"))
        assertNull(HotPackUpdater.parseManifest("""{"schema":1,"packs":[]}"""))
        assertNull(HotPackUpdater.parseManifest("""{"schema":1,"packs":[{"id":"sub_hot_live","version":0,"url":""}]}"""))
    }

    @Test
    fun sha256AndSubscribedIdHelpersWork() {
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            HotPackUpdater.sha256HexString("hello"),
        )
        assertTrue(DictPackStore.isSubscribedPack("sub_hot_live"))
        assertTrue(DictPackStore.isSubscribedPack("sub_custom"))
        assertFalse(DictPackStore.isSubscribedPack("hot"))
        assertFalse(DictPackStore.isSubscribedPack("user_my_pack"))
    }

    @Test
    fun onlineHotPackDefaultsOnAndHonorsDisableState() {
        assertTrue(HotPackUpdater.DEFAULT_AUTO_UPDATE)
        assertTrue(HotPackUpdater.isPackEnabled(null, null))
        assertTrue(HotPackUpdater.isPackEnabled(true, ""))
        assertFalse(HotPackUpdater.isPackEnabled(false, null))
        assertFalse(HotPackUpdater.isPackEnabled(true, DictPackStore.SUBSCRIBED_HOT_PACK_ID))
        assertTrue(
            DictPackStore.SUBSCRIBED_HOT_PACK_ID in HotPackUpdater.effectiveDisabledPacks(false, null),
        )
        assertFalse(
            DictPackStore.SUBSCRIBED_HOT_PACK_ID in HotPackUpdater.effectiveDisabledPacks(null, null),
        )
        assertTrue(
            HotPackUpdater.checkIntervalMs(hasLocalFile = false) <
                HotPackUpdater.checkIntervalMs(hasLocalFile = true),
        )
    }
}
