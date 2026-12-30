package com.whytube.app.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/** Ambil link video/audio langsung dari YouTube (tanpa server Piped, tanpa iklan). */
object YouTube {
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    private val client = OkHttpClient()

    private val downloader = object : Downloader() {
        override fun execute(request: Request): Response {
            val builder = okhttp3.Request.Builder().url(request.url())
                .method(request.httpMethod(), request.dataToSend()?.toRequestBody())
                .header("User-Agent", USER_AGENT)
            request.headers().forEach { (name, values) ->
                builder.removeHeader(name)
                values.forEach { builder.addHeader(name, it) }
            }
            client.newCall(builder.build()).execute().use { r ->
                if (r.code == 429) throw ReCaptchaException("Dibatasi YouTube", request.url())
                return Response(r.code, r.message, r.headers.toMultimap(),
                    r.body?.string(), r.request.url.toString())
            }
        }
    }

    init {
        NewPipe.init(downloader, Localization("id", "ID"), ContentCountry("ID"))
    }

    suspend fun details(videoId: String): Result<VideoDetails> = withContext(Dispatchers.IO) {
        runCatching {
            val info = StreamInfo.getInfo(
                ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            // videoStreams = gambar + suara dalam satu berkas
            val videos = info.videoStreams.filter { it.isUrl }
                .map { VideoStream(it.content, it.getResolution(), "video/mp4") }
            val audios = info.audioStreams.filter { it.isUrl && it.format == MediaFormat.M4A }
                .sortedBy { it.averageBitrate }
                .map { VideoStream(it.content, "Audio ${it.averageBitrate} kbps", "audio/mp4", true) }
            val live = if (videos.isEmpty() && info.hlsUrl.isNotEmpty())
                listOf(VideoStream(info.hlsUrl, "Live", "application/x-mpegURL")) else emptyList()
            VideoDetails(
                id = videoId,
                title = info.name,
                description = info.description?.content.orEmpty()
                    .replace(Regex("<br\\s*/?>"), "\n").replace(Regex("<[^>]+>"), ""),
                uploaderName = info.uploaderName.orEmpty(),
                subscriberCount = "",
                viewsFormatted = views(info.viewCount),
                publishedTime = info.textualUploadDate.orEmpty(),
                streams = videos + live + audios,
                relatedVideos = info.relatedItems.filterIsInstance<StreamInfoItem>().map(::toItem)
            )
        }
    }

    suspend fun search(query: String): Result<List<VideoItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val extractor = ServiceList.YouTube.getSearchExtractor(query, listOf("videos"), "")
            extractor.fetchPage()
            extractor.initialPage.items.filterIsInstance<StreamInfoItem>().map(::toItem)
        }
    }

    private fun views(n: Long) = if (n > 0) "%,d penonton".format(n) else ""

    private fun toItem(i: StreamInfoItem): VideoItem {
        val id = i.url.substringAfter("v=").substringBefore("&")
        val d = i.duration
        return VideoItem(id, i.name, i.uploaderName.orEmpty(),
            if (d > 0) android.text.format.DateUtils.formatElapsedTime(d) else "",
            views(i.viewCount), i.textualUploadDate.orEmpty(),
            "https://i.ytimg.com/vi/$id/hqdefault.jpg")
    }
}
