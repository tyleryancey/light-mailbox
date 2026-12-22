package dev.tyler.mailbox.engine.net

import java.security.cert.CertificateParsingException
import java.security.cert.X509Certificate

/**
 * Whether a certificate that names [dnsNames] is for [host]: exactly, or by a wildcard for its first label
 * and no more. This repeats a check the platform is asked to make, so that a password never depends on how
 * one platform makes it.
 */
fun covers(host: String, dnsNames: List<String>): Boolean {
    val wanted = host.lowercase()
    val parent = wanted.substringAfter('.', "")
    return dnsNames.any { raw ->
        val name = raw.lowercase().removeSuffix(".")
        name == wanted || (name.startsWith("*.") && '.' in parent && name.substring(2) == parent)
    }
}

/** The DNS names a certificate is for. The subject's common name is not one of them. */
fun dnsNames(certificate: X509Certificate): List<String> {
    val names = try {
        certificate.subjectAlternativeNames
    } catch (broken: CertificateParsingException) {
        null
    }
    return names.orEmpty().filter { it.size >= 2 && it[0] == DNS_NAME }.mapNotNull { it[1] as? String }
}

private const val DNS_NAME = 2
