package com.moemo.app.media

import android.util.Log
import java.io.File

/**
 * What an import is going to store, and what the stored file is.
 *
 * [bytes] is only set when something had to be encoded on the way in, which after the import was
 * made a straight copy is nothing at all: every import stores its own bytes. It is kept because the
 * fallback writer below is still the only thing that knows how to put a file where it belongs.
 */
class ImportMedia internal constructor(
    private val bytes: ByteArray?,
    private val source: File,
    val mimeType: String,
    val extension: String,
    val width: Int?,
    val height: Int?,
    val animated: Boolean,
    val frameCount: Int?,
    val durationMs: Long?,
    /**
     * The first frame, when the caller already has it. Nothing sets this on the import path any
     * more — an import no longer decodes the artwork — but a conversion that did have to run can
     * hand its poster over instead of making the caller decode the file back.
     */
    val firstFrame: RgbaFrame? = null,
) {

    /** Writes the stored bytes to [destination], copying the source when nothing was converted. */
    fun writeTo(destination: File) {
        destination.parentFile?.mkdirs()
        val content = bytes
        if (content != null) {
            destination.writeBytes(content)
        } else {
            source.copyTo(destination, overwrite = true)
        }
    }
}

/**
 * Works out what an import stores, and describes the file it is storing.
 *
 * **An import keeps the bytes it was given.** It used to canonicalise on the way in — a still became
 * WebP, an animation became WebM (VP9 with alpha) — so that every later consumer could assume one
 * container per kind of sticker. That canonicalisation, not the copying, was the entire cost of an
 * import: measured on a OnePlus 8 Pro, a 512px 50-frame GIF spent 719ms encoding (2004ms before the
 * encoder was tuned) against 8-21ms to copy it and make a poster, and a 3000x4000 PNG spent 4390ms
 * on a lossless WebP nobody had asked for. Ten GIFs in one batch cost nine seconds of a progress bar
 * that should have been instant.
 *
 * The canonical container turned out not to be load-bearing. Every frame consumer already goes
 * through [openAnimatedFrames] or [decodeFirstFrame], which read GIF, animated WebP and WebM; the
 * grid hands the file to Coil, which decodes GIF and animated WebP natively; the exporter writes the
 * sticker's own bytes when it saves it back out; and [FillConverter] converts into whichever format
 * a fill asks for. What the library does still need is the small animated WebP a tile plays, and
 * that is built from whatever the original happens to be and cached ([AnimatedDisplayCopies]) — once,
 * lazily, off the import path.
 *
 * This file therefore no longer encodes anything. It classifies the bytes, reads the facts the
 * database wants (size, frame count, duration), and reports the extension to store under. Conversion
 * lives where it is asked for: [FillConverter] for a fill, [AnimatedDisplayCopies] for a tile.
 */
object MediaConverter {

    private const val TAG = "MoemoImport"

    /** Above this, animation facts are skipped rather than buffered. */
    private const val METADATA_MAX_BYTES = 32L * 1024 * 1024

    /** Fallback when nothing at all says what the bytes are; the import path's previous default. */
    private const val DEFAULT_MIME = "image/png"

    /**
     * The container a sticker can be stored in.
     *
     * Only [ORIGINAL] is reachable from an import now; [WEBP] and [WEBM] name what a fill produces
     * and are what the rest of the app calls the canonical containers.
     */
    enum class Target(val mimeType: String?, val extension: String?) {

        /** Animated: VP9 (libvpx) with alpha in WebM. Written by a fill, never by an import. */
        WEBM(MimeTypes.WEBM, "webm"),

        /** Still: WebP. Written by a fill, never by an import. */
        WEBP(MimeTypes.WEBP, "webp"),

        /** The source bytes, in the container they already have. What every import does. */
        ORIGINAL(null, null),
    }

    /**
     * What an import of [kind] is stored as: the source itself, always.
     *
     * [animated] and [webmSupported] stay in the signature because that is how a caller describes
     * the file it is importing, and because a future rule could care again. Today neither changes
     * the answer, and this function exists so "an import does not convert" is one line a test can
     * point at rather than the absence of code.
     */
    @Suppress("UNUSED_PARAMETER")
    fun decide(kind: String?, animated: Boolean, webmSupported: Boolean): Target = Target.ORIGINAL

