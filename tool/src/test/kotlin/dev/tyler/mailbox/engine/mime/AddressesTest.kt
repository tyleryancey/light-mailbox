package dev.tyler.mailbox.engine.mime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddressesTest {

    private val long = "https://click.mail.example.com/ls/click?upn=${"u001".repeat(60)}"

    @Test
    fun aLongAddressIsItsSite() {
        assertEquals("Shop now ( click.mail.example.com )", shortAddresses("Shop now ( $long )"), "between spaces")
        assertEquals("a (click.mail.example.com), b", shortAddresses("a ($long), b"), "the mark after it stays")
        assertEquals("<click.mail.example.com>.", shortAddresses("<$long>."), "in angle brackets")
        assertEquals("example.com\nexample.com", shortAddresses("HTTPS://www.Example.com/${"a".repeat(50)}\nhttp://example.com?${"a".repeat(50)}"), "any case, without www")
        assertEquals("example.com", shortAddresses("https://example.com/a_(b)_${"c".repeat(50)}(d)"), "brackets of its own")
    }

    /** Whatever is dropped with the address must have been part of it. */
    @Test
    fun wordsRightAfterAnAddressStay() {
        assertEquals("\u8a73\u7d30\u306fexample.com\u3092\u3054\u89a7\u304f\u3060\u3055\u3044\u3002", shortAddresses("\u8a73\u7d30\u306fhttps://example.com/${"a".repeat(50)}\u3092\u3054\u89a7\u304f\u3060\u3055\u3044\u3002"), "Japanese puts no space around it")
        assertEquals("[Reset](example.com)|Call-us-first", shortAddresses("[Reset](https://example.com/${"a".repeat(50)})|Call-us-first"), "both brackets")
        assertEquals("example.com|Call-us-first", shortAddresses("https://example.com/${"a".repeat(50)}|Call-us-first"), "a bar")
        assertEquals("(example.com)Next", shortAddresses("(https://example.com/${"a".repeat(50)})Next"), "the bracket it stands in")
        assertEquals("[example.com]Next", shortAddresses("[https://example.com/${"a".repeat(50)}]Next"), "a square one")
        assertEquals("a.example.com,https://b.example.com/x", shortAddresses("https://a.example.com/${"a".repeat(50)},https://b.example.com/x"), "another address")
        assertEquals("a.example.com, b", shortAddresses("https://a.example.com/?to=https://b.example.com/${"a".repeat(50)}, b"), "one inside it is part of it")
        assertEquals("example.com\u00a0please reply", shortAddresses("https://example.com/${"a".repeat(50)}\u00a0please reply"), "a space that does not break")
    }

    @Test
    fun aShortOneStaysWhole() {
        assertEquals("See https://example.com/lease.", shortAddresses("See https://example.com/lease."), "short enough to copy by hand")
        assertEquals("https:// and http://", shortAddresses("https:// and http://"), "no address at all")
    }

    /** What stands before an "@" is a name to sign in with, and is there to be mistaken for the site. */
    @Test
    fun theSiteIsTheRealOne() {
        assertEquals("evil.example.net", shortAddresses("https://www.bank.example.com@evil.example.net/${"a".repeat(50)}"), "a name in front")
        assertEquals("evil.example.net", shortAddresses("https://evil.example.net\\@bank.example.com/${"a".repeat(50)}"), "a browser takes \\ for /")
        assertEquals("evil.example.net", shortAddresses("https://evil.example.net/${"a".repeat(50)}@bank.example.com"), "an @ further on")
        assertEquals("www.com", shortAddresses("https://www.com/${"a".repeat(50)}"), "a site called www")
    }

    @Test
    fun knowsATextThatIsMostlyAddresses() {
        assertTrue(isMostlyAddresses("Sale\n$long\nShoes\n$long\nHats\n$long"), "a newsletter")
        assertFalse(isMostlyAddresses("The lease is at $long, tell me what you think"), "one long address is only a link")
        assertFalse(isMostlyAddresses("https://a.example.com ".repeat(3) + "word ".repeat(60)), "short ones in a letter")
        assertFalse(isMostlyAddresses(""), "nothing")
    }

    @Test
    fun hostileInputEndsSoon() {
        for (bad in listOf("https://", "https://a@", "(https://a)", "https://)))", "http", "https://a,", "https://a(", "HTTPS://[")) {
            val text = bad.repeat(96 * 1024 / bad.length)
            val ms = soonest(limit = 500) { shortAddresses(text); isMostlyAddresses(text) }
            assertTrue(ms <= 500, "$bad took $ms ms")
        }
    }
}
