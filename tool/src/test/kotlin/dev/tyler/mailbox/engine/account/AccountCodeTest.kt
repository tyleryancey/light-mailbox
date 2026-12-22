package dev.tyler.mailbox.engine.account

import dev.tyler.mailbox.engine.Provider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountCodeTest {

    private fun code(text: String) = parseAccountCode(text)?.let { Triple(it.provider, it.address, it.password) }

    @Test
    fun theHelpersCode() {
        assertEquals(Triple(Provider.GMAIL, "a@gmail.com", "abcdabcdabcdabcd"), code("mailbox-account:1?p=gmail&u=a%40gmail.com&s=abcdabcdabcdabcd"), "Gmail")
        assertEquals(Triple(Provider.ICLOUD, "user+x@example.com", "not-a-real-password"), code("mailbox-account:1?p=icloud&u=user%2Bx%40example.com&s=not-a-real-password"), "iCloud")
        assertEquals("a+b&c=d%", code("mailbox-account:1?p=gmail&u=a%40b.c&s=a+b%26c%3Dd%25")?.third, "a plus is a plus")
        assertEquals("abcdabcdabcdabcd", code("mailbox-account:1?p=gmail&u=a%40b.c&s=abcd%20abcd%C2%A0abcd%20abcd")?.third, "spaces go, as when typed")
    }

    @Test
    fun anythingElseIsRefused() {
        val good = "mailbox-account:1?p=gmail&u=a%40b.c&s=abcd"
        assertNotNull(code(good), "the one they are all near")
        for (bad in listOf(
            "", "https://example.com/?p=gmail&u=a%40b.c&s=abcd", good.replace("gmail", "outlook"), good.replace(":1", ":2"), good.replace("p=gmail", "p=Gmail"),
            "$good&h=evil.example", "$good&s=other", "$good&", "$good#x", "$good\n", " $good", good.replace("&s=abcd", ""), good.replace("abcd", ""),
            good.replace("a%40b.c", "ab.c"), good.replace("%40", "%4"), good.replace("%40", "%zz"), good.replace("abcd", "ab%"), good.replace("abcd", "ab%0Acd"),
            good.replace("abcd", "%C3%A9"), good.replace("abcd", "%C3"), good.replace("abcd", "p\u00e9"), good.uppercase(), "mailbox-account:1",
        )) assertNull(code(bad), bad)
    }

    @Test
    fun theLengthLimit() {
        val start = "mailbox-account:1?p=gmail&u=a%40b.c&s="
        assertEquals(158, code(start + "%78".repeat((512 - start.length) / 3))?.third?.length, "512 characters")
        assertNull(code(start + "%78".repeat((512 - start.length) / 3) + "x"), "513")
        assertNull(code("y".repeat(4_096)), "4 KB of text")
    }

    @Test
    fun nothingPrintsThePassword() {
        assertFalse("abcdabcd" in parseAccountCode("mailbox-account:1?p=gmail&u=a%40b.c&s=abcdabcd").toString(), "not by accident")
    }

    @Test
    fun aTypedPassword() {
        assertEquals("abcdefghijklmnop", cleanPassword(" abcd efgh\u00a0ijkl\u2009mnop\n"), "as Google prints it, and as a web page copies it")
        assertEquals("abcd-efgh-ijkl-mnop", cleanPassword("abcd-efgh-ijkl-mnop"), "Apple's hyphens stay")
        for (bad in listOf("", "  ", "p\u00e4ss", "abcd\u2014efgh", "ab\u0000cd", "x".repeat(257))) assertNull(cleanPassword(bad), "'$bad'")
    }

    @Test
    fun aTypedAddress() {
        assertEquals("user@example.com", cleanAddress(" user@example.com "), "trimmed")
        for (bad in listOf("", "user", "@example.com", "user@", "us er@example.com", "\u00fcser@example.com", "a@b@c", "x".repeat(251) + "@b.c")) assertNull(cleanAddress(bad), "'$bad'")
    }

    @Test
    fun theSameAccountTwice() {
        val have = listOf(Provider.GMAIL to "user@example.com")
        assertTrue(isPresent(have, Provider.GMAIL, "User@Example.com"), "in any case")
        assertFalse(isPresent(have, Provider.ICLOUD, "user@example.com"), "another provider")
        assertFalse(isPresent(have, Provider.GMAIL, "other@example.com"), "another address")
    }
}
