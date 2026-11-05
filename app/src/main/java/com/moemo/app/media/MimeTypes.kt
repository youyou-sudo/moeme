package com.moemo.app.media

object MimeTypes {

    /**
     * Lower-cased like the other checks here: a sender that declares `IMAGE/PNG` means the same
     * thing, and dropping its file would look like the app refusing a picture it can read.
     *
     * Compared without lowercasing: these predicates run per tile per recomposition (see
     * [com.moemo.app.ui.components.StickerImage]), and `lowercase()` allocated a fresh `String` on
     * every one of those calls. `equals`/`startsWith` with `ignoreCase` answer the same question
     * without an allocation.
     */
    fun isImage(mimeType: String?): Boolean =
        mimeType != null && mimeType.startsWith("image/", ignoreCase = true)

    /**
     * True for everything the library can store as a sticker: a picture, or WebM — the canonical
     * animated container. Import gates on this rather than [isImage], because a WebM declares
     * `video/webm` and would be filtered out by every image-only check (a folder scan, a file
     * picker) before the import engine ever got to see it.
     */
    fun isStickerSource(mimeType: String?): Boolean = isImage(mimeType) || isWebm(mimeType)

    fun isSvg(mimeType: String?): Boolean =
        mimeType != null && mimeType.equals("image/svg+xml", ignoreCase = true)

    /** Extension used for stored files, mirroring the previous `extFrom` helper. */
    fun extFrom(name: String, mimeType: String?): String {
        val fromName = name.substringAfterLast('.', "").lowercase().let { if (it == "jpeg") "jpg" else it }
        if (fromName.length in 1..5 && fromName.all { it.isLetterOrDigit() }) return fromName
        return when {
            mimeType == null -> "png"
            mimeType.equals("image/jpeg", ignoreCase = true) -> "jpg"
            mimeType.equals("image/png", ignoreCase = true) -> "png"
            mimeType.equals("image/gif", ignoreCase = true) -> "gif"
            mimeType.equals("image/webp", ignoreCase = true) -> "webp"
            mimeType.equals("image/bmp", ignoreCase = true) -> "bmp"
            mimeType.equals("image/heic", ignoreCase = true) -> "heic"
            mimeType.equals("image/heif", ignoreCase = true) -> "heic"
            mimeType.equals(WEBM, ignoreCase = true) -> "webm"
            else -> "png"
        }
    }

    fun fromExtension(name: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "heic", "heif" -> "image/heic"
        "svg" -> "image/svg+xml"
        "apng" -> "image/apng"
        "webm" -> WEBM
        "avif" -> "image/avif"
        else -> null
    }

    /**
     * The picture type a file's own first bytes announce, or null when they announce something else.
     *
     * Metadata is not always trustworthy on the way in: QQ and others declare
     * `application/octet-stream` for every file they hand out and the name can be a generic one, so a
     * perfectly good photo can arrive with nothing in its metadata saying what it is. The payload's
     * header still does, which is what lets a share be classified instead of refused.
     *
     * Only the formats this app can actually decode are recognised; a PDF or a zip answers null, which
     * is the same answer an empty or unreadable header gets.
     */
    fun sniffImage(header: ByteArray): String? = when {
        header.matches(0, PNG) -> "image/png"
        header.matches(0, JPEG) -> "image/jpeg"
        header.matches(0, GIF) -> "image/gif"
        header.matches(0, RIFF) && header.matches(8, WEBP_RIFF) -> "image/webp"
        header.matches(0, BMP) -> "image/bmp"
        header.matches(4, FTYP) && header.matchesAny(8, HEIC_BRANDS) -> "image/heic"
        header.matches(4, FTYP) && header.matchesAny(8, AVIF_BRANDS) -> "image/avif"
        else -> null
    }


    /** The container this app treats as the canonical animated sticker format. */
    const val WEBM = "video/webm"

    /**
     * Mime types a file picker is asked for: pictures, plus WebM.
     *
     * The system photo picker only ever offers images, so a sticker animation — which is stored as
     * `video/webm` — cannot be selected there at all. Import therefore launches a documents pick with
     * this list, which is what makes WebM importable by hand.
     */
    val IMPORT_SOURCES = arrayOf("image/*", WEBM)

    /** The container this app treats as the canonical still sticker format. */
    const val WEBP = "image/webp"

    /** True for the two canonical containers an import is stored as. */
    fun isCanonical(mimeType: String?): Boolean =
        mimeType != null &&
            (mimeType.equals(WEBP, ignoreCase = true) || mimeType.equals(WEBM, ignoreCase = true))

    fun isWebm(mimeType: String?): Boolean =
        mimeType != null && mimeType.equals(WEBM, ignoreCase = true)

    /**
     * The media type of [file] according to its first bytes: an image type as [sniffImage] reads,
     * or [WEBM] for an EBML/WebM header. Null when the payload is something else.
     */
    fun sniffMedia(file: java.io.File): String? = runCatching {
        val header = ByteArray(32)
        val read = file.inputStream().use { it.read(header) }
        if (read <= 0) return@runCatching null
        sniffMedia(header.copyOf(read))
    }.getOrNull()

    /** [sniffMedia] for bytes already in hand, e.g. a share's header read. */
    fun sniffMedia(header: ByteArray): String? =
        sniffImage(header) ?: if (header.matches(0, EBML)) WEBM else null

    private fun ByteArray.matches(offset: Int, signature: ByteArray): Boolean {
        if (offset < 0 || offset + signature.size > size) return false
        return signature.indices.all { this[offset + it] == signature[it] }
    }

    /** ISO-BMFF brands are four ASCII bytes each, so the lists below are one string per brand. */
    private fun ByteArray.matchesAny(offset: Int, brands: List<String>): Boolean =
        brands.any { brand -> matches(offset, brand.toByteArray(Charsets.US_ASCII)) }

    private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
    private val GIF = "GIF8".toByteArray(Charsets.US_ASCII)
    private val RIFF = "RIFF".toByteArray(Charsets.US_ASCII)
    private val WEBP_RIFF = "WEBP".toByteArray(Charsets.US_ASCII)
    private val BMP = "BM".toByteArray(Charsets.US_ASCII)
    private val FTYP = "ftyp".toByteArray(Charsets.US_ASCII)

    /** EBML, the Matroska/WebM container magic. */
    private val EBML = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())

    /** HEIF's still-image brands, as written into the ftyp box. */
    private val HEIC_BRANDS = listOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1")

    private val AVIF_BRANDS = listOf("avif", "avis")
}