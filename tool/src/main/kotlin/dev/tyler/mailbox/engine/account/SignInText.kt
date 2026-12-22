package dev.tyler.mailbox.engine.account

import dev.tyler.mailbox.engine.Provider

/**
 * An app password as it is stored: without white space, since Google prints its letters in groups and web pages
 * copy those with odd spaces, and with its hyphens. Null when it is empty or holds anything a password from
 * either provider cannot.
 */
fun cleanPassword(text: String): String? =
    text.filterNot { it.isWhitespace() }.takeIf { it.length in 1..MAX_PASSWORD && it.all { c -> c in '!'..'~' } }

/** Null when [text] cannot be a mail address that either server would know. */
fun cleanAddress(text: String): String? = text.trim().takeIf {
    it.length <= MAX_ADDRESS && it.all { c -> c in '!'..'~' } && it.count { c -> c == '@' } == 1 && !it.startsWith('@') && !it.endsWith('@')
}

/** Whether an account is already here. Servers do not tell addresses apart by case. */
fun isPresent(accounts: List<Pair<Provider, String>>, provider: Provider, address: String): Boolean =
    accounts.any { it.first == provider && it.second.equals(address, ignoreCase = true) }

private const val MAX_PASSWORD = 256
private const val MAX_ADDRESS = 254
