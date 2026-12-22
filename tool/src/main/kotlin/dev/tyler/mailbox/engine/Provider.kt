package dev.tyler.mailbox.engine

/** The only two servers this tool can talk to. There is no host field anywhere. */
enum class Provider(val host: String) {
    GMAIL("imap.gmail.com"),
    ICLOUD("imap.mail.me.com"),
}
