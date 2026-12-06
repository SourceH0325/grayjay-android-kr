package com.futo.platformplayer.api.media

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.text.HtmlCompat
import com.futo.platformplayer.logging.Logger
import com.futo.platformplayer.states.StateApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Resolves original (untranslated) YouTube video titles via YouTube's oEmbed endpoint
 * and localized Korean YouTube channel names when the app is running in Korean locale
 * while the YouTube plugin requests hl=en for metadata parsing.
 */
object YouTubeTitleResolver {
    private const val TAG = "YouTubeTitleResolver"
    private const val CACHE_FILE_NAME = "yt_original_titles.json"
    private const val CHANNEL_CACHE_FILE_NAME = "yt_korean_channels.json"
    private const val MAX_DISK_CACHE_ENTRIES = 2000

    private val HANGUL_REGEX = Regex("[\uAC00-\uD7A3\u1100-\u11FF\u3130-\u318F]")
    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val OG_TITLE_REGEX = Regex("""<meta\s+property=["']og:title["']\s+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val OG_TITLE_REV_REGEX = Regex("""<meta\s+content=["']([^"']+)["']\s+property=["']og:title["']""", RegexOption.IGNORE_CASE)
    private val OG_DESC_REGEX = Regex("""<meta\s+property=["']og:description["']\s+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val OG_DESC_REV_REGEX = Regex("""<meta\s+content=["']([^"']+)["']\s+property=["']og:description["']""", RegexOption.IGNORE_CASE)
    private val KO_SUBS_REGEX = Regex("""구독자\s*([0-9,]+(?:\.[0-9]+)?)\s*(천|만|억)?명""")
    private val EN_SUBS_REGEX = Regex("""([0-9,]+(?:\.[0-9]+)?)\s*([KMB])?\s+subscribers""", RegexOption.IGNORE_CASE)
    private val HEADER_CONTENT_KO_SUBS_REGEX = Regex(""""content"\s*:\s*"구독자\s*([0-9,]+(?:\.[0-9]+)?)\s*(천|만|억)?명"""")
    private val HEADER_CONTENT_EN_SUBS_REGEX = Regex(""""content"\s*:\s*"([0-9,]+(?:\.[0-9]+)?)\s*([KMB])?\s+subscribers"""", RegexOption.IGNORE_CASE)
    private val SUBSCRIBER_COUNT_TEXT_KO_REGEX = Regex(""""subscriberCountText"\s*:\s*\{[^}]{0,200}?구독자\s*([0-9,]+(?:\.[0-9]+)?)\s*(천|만|억)?명""")
    private val SUBSCRIBER_COUNT_TEXT_EN_REGEX = Regex(""""subscriberCountText"\s*:\s*\{[^}]{0,200}?([0-9,]+(?:\.[0-9]+)?)\s*([KMB])?\s+subscribers""", RegexOption.IGNORE_CASE)
    private val RSS_AUTHOR_REGEX = Regex("""<author>\s*<name>([^<]+)</name>""", RegexOption.IGNORE_CASE)

    data class ChannelInfo(
        val name: String? = null,
        val description: String? = null,
        val subscribers: Long? = null
    )

    private val channelInfoCache = ConcurrentHashMap<String, ChannelInfo>()
    private val channelInfoInFlight = ConcurrentHashMap<String, Deferred<ChannelInfo?>>()
    private val channelSubscribersCache = ConcurrentHashMap<String, Long>()

    fun recordChannelSubscribers(channelUrl: String?, subscribers: Long?) {
        if (subscribers == null || subscribers <= 0L) return
        val key = normalizeChannelKey(channelUrl) ?: return
        channelSubscribersCache[key] = subscribers
    }

    fun getCachedChannelSubscribers(channelUrl: String?, urlAlternatives: List<String>? = null): Long? {
        normalizeChannelKey(channelUrl)?.let { channelSubscribersCache[it]?.let { subs -> return subs } }
        urlAlternatives?.forEach { alt ->
            normalizeChannelKey(alt)?.let { channelSubscribersCache[it]?.let { subs -> return subs } }
        }
        return null
    }

    private val chapterRendererSimpleRegex = Regex(""""chapterRenderer"\s*:\s*\{[^}]{0,300}?"title"\s*:\s*\{\s*"simpleText"\s*:\s*"((?:\\.|[^"\\])*)"\s*\}[^}]{0,200}?"timeRangeStartMillis"\s*:\s*(\d+)""")
    private val macroMarkerSimpleRegex = Regex(""""macroMarkersListItemRenderer"\s*:\s*\{[^}]{0,400}?"title"\s*:\s*\{\s*"simpleText"\s*:\s*"((?:\\.|[^"\\])*)"\s*\}[^}]{0,400}?"timeDescription"\s*:\s*\{\s*"simpleText"\s*:\s*"([0-9:]+)"\s*\}""")
    private val chaptersCache = ConcurrentHashMap<String, Map<Long, String>>()

    private fun unescapeJsonString(raw: String): String {
        return try {
            JSONObject("{\"v\":\"$raw\"}").getString("v").trim()
        } catch (_: Throwable) {
            raw.trim()
        }
    }

    private fun parseTimestampToSeconds(ts: String): Long? {
        val parts = ts.trim().split(":").mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> null
        }
    }

    private fun fetchKoreanChapters(videoId: String): Map<Long, String> {
        chaptersCache[videoId]?.let { return it }
        val result = linkedMapOf<Long, String>()
        try {
            val request = Request.Builder()
                .url("https://www.youtube.com/watch?v=$videoId&hl=ko")
                .header("Accept-Language", "ko-KR,ko;q=0.9")
                .header("Cookie", "PREF=hl=ko&gl=KR")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return emptyMap()
                val body = response.body?.string() ?: return emptyMap()
                for (m in chapterRendererSimpleRegex.findAll(body)) {
                    val title = unescapeJsonString(m.groupValues[1])
                    val startSec = (m.groupValues[2].toLongOrNull() ?: continue) / 1000L
                    if (title.isNotBlank() && !result.containsKey(startSec)) {
                        result[startSec] = title
                    }
                }
                if (result.isEmpty()) {
                    for (m in macroMarkerSimpleRegex.findAll(body)) {
                        val title = unescapeJsonString(m.groupValues[1])
                        val startSec = parseTimestampToSeconds(m.groupValues[2]) ?: continue
                        if (title.isNotBlank() && !result.containsKey(startSec)) {
                            result[startSec] = title
                        }
                    }
                }
            }
        } catch (ex: Throwable) {
            Logger.v(TAG, "Korean chapters lookup failed for $videoId: ${ex.message}")
        }
        if (result.isNotEmpty()) {
            chaptersCache[videoId] = result
        }
        return result
    }

    fun localizeChapters(
        videoUrl: String?,
        chapters: List<com.futo.platformplayer.api.media.models.chapters.IChapter>
    ): List<com.futo.platformplayer.api.media.models.chapters.IChapter> {
        if (!isKoreanLocale() || chapters.isEmpty()) return chapters
        val videoId = extractVideoId(videoUrl) ?: return chapters
        val hasNonKoreanNormalChapter = chapters.any {
            it.type == com.futo.platformplayer.api.media.models.chapters.ChapterType.NORMAL &&
                it.name.isNotBlank() && !containsHangul(it.name)
        }
        if (!hasNonKoreanNormalChapter) return chapters

        val koMap = fetchKoreanChapters(videoId)
        if (koMap.isEmpty()) return chapters

        return chapters.map { ch ->
            if (ch.type != com.futo.platformplayer.api.media.models.chapters.ChapterType.NORMAL) {
                ch
            } else {
                val sec = ch.timeStart.toLong()
                val koName = koMap[sec] ?: koMap[sec - 1] ?: koMap[sec + 1]
                if (!koName.isNullOrBlank()) {
                    com.futo.platformplayer.api.media.platforms.js.models.JSChapter(koName, ch.timeStart, ch.timeEnd, ch.type)
                } else {
                    ch
                }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val semaphore = Semaphore(6)

    private val titleCache = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap<String, Deferred<String?>>()
    private val diskLoaded = AtomicBoolean(false)
    private val saveScheduled = AtomicBoolean(false)

    private val channelNameCache = ConcurrentHashMap<String, String>()
    private val channelInFlight = ConcurrentHashMap<String, Deferred<String?>>()
    private val channelDiskLoaded = AtomicBoolean(false)
    private val channelSaveScheduled = AtomicBoolean(false)

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private fun isKoreanLocale(): Boolean = Locale.getDefault().language == "ko"

    private fun containsHangul(text: String): Boolean = HANGUL_REGEX.containsMatchIn(text)

    private fun isYouTubeUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase(Locale.US)
        return lower.contains("youtube.com/") || lower.contains("youtu.be/")
    }

    fun normalizeChannelKey(channelUrl: String?): String? {
        if (!isYouTubeUrl(channelUrl)) return null
        val httpUrl = channelUrl!!.toHttpUrlOrNull() ?: return null
        val segs = httpUrl.pathSegments.filter { it.isNotBlank() }
        if (segs.isEmpty()) return null
        return when {
            segs[0].startsWith("@") -> segs[0].lowercase(Locale.US)
            segs.size >= 2 && segs[0].lowercase(Locale.US) in listOf("channel", "c", "user") ->
                "${segs[0].lowercase(Locale.US)}/${segs[1]}"
            else -> null
        }
    }

    fun extractVideoId(url: String?, fallbackId: String? = null): String? {
        if (!isYouTubeUrl(url)) return null
        try {
            val uri = Uri.parse(url)
            val host = uri.host?.lowercase(Locale.US) ?: ""
            if (host == "youtu.be" || host.endsWith(".youtu.be")) {
                val seg = uri.pathSegments.firstOrNull()
                if (seg != null && VIDEO_ID_REGEX.matches(seg)) return seg
            } else if (host.contains("youtube.com")) {
                val vParam = uri.getQueryParameter("v")
                if (vParam != null && VIDEO_ID_REGEX.matches(vParam)) return vParam
                val segs = uri.pathSegments
                if (segs.size >= 2 && segs[0] in listOf("shorts", "live", "embed", "v")) {
                    if (VIDEO_ID_REGEX.matches(segs[1])) return segs[1]
                }
            }
        } catch (_: Throwable) {
            // Fall through to fallbackId
        }
        if (fallbackId != null && VIDEO_ID_REGEX.matches(fallbackId)) {
            return fallbackId
        }
        return null
    }

    private fun getCacheFile(fileName: String): File? {
        val dir = try {
            StateApp.instance.contextOrNull?.cacheDir
        } catch (_: Throwable) {
            null
        } ?: return null
        return File(dir, fileName)
    }

    private fun ensureDiskCacheLoaded() {
        if (!diskLoaded.compareAndSet(false, true)) return
        try {
            val file = getCacheFile(CACHE_FILE_NAME) ?: return
            if (!file.exists()) return
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = json.optString(k, "")
                if (k.isNotBlank() && v.isNotBlank()) {
                    titleCache.putIfAbsent(k, v)
                }
            }
        } catch (ex: Throwable) {
            Logger.w(TAG, "Failed to load YouTube title disk cache: ${ex.message}")
        }
    }

    private fun ensureChannelDiskCacheLoaded() {
        if (!channelDiskLoaded.compareAndSet(false, true)) return
        try {
            val file = getCacheFile(CHANNEL_CACHE_FILE_NAME) ?: return
            if (!file.exists()) return
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = json.optString(k, "")
                if (k.isNotBlank() && v.isNotBlank()) {
                    channelNameCache.putIfAbsent(k, v)
                }
            }
        } catch (ex: Throwable) {
            Logger.w(TAG, "Failed to load YouTube channel name disk cache: ${ex.message}")
        }
    }

    private fun scheduleDiskSave() {
        if (!saveScheduled.compareAndSet(false, true)) return
        scope.launch {
            try {
                kotlinx.coroutines.delay(2500)
                val file = getCacheFile(CACHE_FILE_NAME) ?: return@launch
                val snapshot = titleCache.entries.take(MAX_DISK_CACHE_ENTRIES)
                val json = JSONObject()
                for ((k, v) in snapshot) {
                    json.put(k, v)
                }
                val tmp = File(file.parentFile, "$CACHE_FILE_NAME.tmp")
                tmp.writeText(json.toString(), Charsets.UTF_8)
                tmp.renameTo(file)
            } catch (ex: Throwable) {
                Logger.w(TAG, "Failed to save YouTube title disk cache: ${ex.message}")
            } finally {
                saveScheduled.set(false)
            }
        }
    }

    private fun scheduleChannelDiskSave() {
        if (!channelSaveScheduled.compareAndSet(false, true)) return
        scope.launch {
            try {
                kotlinx.coroutines.delay(2500)
                val file = getCacheFile(CHANNEL_CACHE_FILE_NAME) ?: return@launch
                val snapshot = channelNameCache.entries.take(MAX_DISK_CACHE_ENTRIES)
                val json = JSONObject()
                for ((k, v) in snapshot) {
                    json.put(k, v)
                }
                val tmp = File(file.parentFile, "$CHANNEL_CACHE_FILE_NAME.tmp")
                tmp.writeText(json.toString(), Charsets.UTF_8)
                tmp.renameTo(file)
            } catch (ex: Throwable) {
                Logger.w(TAG, "Failed to save YouTube channel name disk cache: ${ex.message}")
            } finally {
                channelSaveScheduled.set(false)
            }
        }
    }

    /**
     * Synchronously returns the cached original video title if available, otherwise returns [currentTitle].
     */
    fun getCachedOrOriginal(url: String?, fallbackId: String?, currentTitle: String): String {
        if (!isKoreanLocale() || currentTitle.isBlank() || containsHangul(currentTitle)) {
            return currentTitle
        }
        val videoId = extractVideoId(url, fallbackId) ?: return currentTitle
        ensureDiskCacheLoaded()
        return titleCache[videoId] ?: currentTitle
    }

    /**
     * Synchronously resolves the original video title on a background thread (with short timeout).
     * Do NOT call on the main thread.
     */
    fun resolveBlocking(url: String?, fallbackId: String?, currentTitle: String): String {
        if (!isKoreanLocale() || currentTitle.isBlank() || containsHangul(currentTitle)) {
            return currentTitle
        }
        val videoId = extractVideoId(url, fallbackId) ?: return currentTitle
        ensureDiskCacheLoaded()
        titleCache[videoId]?.let { return it }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return currentTitle
        }
        val fetched = fetchOriginalTitle(videoId)
        if (!fetched.isNullOrBlank()) {
            titleCache[videoId] = fetched
            scheduleDiskSave()
            return fetched
        }
        return currentTitle
    }

    /**
     * Asynchronously resolves the original YouTube video title and invokes [onResolved] on the main thread
     * if a different title is found.
     */
    fun resolveAsync(
        url: String?,
        fallbackId: String?,
        currentTitle: String,
        onResolved: (String) -> Unit
    ) {
        if (!isKoreanLocale() || currentTitle.isBlank() || containsHangul(currentTitle)) {
            return
        }
        val videoId = extractVideoId(url, fallbackId) ?: return
        ensureDiskCacheLoaded()
        val cached = titleCache[videoId]
        if (cached != null) {
            if (cached != currentTitle) {
                mainHandler.post { onResolved(cached) }
            }
            return
        }

        val deferred = inFlight.computeIfAbsent(videoId) {
            scope.async {
                try {
                    semaphore.withPermit {
                        fetchOriginalTitle(videoId)
                    }
                } finally {
                    inFlight.remove(videoId)
                }
            }
        }

        scope.launch {
            val resolved = try {
                deferred.await()
            } catch (_: Throwable) {
                null
            }
            if (!resolved.isNullOrBlank()) {
                titleCache[videoId] = resolved
                scheduleDiskSave()
                if (resolved != currentTitle) {
                    mainHandler.post { onResolved(resolved) }
                }
            } else {
                titleCache.putIfAbsent(videoId, currentTitle)
            }
        }
    }

    /**
     * Synchronously returns the cached Korean channel name if available, otherwise returns [currentName].
     */
    fun getCachedChannelNameOrOriginal(channelUrl: String?, currentName: String): String {
        if (!isKoreanLocale() || currentName.isBlank() || containsHangul(currentName)) {
            return currentName
        }
        val key = normalizeChannelKey(channelUrl) ?: return currentName
        ensureChannelDiskCacheLoaded()
        return channelNameCache[key] ?: currentName
    }

    /**
     * Asynchronously resolves the Korean/original YouTube channel name and invokes [onResolved]
     * on the main thread if a different name is found.
     */
    fun resolveChannelNameAsync(
        channelUrl: String?,
        currentName: String,
        onResolved: (String) -> Unit
    ) {
        if (!isKoreanLocale() || currentName.isBlank() || containsHangul(currentName)) {
            return
        }
        val key = normalizeChannelKey(channelUrl) ?: return
        ensureChannelDiskCacheLoaded()
        val cached = channelNameCache[key]
        if (cached != null) {
            if (cached != currentName) {
                mainHandler.post { onResolved(cached) }
            }
            return
        }

        val deferred = channelInFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    semaphore.withPermit {
                        fetchKoreanChannelName(key)
                    }
                } finally {
                    channelInFlight.remove(key)
                }
            }
        }

        scope.launch {
            val resolved = try {
                deferred.await()
            } catch (_: Throwable) {
                null
            }
            if (!resolved.isNullOrBlank()) {
                channelNameCache[key] = resolved
                scheduleChannelDiskSave()
                if (resolved != currentName) {
                    mainHandler.post { onResolved(resolved) }
                }
            } else {
                channelNameCache.putIfAbsent(key, currentName)
            }
        }
    }

