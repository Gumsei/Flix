package com.flixgaze

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

class FlixGazeProvider : MainAPI() {
    override var mainUrl = "https://www.flixgaze.com"
    override var name = "FlixGaze"
    override val hasMainPage = true
    override var lang = "en"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val userAgent =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val defaultHeaders = mapOf(
        "User-Agent" to userAgent,
        "Referer" to "$mainUrl/"
    )

    override val mainPage = mainPageOf(
        "" to "Latest",
        "movie" to "Movies",
        "movies-2026" to "Movies 2026",
        "movies-2025" to "Movies 2025",
        "movies-2024" to "Movies 2024",
        "tv-series" to "TV Series"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = when {
            request.data.isEmpty() && page == 1 -> "$mainUrl/"
            request.data.isEmpty() -> "$mainUrl/page/$page"
            page == 1 -> "$mainUrl/${request.data}"
            else -> "$mainUrl/${request.data}/page/$page"
        }

        val doc = app.get(url, headers = defaultHeaders).document
        val isTvIndex = request.data == "tv-series"
        val items = parseCards(doc, isTvIndex)
        val hasNext = doc.selectFirst("a.next, a.next.page-numbers, .nav-previous a, link[rel=next]") != null

        return newHomePageResponse(
            list = HomePageList(request.name, items),
            hasNext = hasNext
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val doc = app.get("$mainUrl/?s=$encoded", headers = defaultHeaders).document
        return parseCards(doc, forceSeries = false)
    }

    private fun parseCards(doc: Document, forceSeries: Boolean): List<SearchResponse> {
        val cards = doc.select(
            "article, .post, .movie-item, .ml-item, .video-item, .item, .grid-item, .card"
        ).ifEmpty {
            doc.select("main a[href], #main a[href], .entry-content a[href]")
        }

        val seen = HashSet<String>()
        return cards.mapNotNull { el -> toSearchResponse(el, seen, forceSeries) }
    }

    private fun toSearchResponse(
        el: Element,
        seen: MutableSet<String>,
        forceSeries: Boolean
    ): SearchResponse? {
        val linkEl = if (el.tagName() == "a") el else el.selectFirst("a[href]") ?: return null
        val href = fixUrl(linkEl.attr("href")).trimEnd('/')
        if (href.isBlank() || href == mainUrl || !href.startsWith(mainUrl) || !seen.add(href)) {
            return null
        }
        if (href.contains("/page/") || href.endsWith("/movie") || href.endsWith("/tv-series")) {
            return null
        }

        val rawTitle = el.selectFirst("h2, h3, h4, .entry-title, .title")?.text()?.trim()
            ?.ifBlank { null }
            ?: linkEl.attr("title").trim().ifBlank { null }
            ?: el.selectFirst("img")?.attr("alt")?.trim()?.ifBlank { null }
            ?: linkEl.text().trim()

        if (rawTitle.isBlank()) return null

        val poster = extractImgUrl(el.selectFirst("img"))
        val badgeText = el.select(".quality, .badge, .label, span").text()
        val isSeries = forceSeries ||
            href.contains("/tag/", ignoreCase = true) ||
            href.contains("season-", ignoreCase = true) ||
            Regex("""S\d+\.?E\d+|Season\s+\d+""", RegexOption.IGNORE_CASE).containsMatchIn("$rawTitle $badgeText")

        return if (isSeries) {
            newTvSeriesSearchResponse(rawTitle, href, TvType.TvSeries) {
                this.posterUrl = poster
            }
        } else {
            newMovieSearchResponse(rawTitle, href, TvType.Movie) {
                this.posterUrl = poster
                addQuality(badgeText)
            }
        }
    }

    private fun extractImgUrl(img: Element?): String? {
        if (img == null) return null
        val candidates = listOf("data-src", "data-lazy-src", "data-original", "src")
        for (attr in candidates) {
            val v = img.attr(attr).trim()
            if (v.isNotBlank() && !v.startsWith("data:image")) {
                return fixUrlNull(v)
            }
        }
        return null
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = defaultHeaders).document

        val title = doc.selectFirst("h1.entry-title, h1.page-title, h1, meta[property=og:title]")?.let {
            if (it.tagName() == "meta") it.attr("content") else it.text()
        }?.replace(Regex("""\s*[–\-|]\s*FlixGaze.*$""", RegexOption.IGNORE_CASE), "")
            ?.trim()
            ?: return null

        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()
            ?.ifBlank { null }
            ?: extractImgUrl(doc.selectFirst(".post-thumbnail img, article img, .entry-content img"))

        val plot = doc.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content")?.trim()
            ?.ifBlank { null }
            ?: doc.select(".entry-content p").firstOrNull { it.text().length > 40 }?.text()?.trim()

        val year = Regex("""\b(19|20)\d{2}\b""").find(title)?.value?.toIntOrNull()
        val tags = doc.select("a[rel=tag], .cat-links a, .genres a")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }

