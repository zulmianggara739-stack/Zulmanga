package mihon.domain.extension.model

data class ExtensionStore(
    val indexUrl: String,
    val name: String,
    val badgeLabel: String,
    val signingKey: String,
    val contact: Contact,
    val isLegacy: Boolean,
    val extensionListUrl: String?,
    val iconUrl: String?,
) {
    /**
     * ZulManga fork: the Zulmeo Extensions store lists Keiyoushi-signed
     * extensions next to zulmeo's own extensions, which are signed with the
     * zulmeo key instead of the store index's [signingKey]. The store is
     * therefore bound to both keys, each for its own packages, so own
     * extensions are trusted and receive updates like any other listing.
     * Matching the store by name/url is safe because [accepts] still requires
     * the apk to carry the zulmeo signature itself.
     */
    val isZulmeoStore: Boolean
        get() = name == ZULMEO_STORE_NAME || ZULMEO_STORE_REPO in indexUrl

    /** Every signing key this store's listings may be signed with. */
    val signingKeys: Set<String>
        get() = if (isZulmeoStore) {
            setOf(signingKey, ZULMEO_EXTENSION_SIGNING_KEY)
        } else {
            setOf(signingKey)
        }

    /**
     * Whether an apk of [pkgName] signed with [signatures] belongs to this
     * store. Zulmeo's own packages must carry the zulmeo key; everything
     * else must carry the store index's [signingKey].
     */
    fun accepts(pkgName: String, signatures: Collection<String>): Boolean {
        val expected = if (isZulmeoStore && pkgName.startsWith(ZULMEO_EXTENSION_PACKAGE_PREFIX)) {
            ZULMEO_EXTENSION_SIGNING_KEY
        } else {
            signingKey
        }
        return expected in signatures
    }

    data class Contact(
        val website: String,
        val discord: String?,
    )

    companion object {
        const val ZULMEO_STORE_NAME = "Zulmeo Extensions"
        const val ZULMEO_STORE_REPO = "zulmianggara739-stack/Zulmanga"
        const val ZULMEO_EXTENSION_PACKAGE_PREFIX = "id.zulmeo.extension."

        // SHA-256 of the zulmeo extensions signing certificate
        const val ZULMEO_EXTENSION_SIGNING_KEY =
            "e31583df789fc27844097a30436811c995d10c8678a57df4ed6e712a16936948"
    }
}
