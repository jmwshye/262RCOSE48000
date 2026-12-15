package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class SiteScanPolicyTest {
    private val day = 86_400_000L
    private fun shot(id: String, time: Long) = SiteShot(id, "/data/user/0/com.safeloop.app/files/captures/$id.jpg", time, 2, "동측", 47.3f, -8.2f, 1012.6f, 37.5440123, 127.0560987, 6f)

    @Test fun oldAndFutureShotsAreDropped() {
        val now = 100 * day
        val kept = keptShots(listOf(shot("new", now - day), shot("edge", now - 30 * day), shot("old", now - 31 * day), shot("future", now + day)), now)
        assertEquals(listOf("new", "edge"), kept.map { it.id })
    }

    @Test fun switchingAccountOrSiteWipesThePreviousPhotos() {
        assertEquals("preview", siteScanOwner(null, ""))
        assertEquals("u1:s1", siteScanOwner("u1", "s1"))
        assertFalse(mustWipeSiteScans(null, "u1:s1"))
        assertFalse(mustWipeSiteScans("u1:s1", "u1:s1"))
        assertTrue(mustWipeSiteScans("u1:s1", "u2:s1"))
        assertTrue(mustWipeSiteScans("u1:s1", "u1:s2"))
        assertTrue(mustWipeSiteScans("preview", "u1:s1"))
    }

    @Test fun onlyARecentGuessGoesWithAnAlert() {
        val now = 50 * day
        assertEquals("2층 동측 · 추정", freshGuess("2층 동측 · 추정", now - 60_000, now))
        assertNull(freshGuess("2층 동측 · 추정", now - 11 * 60_000, now))
        assertNull(freshGuess("2층 동측 · 추정", now + 60_000, now))
        assertNull(freshGuess("", now, now))
        assertNull(freshGuess(null, now, now))
    }

    @Test fun uploadNeedsSiteSwitchConsentAndMaskedPhoto() {
        assertNotNull(siteUploadBlock(preview = true, siteEnabled = true, consentAt = 1, masked = true))
        assertNotNull(siteUploadBlock(preview = false, siteEnabled = false, consentAt = 1, masked = true))
        assertNotNull(siteUploadBlock(preview = false, siteEnabled = true, consentAt = null, masked = true))
        assertNotNull(siteUploadBlock(preview = false, siteEnabled = true, consentAt = 1, masked = false))
        assertNull(siteUploadBlock(preview = false, siteEnabled = true, consentAt = 1, masked = true))
    }

    @Test fun uploadFieldsLeaveOutPathsAndCoarsenValues() {
        val fields = siteUploadFields(shot("a", 1_234_567L))
        assertEquals(setOf("shotId", "takenAt", "floor", "zone", "heading", "pitch", "pressure", "latitude", "longitude", "accuracy"), fields.keys)
        assertFalse(fields.values.any { it.toString().contains("/data/") || it.toString().contains(".jpg") })
        assertEquals(1_200_000L, fields["takenAt"])
        assertEquals(45L, fields["heading"]); assertEquals(-10L, fields["pitch"])
        assertEquals(37.54401, fields["latitude"] as Double, 1e-9)
        assertEquals(127.0561, fields["longitude"] as Double, 1e-9)
    }
}
