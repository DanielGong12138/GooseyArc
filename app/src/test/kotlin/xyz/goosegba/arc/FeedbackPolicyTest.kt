// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc
import org.junit.Assert.*
import org.junit.Test
class FeedbackPolicyTest {
    @Test fun metadataContract() {
        assertEquals(11,FeedbackPolicy.categories.toSet().size)
        assertEquals(5,FeedbackPolicy.statuses.toSet().size)
        assertTrue(FeedbackPolicy.contact(""))
        assertTrue(FeedbackPolicy.contact("name+reply@example.invalid"))
        assertFalse(FeedbackPolicy.contact("bad..name@example.invalid"))
        assertFalse(FeedbackPolicy.contact("bad@foo"))
    }
    @Test fun noSecretsInTheReview() {
        val safe=FeedbackPolicy.scrub("NDS test\nBearer not-for-sharing 验证码 123456 A@example.invalid /sdcard/game.sav https://example.invalid/?token=x ORD_one")
        assertTrue(safe.startsWith("NDS test\n"))
        for(item in listOf("not-for-sharing","123456","@","sdcard","token","ORD_one")) assertFalse(safe.contains(item))
        assertEquals(safe, FeedbackPolicy.scrub(safe))
    }
    @Test fun independentGrantPerCase() {
        val one=FeedbackPolicy.newToken()
        assertNotEquals(one, FeedbackPolicy.newToken())
        assertTrue(FeedbackPolicy.authorization.matches(one))
        assertFalse(FeedbackPolicy.authorization.matches(one.dropLast(1)))
    }
}