    /**
     * Asynchronously resolves Korean channel name, description, and fallback subscriber count
     * from YouTube's ?hl=ko channel page.
     */
    fun resolveChannelInfoAsync(
        channelUrl: String?,
        currentName: String,
        currentDescription: String?,
        currentSubscribers: Long,
        onResolved: (ChannelInfo) -> Unit
    ) {
        if (!isKoreanLocale()) return
        val needsName = currentName.isNotBlank() && !containsHangul(currentName)
        val needsDesc = !currentDescription.isNullOrBlank() && !containsHangul(currentDescription)
        val key = normalizeChannelKey(channelUrl) ?: return
        val needsSubs = channelSubscribersCache[key] == null
        if (!needsName && !needsDesc && !needsSubs) return

        val cached = channelInfoCache[key]
        if (cached != null) {
            mainHandler.post { onResolved(cached) }
            return
        }

        val deferred = channelInfoInFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    semaphore.withPermit {
                        fetchKoreanChannelInfo(key)
                    }
                } finally {
                    channelInfoInFlight.remove(key)
                }
            }
        }

        scope.launch {
            val resolved = try {
                deferred.await()
            } catch (_: Throwable) {
                null
            }
            if (resolved != null) {
                channelInfoCache[key] = resolved
                if (!resolved.name.isNullOrBlank()) {
                    ensureChannelDiskCacheLoaded()
                    channelNameCache[key] = resolved.name
                    scheduleChannelDiskSave()
                }
                mainHandler.post { onResolved(resolved) }
            }
        }
    }

    private fun parseKoSubsMatch(match: MatchResult?): Long? {
        if (match == null) return null
        val num = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val mult = when (match.groupValues[2]) {
            "천" -> 1_000.0
            "만" -> 10_000.0
            "억" -> 100_000_000.0
            else -> 1.0
        }
        val res = (num * mult).toLong()
        return if (res > 0L) res else null
    }

    private fun parseEnSubsMatch(match: MatchResult?): Long? {
        if (match == null) return null
        val num = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val mult = when (match.groupValues[2].uppercase(Locale.US)) {
            "K" -> 1_000.0
            "M" -> 1_000_000.0
            "B" -> 1_000_000_000.0
            else -> 1.0
        }
        val res = (num * mult).toLong()
        return if (res > 0L) res else null
    }

    private fun parseSubscribersCount(html: String): Long? {
        // 1. Anchor to the channel's own pageHeaderViewModel / contentMetadataViewModel
        val headerIdx = html.indexOf("\"pageHeaderViewModel\"").let {
            if (it >= 0) it else html.indexOf("\"contentMetadataViewModel\"")
        }
        if (headerIdx >= 0) {
            val headerSlice = html.substring(headerIdx, (headerIdx + 8000).coerceAtMost(html.length))
            parseKoSubsMatch(HEADER_CONTENT_KO_SUBS_REGEX.find(headerSlice))?.let { return it }
            parseEnSubsMatch(HEADER_CONTENT_EN_SUBS_REGEX.find(headerSlice))?.let { return it }
        }
        // 2. Anchor to legacy c4TabbedHeaderRenderer.subscriberCountText
        val c4Idx = html.indexOf("\"c4TabbedHeaderRenderer\"")
        if (c4Idx >= 0) {
            val c4Slice = html.substring(c4Idx, (c4Idx + 8000).coerceAtMost(html.length))
            parseKoSubsMatch(SUBSCRIBER_COUNT_TEXT_KO_REGEX.find(c4Slice))?.let { return it }
            parseEnSubsMatch(SUBSCRIBER_COUNT_TEXT_EN_REGEX.find(c4Slice))?.let { return it }
        }
        // 3. Fallback to subscriberCountText anywhere in header
        parseKoSubsMatch(SUBSCRIBER_COUNT_TEXT_KO_REGEX.find(html))?.let { return it }
        parseEnSubsMatch(SUBSCRIBER_COUNT_TEXT_EN_REGEX.find(html))?.let { return it }
        // 4. Last-resort unanchored fallback
        parseKoSubsMatch(KO_SUBS_REGEX.find(html))?.let { return it }
        parseEnSubsMatch(EN_SUBS_REGEX.find(html))?.let { return it }
        return null
    }

    private fun fetchKoreanChannelInfo(channelKey: String): ChannelInfo? {
        return try {
            val url = "https://www.youtube.com/$channelKey?hl=ko"
            val request = Request.Builder()
                .url(url)
                .header("Accept-Language", "ko-KR,ko;q=0.9")
                .header("Cookie", "PREF=hl=ko&gl=KR")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                val nameMatch = OG_TITLE_REGEX.find(body) ?: OG_TITLE_REV_REGEX.find(body)
                val name = nameMatch?.groupValues?.getOrNull(1)?.let {
                    HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()
                }?.takeIf { it.isNotBlank() && !it.equals("YouTube", ignoreCase = true) }

                val descMatch = OG_DESC_REGEX.find(body) ?: OG_DESC_REV_REGEX.find(body)
                val desc = descMatch?.groupValues?.getOrNull(1)?.let {
                    HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()
                }?.takeIf { it.isNotBlank() }

                val subs = parseSubscribersCount(body)
                ChannelInfo(name = name, description = desc, subscribers = subs)
            }
        } catch (ex: Throwable) {
            Logger.v(TAG, "Channel info lookup failed for $channelKey: ${ex.message}")
            null
        }
    }

    private fun fetchOriginalTitle(videoId: String): String? {
        return try {
            val watchUrl = URLEncoder.encode("https://www.youtube.com/watch?v=$videoId", "UTF-8")
            val oembedUrl = "https://www.youtube.com/oembed?url=$watchUrl&format=json"
            val request = Request.Builder()
                .url(oembedUrl)
                .header("Accept-Language", "ko-KR,ko;q=0.9")
                .header("Accept", "application/json")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                val json = JSONObject(body)
                val authorName = json.optString("author_name", "").trim()
                val authorUrl = json.optString("author_url", "").trim()
                if (authorName.isNotBlank() && authorUrl.isNotBlank()) {
                    normalizeChannelKey(authorUrl)?.let { chKey ->
                        ensureChannelDiskCacheLoaded()
                        channelNameCache[chKey] = authorName
                        scheduleChannelDiskSave()
                    }
                }
                val title = json.optString("title", "").trim()
                title.ifBlank { null }
            }
        } catch (ex: Throwable) {
            Logger.v(TAG, "oEmbed lookup failed for $videoId: ${ex.message}")
            null
        }
    }

    private fun fetchKoreanChannelName(channelKey: String): String? {
        // 1. Try YouTube RSS feed first for UC channel IDs (very fast & small ~10KB XML)
        if (channelKey.startsWith("channel/UC")) {
            val channelId = channelKey.removePrefix("channel/")
            try {
                val rssReq = Request.Builder()
                    .url("https://www.youtube.com/feeds/videos.xml?channel_id=$channelId")
                    .header("Accept-Language", "ko-KR,ko;q=0.9")
                    .build()
                httpClient.newCall(rssReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val xml = resp.body?.string() ?: ""
                        val match = RSS_AUTHOR_REGEX.find(xml)
                        val name = match?.groupValues?.getOrNull(1)?.let {
                            HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()
                        }
                        if (!name.isNullOrBlank() && containsHangul(name)) {
                            return name
                        }
                    }
                }
            } catch (_: Throwable) {
                // Fall through to og:title lookup
            }
        }

        // 2. Fetch channel page head with ?hl=ko and extract og:title (read max 48KB)
        return try {
            val url = "https://www.youtube.com/$channelKey?hl=ko"
            val request = Request.Builder()
                .url(url)
                .header("Accept-Language", "ko-KR,ko;q=0.9")
                .header("Cookie", "PREF=hl=ko&gl=KR")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val source = response.body?.source() ?: return null
                val buffer = okio.Buffer()
                var totalRead = 0L
                val maxBytes = 48 * 1024L
                while (totalRead < maxBytes) {
                    val read = source.read(buffer, 8192L)
                    if (read == -1L) break
                    totalRead += read
                    val head = buffer.clone().readUtf8()
                    val match = OG_TITLE_REGEX.find(head) ?: OG_TITLE_REV_REGEX.find(head)
                    if (match != null) {
                        val raw = match.groupValues[1]
                        val decoded = HtmlCompat.fromHtml(raw, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()
                        if (decoded.isNotBlank() && !decoded.equals("YouTube", ignoreCase = true)) {
                            return decoded
                        }
                    }
                }
                null
            }
        } catch (ex: Throwable) {
            Logger.v(TAG, "Channel name lookup failed for $channelKey: ${ex.message}")
            null
        }
    }
}
