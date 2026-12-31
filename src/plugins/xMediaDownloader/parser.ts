// Twitter / X post URL recognizer and media scanner (FxTwitter primary + VxTwitter fallback),
// modeled after GifNom's media scanning workflow.

export type XMediaKind = "photo" | "gif" | "video";

export interface XVideoVariant {
  label: string;
  url: string;
  width?: number;
  height?: number;
  bitrate?: number;
}

export interface XMediaItem {
  id: string;
  kind: XMediaKind;
  thumbnailUrl: string;
  downloadUrl: string;
  width: number;
  height: number;
  durationSec?: number;
  variants: XVideoVariant[];
  suggestedFilename: string;
}

export interface XRelatedPost {
  url: string;
  authorName: string;
  authorHandle: string;
  text: string;
  hasMedia: boolean;
}

export interface ScannedXPost {
  tweetId: string;
  url: string;
  authorName: string;
  authorHandle: string;
  authorAvatar?: string;
  text: string;
  createdAt?: string;
  media: XMediaItem[];
  quotedPost?: XRelatedPost;
  parentPostUrl?: string;
}

export type ExtractedXLink =
  | {
      kind: "status";
      url: string;
      screenName: string;
      tweetId: string;
    }
  | {
      kind: "short";
      url: string;
    };

const HTTPS_PREFIX = "https:" + "//";
const FX_API_HOST = "api.fxtwitter.com";
const VX_API_HOST = "api.vxtwitter.com";

const X_HOSTS = new Set([
  "x.com",
  "www.x.com",
  "mobile.x.com",
  "twitter.com",
  "www.twitter.com",
  "mobile.twitter.com",
  "fxtwitter.com",
  "www.fxtwitter.com",
  "vxtwitter.com",
  "www.vxtwitter.com",
  "fixupx.com",
  "www.fixupx.com",
  "fixvx.com",
  "www.fixvx.com",
]);

const URL_RE = /https?:\/\/[^\s<>"'`]+/gi;

function trimTrailingPunctuation(raw: string): string {
  return raw.replace(/[)\]}>,.;!?'"，。！？；：）】》]+$/g, "");
}

function buildStatusUrl(screenName: string, tweetId: string): string {
  return `${HTTPS_PREFIX}x.com/${screenName}/status/${tweetId}`;
}

function parseStatusFromUrl(rawUrl: string): ExtractedXLink | null {
  const cleaned = trimTrailingPunctuation(rawUrl.trim());
  if (!cleaned) return null;
  let parsed: URL;
  try {
    parsed = new URL(cleaned);
  } catch {
    return null;
  }
  const host = parsed.hostname.toLowerCase();
  if (host === "t.co" || host === "www.t.co") {
    const slug = parsed.pathname.replace(/^\/+/, "");
    if (slug.length >= 4) {
      return { kind: "short", url: `${HTTPS_PREFIX}t.co/${slug.split("/")[0]}` };
    }
    return null;
  }
  if (!X_HOSTS.has(host)) return null;

  const segments = parsed.pathname.split("/").filter(Boolean);
  for (let i = 0; i < segments.length - 1; i++) {
    const seg = segments[i].toLowerCase();
    if (seg === "status" || seg === "statuses") {
      const id = segments[i + 1];
      if (/^\d{5,25}$/.test(id)) {
        const screenName = i >= 1 && segments[0].toLowerCase() !== "i" ? segments[0] : "i";
        return {
          kind: "status",
          url: buildStatusUrl(screenName, id),
          screenName,
          tweetId: id,
        };
      }
    }
  }
  return null;
}

/**
 * Extracts a Twitter / X post link (or `t.co` short link) from arbitrary pasted or shared text.
 */