    /**
     * True when the source itself is lossless, so a fill may encode it losslessly too.
     *
     * A JPEG/HEIC was already lossy; encoding its decoded pixels losslessly would only make the
     * file bigger without adding detail, so those get high-quality lossy instead.
     */
    fun isLosslessSource(kind: String?): Boolean = when (kind?.lowercase()) {
        "image/png", "image/bmp", "image/gif" -> true
        else -> false
    }

    /**
     * The extension a file is stored under.
     *
     * WebM and WebP keep their canonical extension whatever the picked file was called: the bytes
     * decide what the app reads, and a `.bin` sticker would be invisible to every extension-based
     * reader.
     */
    fun passthroughExtension(kind: String?, name: String): String = when (kind?.lowercase()) {
        MimeTypes.WEBM -> "webm"
        MimeTypes.WEBP -> "webp"
        "image/svg+xml" -> "svg"
        else -> MimeTypes.extFrom(name, kind)
    }

    /**
     * Describes the file an import is about to store, without converting it.
     *
     * [declaredMime] is what the picker or the file name claimed; the first bytes win whenever they
     * are recognisable, because a chat app can hand over a perfectly good picture with nothing in
     * its metadata saying what it is.
     *
     * The work here is what the database row needs and nothing more: a header sniff, a structural
     * walk of a GIF/WebP to count frames and add up their delays, and `BitmapFactory` bounds for
     * the size. No pixels are decoded and no encoder is started, which is what makes an import a
     * file copy again. Anything that cannot be read leaves the row's optional facts null and the
     * import still succeeds.
     */
    fun convert(source: File, declaredMime: String?, originalName: String): ImportMedia =
        runCatching { describe(source, declaredMime, originalName) }.getOrElse { error ->
            // A file the readers cannot make sense of still imports: a sticker with no dimensions is
            // recoverable, a lost import is not.
            Log.w(TAG, "describing " + source.name + " failed: " + error.message)
            val kind = runCatching { classify(source, declaredMime, originalName) }
                .getOrDefault(DEFAULT_MIME)
            ImportMedia(
                bytes = null,
                source = source,
                mimeType = kind,
                extension = passthroughExtension(kind, originalName),
                width = null,
                height = null,
                animated = false,
                frameCount = null,
                durationMs = null,
            )
        }

    /** [convert] without the safety net, so a failure is one `getOrElse` in the caller. */
    private fun describe(source: File, declaredMime: String?, originalName: String): ImportMedia {
        val kind = classify(source, declaredMime, originalName)
        // An animation says so in its own structure; nothing else has to be decoded to find out.
        val animation = when (kind) {
            "image/gif", "image/webp" -> animationInfoOrNull(source)
            else -> null
        }
        if (kind == MimeTypes.WEBM) {
            // A WebM is always a moving picture here, and its container carries the only metadata
            // there is. The decoder is opened for its header and closed again without decoding a
            // frame, which is microseconds.
            val info = WebmTranscoder.Decoder.open(source)?.use { it.info }
            return ImportMedia(
                bytes = null,
                source = source,
                mimeType = MimeTypes.WEBM,
                extension = passthroughExtension(kind, originalName),
                width = info?.width,
                height = info?.height,
                animated = true,
                frameCount = info?.frameCount,
                durationMs = info?.durationMs,
            )
        }
        val animated = animation != null && animation.frameCount > 1
        // Bounds only, never a full decode: a large photo must not be materialised just to learn its
        // size, and BitmapFactory answers null for the formats it cannot read (SVG, animated HEIC).
        val size = Thumbnailer.sourceSize(source)
        return ImportMedia(
            bytes = null,
            source = source,
            mimeType = kind,
            extension = passthroughExtension(kind, originalName),
            width = size?.width,
            height = size?.height,
            animated = animated,
            frameCount = if (animated) animation?.frameCount else null,
            durationMs = if (animated) animation?.durationMs else null,
        )
    }

    /** Sniffed bytes first, then what the picker declared, then the name, then the old default. */
    private fun classify(source: File, declaredMime: String?, originalName: String): String =
        MimeTypes.sniffMedia(source)
            ?: declaredMime?.lowercase()
            ?: MimeTypes.fromExtension(originalName)
            ?: DEFAULT_MIME

    /** Frame count and duration from a GIF/WebP's own structure; null when it is not one. */
    private fun animationInfoOrNull(source: File): AnimationInfo? {
        if (source.length() <= 0 || source.length() > METADATA_MAX_BYTES) return null
        return runCatching { animationInfo(source.readBytes()) }.getOrNull()
    }
}

// I have nothing but my burger and I want nothing more