package com.moemo.app.media

/** One container a fill writes: the file extension and the media type it is handed over as. */
data class FillTarget(val extension: String, val mimeType: String)

/**
 * The picture format the floating window writes when it “fills” (装填) a sticker.
 *
 * Filling is the quick hand-off path: tapping a sticker puts one image into the replaceable
 * `Load` folder, where another app's picker can grab it. Different target apps want different
 * formats, so the window lets the user pick one from its caption bar and remembers it here.
 *
 * [WEBP] is the library's own mode, labelled “WEBP/M”: the library stores a still picture as WebP
 * and an animation as WebM, so this one mode fills exactly what the sticker is stored as instead of
 * asking the user to know which kind it is.
 *
 * [extension] is the stored file extension (GIF's is `gif`, JPEG's is the conventional `jpg`),
 * and [mimeType] is what MediaStore and SAF are told, so the gallery and document pickers show
 * the file as the right kind of picture.
 */
enum class FillFormat(val extension: String, val mimeType: String) {
    GIF("gif", "image/gif"),
    PNG("png", "image/png"),
    JPEG("jpg", "image/jpeg"),
    WEBP("webp", "image/webp"),
    ;

    /**
     * The caption button shows the mode in English capitals, which is the enum name — except
     * [WEBP], which reads as “WEBP/M” because it covers two containers rather than one. The
     * capitals are not decoration: every label on that button is upper case, so a lower-case one
     * would read as a different kind of thing rather than as the same list's next entry.
     */
    val label: String get() = if (this == WEBP) "WEBP/M" else name

    /**
     * What a fill of this mode writes for a source that is or is not animated.
     *
     * Every mode but [WEBP] writes the single container it names. [WEBP] writes the library's pair:
     * a still source as WebP, an animated one as WebM (VP9, encoded by libvpx), which is why the
     * label says “WEBP/M”.
     */
    fun target(animated: Boolean): FillTarget =
        if (this == WEBP && animated) FillTarget("webm", MimeTypes.WEBM)
        else FillTarget(extension, mimeType)

    companion object {
        /**
         * GIF by default: it is the one format that keeps an animated sticker animated while also
         * accepting still PNG/JPEG/WebP source pictures as a single frame.
         */
        val DEFAULT: FillFormat = GIF

        /** Stored names resolve defensively, so a value from an older/future build never throws. */
        fun fromStored(name: String?): FillFormat =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}