export function extractXStatusUrl(input: string): ExtractedXLink | null {
  const trimmed = input.trim();
  if (!trimmed) return null;

  if (/^(?:(?:www|mobile)\.)?(?:x|twitter|fxtwitter|vxtwitter|fixupx|fixvx)\.com\//i.test(trimmed)) {
    const direct = parseStatusFromUrl(`${HTTPS_PREFIX}${trimmed.split(/\s+/)[0]}`);
    if (direct) return direct;
  }

  const matches = trimmed.match(URL_RE);
  if (!matches) return null;

  let shortCandidate: ExtractedXLink | null = null;
  for (const candidate of matches) {
    const parsed = parseStatusFromUrl(candidate);
    if (!parsed) continue;
    if (parsed.kind === "status") {
      return parsed;
    }
    if (!shortCandidate) {
      shortCandidate = parsed;
    }
  }
  return shortCandidate;
}

/** Resolves a `t.co` short link to its destination Twitter/X status URL. */
export async function resolveShortXUrl(shortUrl: string): Promise<ExtractedXLink | null> {
  try {
    const res = await fetch(shortUrl, { redirect: "follow" });
    if (res.url) {
      const fromFinal = parseStatusFromUrl(res.url);
      if (fromFinal && fromFinal.kind === "status") {
        return fromFinal;
      }
    }
    const html = await res.text();
    const fromBody = extractXStatusUrl(html);
    if (fromBody && fromBody.kind === "status") {
      return fromBody;
    }
  } catch {
    // Fall through to null
  }
  return null;
}

function upgradeTwitterImageToOrig(url: string): string {
  try {
    const u = new URL(url);
    if (u.hostname.endsWith("twimg.com")) {
      if (u.searchParams.has("name")) {
        u.searchParams.set("name", "orig");
        return u.toString();
      }
      if (!u.pathname.includes(":")) {
        u.searchParams.set("name", "orig");
        return u.toString();
      }
    }
  } catch {
    // keep original
  }
  return url;
}

function imageExtFromUrl(url: string): string {
  try {
    const u = new URL(url);
    const fmt = u.searchParams.get("format")?.toLowerCase();
    if (fmt && /^(png|jpg|jpeg|webp|gif)$/.test(fmt)) {
      return fmt === "jpeg" ? "jpg" : fmt;
    }
    const m = u.pathname.match(/\.([a-z0-9]{2,5})(?::[a-z]+)?$/i);
    if (m) {
      const ext = m[1].toLowerCase();
      return ext === "jpeg" ? "jpg" : ext;
    }
  } catch {
    // ignore
  }
  return "jpg";
}

function variantLabel(width?: number, height?: number, bitrate?: number, idx = 0): string {
  if (width && height) {
    const shortSide = Math.min(width, height);
    return `${shortSide}p (${width}×${height})`;
  }
  if (bitrate && bitrate > 0) {
    return `${Math.round(bitrate / 1000)} kbps`;
  }
  return `MP4 #${idx + 1}`;
}

