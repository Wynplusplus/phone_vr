package org.novavr.app.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkTest {
    @Test fun `finds shared links`() {
        val want = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
        for (t in listOf(
            "https://youtu.be/aqz-KE-bpKQ?si=abc", "Look: https://www.youtube.com/watch?app=x&v=aqz-KE-bpKQ&t=3 !",
            "https://m.youtube.com/shorts/aqz-KE-bpKQ", want,
        )) assertEquals(want, YouTube.findVideoUrl(t))
        assertNull(YouTube.findVideoUrl("https://example.com/watch?v=aqz-KE-bpKQ"))
        assertNull(YouTube.findVideoUrl("hello"))
    }

    @Test fun `prefers hardware codecs`() =
        assertTrue(YouTube.codecRank("avc1.64") > YouTube.codecRank("vp9") && YouTube.codecRank("vp9") > YouTube.codecRank("av01.0"))
}
