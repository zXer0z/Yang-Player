package com.yang.player.online

import android.net.Uri
import com.yang.player.model.AudioFormat
import com.yang.player.model.Song
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory as Filters
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException

enum class YouTubeSearchType(val label: String, internal val filter: String) {
    SONGS("Canciones", Filters.MUSIC_SONGS),
    VIDEOS("Videos", Filters.VIDEOS),
    CHANNELS("Canales", Filters.CHANNELS),
    PLAYLISTS("Playlists", Filters.PLAYLISTS)
}

data class YouTubeChannel(val url: String, val name: String, val image: String? = null)
internal data class YouTubeHistoryItem(val song: Song, val positionMs: Long) {
    val resumable: Boolean get() = song.durationMs >= 480_000L && positionMs >= 30_000L && positionMs < song.durationMs - 30_000L
}

internal data class YouTubeChannelPage(
    val channel: YouTubeChannel,
    val videos: List<Song> = emptyList(),
    val playlists: List<OnlinePlaylist> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val hasMoreVideos: Boolean = false,
    val hasMorePlaylists: Boolean = false,
    val loadingMore: Boolean = false
)

internal object YouTubeCatalog {
    data class Results(
        val songs: List<Song> = emptyList(),
        val channels: List<YouTubeChannel> = emptyList(),
        val playlists: List<OnlinePlaylist> = emptyList(),
        val corrected: String = "",
        val next: Page? = null,
        val failed: Boolean = false,
        val title: String? = null
    )

    private fun service() = NewPipe.getService(0)

    fun search(query: String, type: YouTubeSearchType, next: Page? = null): Results {
        OnlineAudio.init()
        val service = service()
        val filters = listOf(type.filter)
        if (next != null) {
            val handler = service.searchQHFactory.fromQuery(query, filters, "")
            val page = SearchInfo.getMoreItems(service, handler, next)
            return results(page.items, page.errors, next = page.nextPage)
        }
        val extractor = service.getSearchExtractor(query, filters, "")
        extractor.fetchPage()
        val info = SearchInfo.getInfo(extractor)
        return results(info.relatedItems, info.errors, info.searchSuggestion.takeIf { info.isCorrectedSearch }.orEmpty(), info.nextPage)
    }

    fun playlist(url: String, next: Page? = null): Results {
        OnlineAudio.init()
        if (next != null) {
            val page = PlaylistInfo.getMoreItems(service(), url, next)
            return results(page.items, page.errors, next = page.nextPage)
        }
        val info = PlaylistInfo.getInfo(service(), url)
        return results(info.relatedItems, info.errors, next = info.nextPage).copy(title = info.name)
    }

    fun uploader(song: Song): YouTubeChannel {
        val info = OnlineAudio.info(Uri.parse(song.mediaUri))
        return YouTubeChannel(
            trustedUrl(info.uploaderUrl) ?: throw IOException("No se pudo encontrar el canal de este video."),
            info.uploaderName.orEmpty().ifBlank { song.artist }, YouTubeArtworkUrl.bestFromImages(info.uploaderAvatars)
        )
    }

    fun channel(channel: YouTubeChannel): ChannelContent {
        OnlineAudio.init()
        val info = ChannelInfo.getInfo(service(), channel.url)
        val resolved = YouTubeChannel(trustedUrl(info.url) ?: channel.url, info.name, YouTubeArtworkUrl.bestFromImages(info.avatars) ?: channel.image)
        return ChannelContent(resolved, info.tabs)
    }

    class ChannelContent(val channel: YouTubeChannel, val tabs: List<org.schabi.newpipe.extractor.linkhandler.ListLinkHandler>) {
        fun items(playlists: Boolean, next: Page? = null): Results {
            val kinds = if (playlists) listOf(ChannelTabs.PLAYLISTS, ChannelTabs.ALBUMS) else listOf(ChannelTabs.VIDEOS, ChannelTabs.TRACKS)
            val handler = kinds.firstNotNullOfOrNull { kind -> tabs.firstOrNull { kind in it.contentFilters } }
                ?: return Results()
            if (next != null) {
                val page = ChannelTabInfo.getMoreItems(service(), handler, next)
                return results(page.items, page.errors, next = page.nextPage)
            }
            val info = ChannelTabInfo.getInfo(service(), handler)
            return results(info.relatedItems, info.errors, next = info.nextPage)
        }
    }

    fun playlistLink(value: String): OnlinePlaylist? {
        val uri = trustedUrl(value)?.let(Uri::parse) ?: return null
        if (uri.path != "/playlist") return null
        val id = uri.getQueryParameter("list")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{2,100}")) } ?: return null
        return OnlinePlaylist(id, "Playlist de YouTube", "", null, "https://www.youtube.com/playlist?list=$id")
    }

    fun channelLink(value: String): YouTubeChannel? {
        val uri = trustedUrl(value)?.let(Uri::parse) ?: return null
        val path = uri.pathSegments
        val channelPath = when {
            path.firstOrNull()?.startsWith('@') == true -> path.take(1)
            path.firstOrNull() in listOf("channel", "c", "user") && path.size >= 2 -> path.take(2)
            else -> return null
        }
        val url = Uri.Builder().scheme("https").authority("www.youtube.com").apply { channelPath.forEach(::appendPath) }.build()
        return YouTubeChannel(url.toString(), channelPath.last())
    }

    private fun results(items: List<InfoItem>, errors: List<Throwable>, corrected: String = "", next: Page?): Results {
        if (items.isEmpty() && errors.isNotEmpty()) throw IOException("No se pudo cargar el catálogo de YouTube.", errors.first())
        val videos = items.filterIsInstance<StreamInfoItem>().mapNotNull(::song)
        val channels = items.filterIsInstance<ChannelInfoItem>().mapNotNull { item ->
            trustedUrl(item.url)?.let { YouTubeChannel(it, item.name, YouTubeArtworkUrl.bestFromImages(item.thumbnails)) }
        }
        val playlists = items.filterIsInstance<PlaylistInfoItem>().mapNotNull { item ->
            trustedUrl(item.url)?.let { url ->
                OnlinePlaylist(Uri.parse(url).getQueryParameter("list") ?: url, item.name, item.uploaderName.orEmpty(), YouTubeArtworkUrl.bestFromImages(item.thumbnails), url)
            }
        }
        return Results(videos, channels, playlists, corrected, next?.takeIf(Page::isValid))
    }

    private fun song(item: StreamInfoItem): Song? {
        if (item.streamType != StreamType.VIDEO_STREAM) return null
        val url = trustedUrl(item.url)?.let(Uri::parse) ?: return null
        val id = (url.getQueryParameter("v") ?: url.lastPathSegment)
            ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: return null
        return Song("yt:$id", item.name, item.uploaderName.orEmpty(), "YouTube", item.duration.coerceAtLeast(0) * 1_000L,
            "yangyoutube://watch/$id", YouTubeArtworkUrl.bestFromImages(item.thumbnails),
            format = AudioFormat.M4A, sampleRateHz = 0, bitDepth = 0, dateAdded = item.uploadDate?.instant?.toEpochMilli() ?: 0L)
    }

    private fun trustedUrl(value: String?): String? {
        val uri = value?.let(Uri::parse) ?: return null
        val host = uri.host ?: return null
        return value.takeIf { uri.scheme == "https" && (host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be") }
    }
}