function parseResolutionFromUrl(url: string): { width?: number; height?: number } {
  const m = url.match(/\/(\d{2,4})x(\d{2,4})\//);
  if (!m) return {};
  return { width: Number(m[1]), height: Number(m[2]) };
}

function buildFilename(handle: string, tweetId: string, index: number, ext: string): string {
  const cleanHandle = handle.replace(/[^a-zA-Z0-9_]/g, "").slice(0, 24) || "x";
  return `x_${cleanHandle}_${tweetId}_${index + 1}.${ext}`;
}

interface FxTweetObject {
  id?: string;
  url?: string;
  text?: string;
  created_at?: string;
  replying_to?: string | null;
  replying_to_status?: string | null;
  author?: {
    name?: string;
    screen_name?: string;
    avatar_url?: string;
  };
  media?: {
    all?: FxMediaEntry[];
    photos?: FxMediaEntry[];
    videos?: FxMediaEntry[];
  };
  quote?: FxTweetObject | null;
}

interface FxMediaEntry {
  type?: string;
  url?: string;
  thumbnail_url?: string;
  width?: number;
  height?: number;
  duration?: number;
  format?: string;
  variants?: Array<{
    content_type?: string;
    url?: string;
    bitrate?: number;
  }>;
  formats?: Array<{
    container?: string;
    codec?: string;
    url?: string;
    bitrate?: number;
    width?: number;
    height?: number;
  }>;
}

function parseFxTweet(tweet: FxTweetObject, fallbackScreenName: string, fallbackId: string): ScannedXPost {
  const tweetId = String(tweet.id ?? fallbackId);
  const handle = tweet.author?.screen_name || fallbackScreenName || "i";
  const authorName = tweet.author?.name || `@${handle}`;
  const mediaList: XMediaItem[] = [];

  const rawEntries: FxMediaEntry[] = [];
  if (Array.isArray(tweet.media?.all) && tweet.media.all.length > 0) {
    rawEntries.push(...tweet.media.all);
  } else {
    if (Array.isArray(tweet.media?.photos)) rawEntries.push(...tweet.media.photos);
    if (Array.isArray(tweet.media?.videos)) rawEntries.push(...tweet.media.videos);
  }

  rawEntries.forEach((entry, idx) => {
    const type = (entry.type || "").toLowerCase();
    const width = Number(entry.width || 0);
    const height = Number(entry.height || 0);

    if (type === "photo" || (!type && entry.url && !entry.variants)) {
      const rawUrl = entry.url || entry.thumbnail_url || "";
      if (!rawUrl) return;
      const origUrl = upgradeTwitterImageToOrig(rawUrl);
      const ext = imageExtFromUrl(origUrl);
      mediaList.push({
        id: `${tweetId}_p_${idx}`,
        kind: "photo",
        thumbnailUrl: rawUrl,
        downloadUrl: origUrl,
        width,
        height,
        variants: [],
        suggestedFilename: buildFilename(handle, tweetId, idx, ext),
      });
      return;
    }

    if (type === "gif" || type === "animated_gif" || type === "video") {
      const kind: XMediaKind = type === "video" ? "video" : "gif";
      const isDirectMp4Url = (u: string): boolean => !/\.m3u8(\?|$)/i.test(u);
      const fromVariants = (entry.variants ?? [])
        .filter((v) => v.url && isDirectMp4Url(v.url) && (!v.content_type || v.content_type.includes("mp4")))
        .map((v) => ({
          url: v.url!,
          bitrate: v.bitrate,
          width: undefined as number | undefined,
          height: undefined as number | undefined,
        }));
      const fromFormats = (entry.formats ?? [])
        .filter((f) => f.url && isDirectMp4Url(f.url) && (!f.container || f.container.toLowerCase() === "mp4"))
        .map((f) => ({
          url: f.url!,
          bitrate: f.bitrate,
          width: f.width,
          height: f.height,
        }));
      const rawPool = fromVariants.length > 0 ? fromVariants : fromFormats;
      const seenUrls = new Set<string>();
      const mp4Variants: XVideoVariant[] = rawPool
        .filter((v) => {
          if (seenUrls.has(v.url)) return false;
          seenUrls.add(v.url);
          return true;
        })
        .sort((a, b) => (b.bitrate ?? 0) - (a.bitrate ?? 0))
        .map((v, vIdx) => {
          const dims = parseResolutionFromUrl(v.url);
          const w = v.width ?? dims.width ?? (width || undefined);
          const h = v.height ?? dims.height ?? (height || undefined);
          return {
            label: variantLabel(w, h, v.bitrate, vIdx),
            url: v.url,
            width: w,
            height: h,
            bitrate: v.bitrate,
          };
        });

      const primaryUrl = mp4Variants[0]?.url || entry.url || "";
      if (!primaryUrl) return;
      if (mp4Variants.length === 0) {
        mp4Variants.push({
          label: variantLabel(width, height, undefined, 0),
          url: primaryUrl,
          width: width || undefined,
          height: height || undefined,
        });
      }

      mediaList.push({
        id: `${tweetId}_v_${idx}`,
        kind,
        thumbnailUrl: entry.thumbnail_url || primaryUrl,
        downloadUrl: primaryUrl,
        width,
        height,
        durationSec: typeof entry.duration === "number" ? entry.duration : undefined,
        variants: mp4Variants,
        suggestedFilename: buildFilename(handle, tweetId, idx, "mp4"),
      });
    }
  });

  let quotedPost: XRelatedPost | undefined;
  if (tweet.quote && tweet.quote.id) {
    const qHandle = tweet.quote.author?.screen_name || "i";
    const qMediaCount =
      (tweet.quote.media?.all?.length ?? 0)
      + (tweet.quote.media?.photos?.length ?? 0)
      + (tweet.quote.media?.videos?.length ?? 0);
    quotedPost = {
      url: tweet.quote.url || buildStatusUrl(qHandle, String(tweet.quote.id)),
      authorName: tweet.quote.author?.name || `@${qHandle}`,
      authorHandle: qHandle,
      text: (tweet.quote.text || "").trim(),
      hasMedia: qMediaCount > 0,
    };
  }

  let parentPostUrl: string | undefined;
  if (tweet.replying_to_status) {
    const parentHandle = tweet.replying_to || "i";
    parentPostUrl = buildStatusUrl(parentHandle, tweet.replying_to_status);
  }

  return {
    tweetId,
    url: tweet.url || buildStatusUrl(handle, tweetId),
    authorName,
    authorHandle: handle,
    authorAvatar: tweet.author?.avatar_url,
    text: (tweet.text || "").trim(),
    createdAt: tweet.created_at,
    media: mediaList,
    quotedPost,
    parentPostUrl,
  };
}

interface VxTweetResponse {
  tweetID?: string;
  tweetURL?: string;
  user_name?: string;
  user_screen_name?: string;
  user_profile_image_url?: string;
  text?: string;
  date?: string;
  media_extended?: Array<{
    type?: string;
    url?: string;
    thumbnail_url?: string;
    size?: { width?: number; height?: number };
    duration_millis?: number;
  }>;
  qrtURL?: string | null;
}

function parseVxTweet(data: VxTweetResponse, fallbackScreenName: string, fallbackId: string): ScannedXPost {
  const tweetId = String(data.tweetID ?? fallbackId);
  const handle = data.user_screen_name || fallbackScreenName || "i";
  const mediaList: XMediaItem[] = [];

  (data.media_extended ?? []).forEach((entry, idx) => {
    const type = (entry.type || "").toLowerCase();
    const width = Number(entry.size?.width || 0);
    const height = Number(entry.size?.height || 0);
    const url = entry.url || "";
    if (!url) return;

    if (type === "image" || type === "photo") {
      const origUrl = upgradeTwitterImageToOrig(url);
      mediaList.push({
        id: `${tweetId}_p_${idx}`,
        kind: "photo",
        thumbnailUrl: entry.thumbnail_url || url,
        downloadUrl: origUrl,
        width,
        height,
        variants: [],
        suggestedFilename: buildFilename(handle, tweetId, idx, imageExtFromUrl(origUrl)),
      });
    } else if (type === "gif" || type === "video") {
      const kind: XMediaKind = type === "gif" ? "gif" : "video";
      mediaList.push({
        id: `${tweetId}_v_${idx}`,
        kind,
        thumbnailUrl: entry.thumbnail_url || url,
        downloadUrl: url,
        width,
        height,
        durationSec:
          typeof entry.duration_millis === "number" ? entry.duration_millis / 1000 : undefined,
        variants: [
          {
            label: variantLabel(width, height, undefined, 0),
            url,
            width: width || undefined,
            height: height || undefined,
          },
        ],
        suggestedFilename: buildFilename(handle, tweetId, idx, "mp4"),
      });
    }
  });

  const quotedPost: XRelatedPost | undefined = data.qrtURL
    ? {
        url: data.qrtURL,
        authorName: "Quoted post",
        authorHandle: "x",
        text: data.qrtURL,
        hasMedia: true,
      }
    : undefined;

  return {
    tweetId,
    url: data.tweetURL || buildStatusUrl(handle, tweetId),
    authorName: data.user_name || `@${handle}`,
    authorHandle: handle,
    authorAvatar: data.user_profile_image_url,
    text: (data.text || "").trim(),
    createdAt: data.date,
    media: mediaList,
    quotedPost,
  };
}

/**
 * Scans a Twitter/X post URL via FxTwitter API (with VxTwitter fallback) and returns
 * normalized post metadata + downloadable photos, GIFs, and video variants.
 */
export async function scanXPost(rawInput: string): Promise<ScannedXPost> {
  let extracted = extractXStatusUrl(rawInput);
  if (!extracted) {
    throw new Error("INVALID_X_URL");
  }
  if (extracted.kind === "short") {
    const resolved = await resolveShortXUrl(extracted.url);
    if (!resolved || resolved.kind !== "status") {
      throw new Error("INVALID_X_URL");
    }
    extracted = resolved;
  }

  const { screenName, tweetId } = extracted;
  const fxUrl = `${HTTPS_PREFIX}${FX_API_HOST}/${encodeURIComponent(screenName)}/status/${encodeURIComponent(tweetId)}`;

  let lastError: string | null = null;
  try {
    const res = await fetch(fxUrl, {
      headers: { Accept: "application/json" },
    });
    if (res.ok) {
      const json = (await res.json()) as { code?: number; message?: string; tweet?: FxTweetObject };
      if (json.tweet) {
        return parseFxTweet(json.tweet, screenName, tweetId);
      }
      lastError = json.message || `HTTP ${res.status}`;
    } else {
      lastError = `HTTP ${res.status}`;
    }
  } catch (err) {
    lastError = err instanceof Error ? err.message : String(err);
  }

  // Fallback to VxTwitter public API
  const vxUrl = `${HTTPS_PREFIX}${VX_API_HOST}/${encodeURIComponent(screenName)}/status/${encodeURIComponent(tweetId)}`;
  try {
    const res = await fetch(vxUrl, {
      headers: { Accept: "application/json" },
    });
    if (res.ok) {
      const json = (await res.json()) as VxTweetResponse;
      if (json.tweetID || json.media_extended) {
        return parseVxTweet(json, screenName, tweetId);
      }
    }
    lastError = `HTTP ${res.status}`;
  } catch (err) {
    lastError = err instanceof Error ? err.message : String(err);
  }

  throw new Error(lastError || "SCAN_FAILED");
}

const B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
const B64_PAIR: string[] = (() => {
  const table = new Array<string>(4096);
  for (let i = 0; i < 64; i++) {
    const ci = B64_CHARS[i];
    const base = i << 6;
    for (let j = 0; j < 64; j++) {
      table[base | j] = ci + B64_CHARS[j];
    }
  }
  return table;
})();

/** Encodes a `Uint8Array` to standard Base64 rapidly in QuickJS using a 12-bit 2-char lookup table. */
export function uint8ArrayToBase64(bytes: Uint8Array): string {
  const len = bytes.length;
  if (len === 0) return "";
  const fullTriplets = (len / 3) | 0;
  const rem = len - fullTriplets * 3;
  const out = new Array<string>(fullTriplets * 2 + (rem > 0 ? 1 : 0));
  let i = 0;
  let o = 0;
  const end = fullTriplets * 3;
  while (i < end) {
    const n = (bytes[i] << 16) | (bytes[i + 1] << 8) | bytes[i + 2];
    out[o++] = B64_PAIR[(n >>> 12) & 4095];
    out[o++] = B64_PAIR[n & 4095];
    i += 3;
  }
  if (rem === 1) {
    const n = bytes[i] << 4;
    out[o] = B64_PAIR[n & 4095] + "==";
  } else if (rem === 2) {
    const n = (bytes[i] << 10) | (bytes[i + 1] << 2);
    out[o] = B64_PAIR[(n >>> 6) & 4095] + B64_CHARS[n & 63] + "=";
  }
  return out.join("");
}

/** Downloads a remote media URL and returns Base64 bytes ready for native Rust import/save. */
export async function fetchMediaAsBase64(
  url: string,
): Promise<{ base64: string; byteLength: number; contentType: string }> {
  const res = await fetch(url);
  if (!res.ok) {
    throw new Error(`HTTP ${res.status}`);
  }
  const buf = await res.arrayBuffer();
  const bytes = new Uint8Array(buf);
  return {
    base64: uint8ArrayToBase64(bytes),
    byteLength: bytes.byteLength,
    contentType: res.headers.get("content-type") || "",
  };
}
