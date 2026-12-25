package ru.nedotify.app.data

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.net.URLEncoder

class SignedUrlExpiryTest {
    private val policy="""{"Statement":[{"Resource":"https://host/ÿ￿","Condition":{"DateLessThan":{"AWS:EpochTime":2000}}},{"Condition":{"DateLessThan":{"AWS:EpochTime":1800}}}]}"""
    @Test fun `CloudFront policy can expire before the outer expires parameter`() {
        val encoded=Base64.getEncoder().encodeToString(policy.toByteArray(Charsets.UTF_8)).replace('+','-').replace('=','_').replace('/','~')
        assertEquals(1_740_000L,streamExpiry("https://cdn/p?expires=9000&Policy=$encoded",100))
    }
    @Test fun `percent encoded standard base64 and duplicate deadlines use earliest`() {
        val encoded=URLEncoder.encode(Base64.getEncoder().encodeToString(policy.toByteArray(Charsets.UTF_8)),"UTF-8")
        assertEquals(1_440_000L,streamExpiry("https://cdn/p?Expires=9000&expire=1500&Policy=$encoded",100))
    }
    @Test fun `a malformed signed policy is not cached under a later unsigned deadline`() {
        val now = 100L
        val expiry = streamExpiry("https://cdn/p?expires=9000&Policy=bad", now)
        assertEquals(60_100L, expiry)
        assertTrue(expiry < 8_940_000L)
        assertTrue(expiry > now + 15_000L)
    }
    @Test fun `exp parameter and hdnts exp token are parsed`() {
        assertEquals(1_940_000L, streamExpiry("https://cdn/p?exp=2000&expires=9000", 100))
        assertEquals(1_940_000L, streamExpiry("https://cdn/p?hdnts=st=100~exp=2000~hmac=abc&expires=9000", 100))
        assertEquals(1_940_000L, streamExpiry("https://cdn/p?hdnts=exp=2000&x=a|b[0]", 100))
    }
    @Test fun `overflow cannot become a valid future expiration`() {
        assertEquals(840_100L,streamExpiry("https://cdn/p?expire=9223372036854775807",100))
        assertEquals(940_000L,streamExpiry("https://cdn/p?expire=1000&Expires=2000",100))
    }
}
