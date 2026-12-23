package com.bingebang

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element

class BingeBangProvider : MainAPI() {
    override var mainUrl = "https://bingebang.sx"
    override var name = "BingeBang"

    override val hasMainPage = true
    override var lang = "en"
    override val hasQuickSearch = false
    override val hasDownloadSupport = true

    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries
    )

    private val watchRegex =
        Regex("""/(movie|tv|show)/watch/([A-Za-z0-9\-]+)""", RegexOption.IGNORE_CASE)

    private val ua =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private fun headers(referer: String = mainUrl) = mapOf(
        "User-Agent" to ua,
        "Referer" to referer,
        "Accept" to "*/*"
    )

    private val junkHosts = listOf(
        "sxgrlpsptwjrs.online", "googletagmanager", "google-analytics", "gstatic",
        "googleapis", "doubleclick", "facebook", "twitter", "jsdelivr", "fonts.",
        "popads", "w3.org", "schema.org", "tmdb.org", "imgur"
    )

    private val embedHosts = listOf(
        "vidsrc", "vidlink", "vidnest", "embed", "player", "stream", "mega",
        "filemoon", "vidhide", "dood", "mixdrop", "streamtape", "upcloud", "voe",
        "luluvdo", "vidcloud", "rabbitstream", "dokicloud", "superembed",
        "bingeapi", "2embed", "smashystream", "vidbinge"
    )

    private fun scoreOf(raw: String?): Score? {
        val value = raw?.let { Regex("""\d+(\.\d+)?""").find(it)?.value?.toDoubleOrNull() }
            ?: return null
        return Score.from10(value)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val sources = listOf(
            "Trending" to "$mainUrl/trending",
            "Movies" to "$mainUrl/movies",
            "TV Shows" to "$mainUrl/tv"
        )

        val pages = sources.mapNotNull { (label, url) ->
            runCatching {
                val doc = app.get(url, headers = headers()).document
                val items = doc.select("a[href]")
                    .mapNotNull { toSearchResponse(it) }
                    .distinctBy { it.url }
                if (items.isEmpty()) null else HomePageList(label, items)
            }.getOrNull()
        }

        return newHomePageResponse(pages, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val candidates = listOf(
            "$mainUrl/search?q=${query.replace(" ", "+")}",
            "$mainUrl/?q=${query.replace(" ", "+")}"
        )

        for (url in candidates) {
            val results = runCatching {
                val doc = app.get(url, headers = headers()).document
                doc.select("a[href]")
                    .mapNotNull { toSearchResponse(it) }
                    .distinctBy { it.url }
            }.getOrNull()

            if (!results.isNullOrEmpty()) return results
        }
        return emptyList()
    }

    private fun toSearchResponse(element: Element): SearchResponse? {
        if (element.tagName() != "a") return null
        val href = element.attr("href")
        if (href.isBlank()) return null
        val match = watchRegex.find(href) ?: return null
        val full = if (href.startsWith("http")) href else mainUrl + href

        val img = element.selectFirst("img") ?: element.parent()?.selectFirst("img")
        val poster = img?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            ?.takeIf { it.isNotBlank() }
            ?.let { if (it.startsWith("http")) it else mainUrl + it }

        val title = element.selectFirst("h1, h2, h3, .title, figcaption")?.text()
            ?.takeIf { it.isNotBlank() }
            ?: img?.attr("alt")?.takeIf { it.isNotBlank() }
            ?: return null

        return if (match.groupValues[1].lowercase() == "movie") {
            newMovieSearchResponse(title, full, TvType.Movie) {
                this.posterUrl = poster
            }
        } else {
            newTvSeriesSearchResponse(title, full, TvType.TvSeries) {
                this.posterUrl = poster
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url, headers = headers()).document

        val title = doc.selectFirst("h1")?.text()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.substringBefore(" | ")
            ?: "Unknown"

        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")

        val year = Regex("""(19|20)\d{2}""").find(title)?.value?.toIntOrNull()
        val score = scoreOf(doc.selectFirst("[itemprop=ratingValue], [class*=rating]")?.text())

        val tags = doc.select("a[href*=/genre/], a[href*=/explore?genre]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }

        val isSeries = url.contains("/tv/") || url.contains("/show/")

        if (!isSeries) {
            return newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                this.score = score
            }
        }

        val episodes = mutableListOf<Episode>()
        doc.select("a[href*=/watch/], a[href*=/episode/]").forEach { el ->
            val href = el.attr("href")
            if (href.isBlank()) return@forEach
            val epUrl = if (href.startsWith("http")) href else mainUrl + href
            if (epUrl == url) return@forEach
            val text = el.text().ifBlank { el.attr("title") }
            val epNum = Regex("""(?i)(?:episode|ep|e)\s*(\d+)""")
                .find(text)?.groupValues?.get(1)?.toIntOrNull()
            val seasonNum = Regex("""(?i)(?:season|s)\s*(\d+)""")
                .find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 1
            episodes.add(newEpisode(epUrl) {
                this.name = text.ifBlank { "Episode ${episodes.size + 1}" }
                this.season = seasonNum
                this.episode = epNum ?: (episodes.size + 1)
            })
        }

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = tags
            this.score = score
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val found = LinkedHashSet<String>()
        var tmdbRaw: String? = null
        var imdbRaw: String? = null
        var seasonRaw: String? = null
        var episodeRaw: String? = null

        // 1. Watch page: direct m3u8 links and Base64 server blobs
        runCatching {
            val html = app.get(data, headers = headers()).text
            harvest(html, found)
            tmdbRaw = Regex("""themoviedb\.org/(?:movie|tv)/(\d+)""").find(html)?.groupValues?.get(1)
            imdbRaw = Regex("""(tt\d{6,9})""").find(html)?.groupValues?.get(1)
            seasonRaw = Regex("""(?i)season[\s\-_]*(\d+)""").find(data)?.groupValues?.get(1)
            episodeRaw = Regex("""(?i)(?:episode|ep)[\s\-_]*(\d+)""").find(data)?.groupValues?.get(1)
        }

        // 2. Play page fallback
        if (found.isEmpty() && data.contains("/watch/")) {
            runCatching {
                val html = app.get(data.replace("/watch/", "/play/"), headers = headers()).text
                harvest(html, found)
                if (tmdbRaw == null) {
                    tmdbRaw = Regex("""themoviedb\.org/(?:movie|tv)/(\d+)""")
                        .find(html)?.groupValues?.get(1)
                }
            }
        }

        // 3. BingeAPI embed fallback, keyed on TMDB / IMDb id
        val id = tmdbRaw ?: imdbRaw
        val season = seasonRaw
        val episode = episodeRaw

        if (found.isEmpty() && id != null) {
            val embed = if (season != null && episode != null) {
                "https://bingeapi.st/embed/tv/$id/$season/$episode"
            } else {
                "https://bingeapi.st/embed/movie/$id"
            }
            runCatching {
                val html = app.get(embed, headers = headers()).text
                harvest(html, found)
            }
        }

        var any = false
        found.filter { isPlayable(it) }.forEach { link ->
            if (link.contains(".m3u8")) {
                callback.invoke(
                    newExtractorLink(name, name, link, ExtractorLinkType.M3U8) {
                        this.referer = mainUrl
                        this.headers = headers()
                    }
                )
                any = true
            } else if (loadExtractor(link, mainUrl, subtitleCallback, callback) != null) {
                any = true
            }
        }
        return any
    }

    private fun harvest(html: String, out: MutableSet<String>) {
        val unescaped = html.replace("\\/", "/").replace("\\u0026", "&")

        Regex("""https?://[^"'\s<>]+?\.m3u8[^"'\s<>]*""").findAll(unescaped).forEach {
            out.add(it.value)
        }

        Regex("""[A-Za-z0-9+/=_-]{56,}""").findAll(html).take(40).forEach { match ->
            val decoded = decodeBlob(match.value) ?: return@forEach
            Regex("""https?://[^"'\s<>\\]+""").findAll(decoded.replace("\\/", "/")).forEach {
                out.add(it.value)
            }
        }
    }

    private fun decodeBlob(raw: String): String? {
        val cleaned = raw.trim()
        runCatching {
            return String(Base64.decode(cleaned, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
        }
        return runCatching {
            String(Base64.decode(cleaned, Base64.DEFAULT))
        }.getOrNull()
    }

    private fun isPlayable(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains(".m3u8")) return true
        if (junkHosts.any { lower.contains(it) }) return false
        if (lower.endsWith(".jpg") || lower.endsWith(".png") || lower.endsWith(".css") ||
            lower.endsWith(".js") || lower.endsWith(".webp") || lower.endsWith(".woff2")
        ) return false
        return embedHosts.any { lower.contains(it) }
    }
}