        val epPattern = Regex("""S0*(\d+)\.?E0*(\d+)|Season\s*0*(\d+).*?Episode\s*0*(\d+)""", RegexOption.IGNORE_CASE)
        val candidateEls = doc.select("article, .post, .item, .entry-content a[href], .episodes a[href]")
        val seenEpUrls = HashSet<String>()
        val episodes = mutableListOf<Episode>()

        for (el in candidateEls) {
            val a = if (el.tagName() == "a") el else el.selectFirst("a[href]") ?: continue
            val epUrl = fixUrl(a.attr("href")).trimEnd('/')
            if (epUrl.isBlank() || epUrl == url.trimEnd('/') || !epUrl.startsWith(mainUrl)) continue
            if (epUrl.contains("/tag/") || epUrl.contains("/page/")) continue

            val epTitle = el.selectFirst("h2, h3, h4, .entry-title, .title")?.text()?.trim()
                ?.ifBlank { null }
                ?: a.text().trim()
            val match = epPattern.find("$epTitle ${el.text()} $epUrl") ?: continue
            if (!seenEpUrls.add(epUrl)) continue

            val seasonNum = (match.groupValues[1].ifBlank { match.groupValues[3] }).toIntOrNull()
            val episodeNum = (match.groupValues[2].ifBlank { match.groupValues[4] }).toIntOrNull()
            val epThumb = extractImgUrl(el.selectFirst("img"))

            episodes.add(
                newEpisode(epUrl) {
                    this.name = epTitle.ifBlank { "Episode ${episodeNum ?: (episodes.size + 1)}" }
                    this.season = seasonNum
                    this.episode = episodeNum
                    this.posterUrl = epThumb
                }
            )
        }

