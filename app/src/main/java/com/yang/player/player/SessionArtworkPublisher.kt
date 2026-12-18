package com.yang.player.player

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.yang.player.data.OnlineMetadata
import com.yang.player.model.Song
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

/** Publish bounded image bytes: other apps cannot necessarily read Yang's private artwork URI. */
@UnstableApi
internal class SessionArtworkPublisher(private val context: Context, private val player: Player) : Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var activeId: String? = null
    init { player.addListener(this); refresh() }
    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_TIMELINE_CHANGED)) refresh()
    }
    private fun refresh() {
        val item = player.currentMediaItem ?: run { job?.cancel(); activeId = null; return }
        if (activeId == item.mediaId && (job?.isActive == true || item.mediaMetadata.artworkData != null)) return
        job?.cancel()
        activeId = item.mediaId
        val song = PlaybackSessionStore.song(item) ?: return
        job = scope.launch {
            val completion = OnlineMetadata.get(context)
            publish(completion.apply(song))
            if (song.isOnline) {
                try {
                    val enriched = completion.prepareYouTube(song)
                    publish(enriched)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Keep YouTube artwork if lookup fails. */ }
            }
        }
    }
    private suspend fun publish(song: Song) {
        try {
            val artworkData = (if (song.isOnline) com.yang.player.online.YouTubeArtworkUrl.upgrade(song.artworkUri) else null)
                ?: song.artworkUri ?: song.mediaUri
            val result = context.imageLoader.execute(ImageRequest.Builder(context)
                .data(artworkData).size(512).allowHardware(false).build()) as? SuccessResult ?: return
            val bytes = withContext(Dispatchers.Default) {
                val bitmap = result.drawable.toBitmap()
                val scale = minOf(1f, 512f / maxOf(bitmap.width, bitmap.height))
                val small = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
                ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
            }
            if (bytes.size > 256 * 1024 || player.currentMediaItem?.mediaId != song.id) return
            val latest = OnlineMetadata.get(context).apply(song)
            if (latest.artworkUri != song.artworkUri) {
                publish(latest)
                return
            }
            val index = player.currentMediaItemIndex
            val item = player.getMediaItemAt(index)
            val metadata = item.mediaMetadata.buildUpon()
                .setArtworkUri(song.artworkUri?.let(android.net.Uri::parse))
                .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build()
            player.replaceMediaItem(index, item.buildUpon().setMediaMetadata(metadata).build())
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Artwork must never interrupt audio. */ }
    }
    fun close() { player.removeListener(this); scope.cancel() }
}
