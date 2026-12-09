@file:androidx.annotation.OptIn(UnstableApi::class)

package com.ohrbit.app.media

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.ListenableFuture
import com.ohrbit.app.AppContainer
import com.ohrbit.app.data.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.guava.future
import java.io.IOException
import java.nio.ByteBuffer

/**
 * The media session's artwork loader: [EmbeddedCover.uri]s are read from the book's audio file,
 * anything else goes to [inner].
 */
class EmbeddedCoverBitmapLoader(private val inner: BitmapLoader, private val container: AppContainer) : BitmapLoader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun supportsMimeType(mimeType: String) = inner.supportsMimeType(mimeType)
    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = inner.decodeBitmap(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        if (!EmbeddedCover.isUri(uri)) return inner.loadBitmap(uri)
        return scope.future {
            val (providerId, bookId) = EmbeddedCover.parseUri(uri) ?: throw IOException("Bad cover uri $uri")
            val provider = Provider.entries.firstOrNull { it.id == providerId } ?: throw IOException("Unknown provider in $uri")
            val pic = EmbeddedCover.load(container.spaceFor(provider), container.sessions, bookId, version = "")
                ?: throw IOException("No embedded cover in book $bookId")
            // ImageDecoder reads AVIF as well as JPEG and PNG; the notification needs no more than 1024 px.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(pic.bytes))) { decoder, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > MAX_SIDE) decoder.setTargetSampleSize((longest + MAX_SIDE - 1) / MAX_SIDE)
            }
        }
    }

    private companion object {
        const val MAX_SIDE = 1024
    }
}