        return if (episodes.size > 1) {
            val sortedEpisodes = episodes.sortedWith(
                compareBy<Episode>({ it.season ?: 0 }, { it.episode ?: 0 })
            )
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, sortedEpisodes) {
                this.posterUrl = poster ?: sortedEpisodes.firstOrNull()?.posterUrl
                this.plot = plot
                this.year = year
                this.tags = tags
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val response = app.get(data, headers = defaultHeaders)
        val doc = response.document
        val html = response.text
        var found = false
        val emitted = HashSet<String>()

        suspend fun emitStream(rawUrl: String, label: String = name, refererUrl: String = "$mainUrl/") {
            var clean = rawUrl.replace("\\/", "/").replace("&amp;", "&").trim()
            if (clean.startsWith("//")) clean = "https:$clean"
            if (clean.isBlank() || !emitted.add(clean)) return

            val isM3u8 = clean.contains(".m3u8", ignoreCase = true)
            val origin = runCatching {
                val u = java.net.URI(refererUrl)
                "${u.scheme}://${u.host}"
            }.getOrDefault(mainUrl)

            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = label,
                    url = clean,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else INFER_TYPE
                ) {
                    this.referer = refererUrl
                    this.headers = mapOf(
                        "User-Agent" to userAgent,
                        "Referer" to refererUrl,
                        "Origin" to origin
                    )
                }
            )
            found = true
        }

        val mediaRegex = Regex(
            """https?:\\?/\\?/[^"'\\\s<>]+?\.(?:m3u8|mp4)(?:\?[^"'\\\s<>]*)?""",
            RegexOption.IGNORE_CASE
        )

        suspend fun scanTextForMedia(text: String, label: String, refererUrl: String) {
            if (text.isBlank()) return
            // Direct & escaped URLs
            mediaRegex.findAll(text).forEach { m ->
                emitStream(m.value, label, refererUrl)
            }
            // URL-encoded URLs
            val decoded = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrNull()
            if (!decoded.isNullOrBlank() && decoded != text) {
                mediaRegex.findAll(decoded).forEach { m ->
                    emitStream(m.value, label, refererUrl)
                }
            }
            // Base64 / atob(...) blobs
            Regex("""atob\(\s*["']([A-Za-z0-9+/=]{16,})["']\s*\)""").findAll(text).forEach { m ->
                val b64 = runCatching { String(Base64.getDecoder().decode(m.groupValues[1])) }.getOrNull()
                if (!b64.isNullOrBlank()) {
                    mediaRegex.findAll(b64).forEach { hit ->
                        emitStream(hit.value, label, refererUrl)
                    }
                }
            }
        }

        // 1. Subtitles from <track> tags
        doc.select("track[src]").forEach { track ->
            val subUrl = fixUrl(track.attr("src"))
            val langLabel = track.attr("label").ifBlank { track.attr("srclang").ifBlank { "English" } }
            if (subUrl.isNotBlank()) {
                subtitleCallback.invoke(SubtitleFile(langLabel, subUrl))
            }
        }

        // 2. Direct <video> / <source> tags
        doc.select("video source[src], video[src]").forEach { el ->
            val src = fixUrl(el.attr("src"))
            if (src.isNotBlank()) {
                val label = el.attr("label").ifBlank { el.attr("size").ifBlank { name } }
                emitStream(src, "$name $label".trim(), "$mainUrl/")
            }
        }

        // 3. Scan page HTML + inline scripts (direct, URL-encoded, atob/base64)
        scanTextForMedia(html, "$name HLS", "$mainUrl/")

        // 4. Iframes and data-embed / data-url server buttons
        val embedUrls = LinkedHashSet<String>()
        doc.select("iframe").forEach { iframe ->
            listOf("src", "data-src", "data-litespeed-src", "data-lazy-src").forEach { attr ->
                val v = iframe.attr(attr).trim()
                if (v.isNotBlank() && !v.startsWith("about:")) {
                    embedUrls.add(fixUrl(v))
                }
            }
        }
        doc.select("[data-embed], [data-url], [data-video], [data-src]").forEach { el ->
            listOf("data-embed", "data-url", "data-video", "data-src").forEach { attr ->
                val v = el.attr(attr).trim()
                if (v.startsWith("http") || v.startsWith("//")) {
                    embedUrls.add(fixUrl(v))
                }
            }
        }

        for (embed in embedUrls) {
            if (embed.contains(".m3u8", ignoreCase = true) || embed.contains(".mp4", ignoreCase = true)) {
                emitStream(embed, "$name HLS", data)
                continue
            }
            val loaded = loadExtractor(embed, data, subtitleCallback, callback)
            if (loaded) {
                found = true
            } else {
                runCatching {
                    val innerHtml = app.get(embed, referer = data, headers = defaultHeaders).text
                    scanTextForMedia(innerHtml, "$name Embed", embed)
                }
            }
        }

        // 5. Fallback: scan external player/config scripts if nothing matched yet
        if (!found) {
            val scriptUrls = doc.select("script[src]")
                .map { fixUrl(it.attr("src")) }
                .filter {
                    it.contains("flixgaze", ignoreCase = true) ||
                        it.contains("milkystream", ignoreCase = true) ||
                        it.contains("player", ignoreCase = true) ||
                        it.contains("stream", ignoreCase = true)
                }
                .distinct()
                .take(5)

            for (scriptUrl in scriptUrls) {
                runCatching {
                    val js = app.get(scriptUrl, referer = data, headers = defaultHeaders).text
                    scanTextForMedia(js, "$name JS", "$mainUrl/")
                }
            }
        }

        return found
    }
}
