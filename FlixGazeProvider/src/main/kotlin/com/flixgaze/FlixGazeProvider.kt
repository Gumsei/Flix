package com.flixgaze

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.SubtitleFile
import org.jsoup.nodes.Element
import java.net.URLEncoder

class FlixGazeProvider : MainAPI() {
    override var mainUrl = "https://www.flixgaze.com"
    override var name = "FlixGaze"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override var lang = "en"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie)

    private val ua =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"

    private fun headers(referer: String = "$mainUrl/") = mapOf(
        "Referer" to referer,
        "User-Agent" to ua
    )

    override val mainPage = mainPageOf(
        "$mainUrl/movie/page/{page}/" to "Latest",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = app.get(
            request.data.replace("{page}", page.toString()),
            headers = headers()
        ).document
        val items = doc.select("div.ht_grid_1_4").mapNotNull { it.toSearchResult() }
        return newHomePageResponse(request.name, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get(
            "$mainUrl/?s=${URLEncoder.encode(query, "UTF-8")}",
            headers = headers()
        ).document
        return doc.select("div.ht_grid_1_4").mapNotNull { it.toSearchResult() }
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val href = selectFirst("a.thumbnail-link")?.attr("href")?.takeIf { it.isNotBlank() }
            ?: return null
        val rawTitle = selectFirst("h2.entry-title a, h3.entry-title a")?.text() ?: return null
        val year = Regex("""\((\d{4})\)""").find(rawTitle)?.groupValues?.get(1)?.toIntOrNull()
        val title = rawTitle.replace(Regex("""\s*\(\d{4}\)\s*$"""), "").trim()
        val poster = selectFirst("img")?.attr("src")?.let { fixUrlNull(it) }

        return newMovieSearchResponse(title, fixUrl(href), TvType.Movie) {
            this.posterUrl = poster
            this.year = year
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = headers(url)).document

        val rawTitle = doc.selectFirst("h1.entry-title")?.text()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: return null

        val year = Regex("""\((\d{4})\)""").find(rawTitle)?.groupValues?.get(1)?.toIntOrNull()
        val title = rawTitle.replace(Regex("""\s*\(\d{4}\)\s*$"""), "").trim()
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.let { fixUrlNull(it) }
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
        val tags = doc.select("span.tag-links a").map { it.text() }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.year = year
            this.plot = plot
            this.tags = tags
        }
    }

    override suspend fun play(
        url: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val reqHeaders = headers(url)
        val page = app.get(url, headers = reqHeaders).text

        fun grab(rx: Regex) = rx.find(page)?.groupValues?.get(1)
            ?.replace("\\/", "/")?.replace("\\u0026", "&")?.trim()

        val pathId = grab(Regex("""pathId\s*=\s*["']([^"']+)["']"""))
        val domainId = grab(Regex("""domainId\s*=\s*["']([^"']+)["']"""))
        val videoId = grab(Regex("""videoId\s*=\s*["']([^"']+)["']"""))

        if (pathId == null || domainId == null || videoId == null) {
            println("FlixGaze: player vars missing on $url")
            return
        }

        val base = domainId.trimEnd('/')
        val m3u8 = "$base/$pathId/$videoId.m3u8"
        println("FlixGaze: built $m3u8")

        callback.invoke(
            ExtractorLink(
                source = name,
                name = name,
                url = m3u8,
                referer = "$mainUrl/",
                quality = Qualities.Unknown.value,
                headers = reqHeaders,
                isM3u8 = true
            )
        )

        runCatching {
            val vtt = "$base/$pathId/$videoId.vtt"
            val sub = app.get(vtt, headers = reqHeaders)
            if (sub.isSuccessful && sub.text.contains("WEBVTT", true)) {
                subtitleCallback.invoke(SubtitleFile("English", vtt))
            }
        }
    }

    override suspend fun download(
        url: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) = play(url, subtitleCallback, callback)
}
