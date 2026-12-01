package com.jarves.mh.runtime

/**
 * Debug-only signing key copied into every generated project so GitHub Actions signs each build
 * with the SAME key forever. Without it the runner generates a fresh debug keystore per job and
 * successive APKs cannot install over each other.
 *
 * Public on purpose: this key can never be used for a Play release.
 */
object CiDebugKey {
    /** Key alias inside [BASE64] and inside the committed `ci/debug.keystore`. */
    const val ALIAS = "orqen-debug"

    /**
     * Store/key password. Public on purpose: this is a committed debug-only key, so the password is
     * not a secret. Keeping it a literal means no CI secret can silently change a build signature.
     */
    const val PASSWORD = "orqen-debug"

    /**
     * SHA-256 of the X.509 certificate. Android compares exactly this value when installing an
     * update, so it is the identity that must never change — not the file, not the alias, not the
     * password. Verified by `CiDebugKeyTest` and by the CI workflow on every build.
     */
    const val CERT_SHA256 =
        "F5:06:E2:13:14:5A:52:D3:21:DC:89:CC:9B:FD:C0:2C:6A:7B:99:F8:A3:BA:37:E2:DC:4A:97:A6:DE:B2:6C:7C"

    /** [keystore] as a pinned-key match, i.e. an APK signed with it upgrades in place. */
    fun matchesPinnedKey(keystore: java.io.File): Boolean =
        runCatching {
            val hasPinnedAlias = java.security.KeyStore
                .getInstance(keystore, PASSWORD.toCharArray())
                .getCertificate(ALIAS) != null
            hasPinnedAlias && certificateSha256(keystore) == CERT_SHA256
        }.getOrDefault(false)

    /** Hex SHA-256 of the certificate stored under [ALIAS], or null when it cannot be read. */
    fun certificateSha256(keystore: java.io.File): String? = runCatching {
        val cert = java.security.KeyStore
            .getInstance(keystore, PASSWORD.toCharArray())
            .getCertificate(ALIAS) ?: return@runCatching null
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(cert.encoded)
            .joinToString(":") { "%02X".format(it) }
    }.getOrNull()

    const val BASE64: String = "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"
}
