package com.martonegyed.presentation.components.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.decode.BlackholeDecoder
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal fun collectionPosterUrl(path: String): String = "https://image.tmdb.org/t/p/w500$path"

@Composable
internal fun rememberPosterPrefetcher(): PosterPrefetcher {
    val context = LocalPlatformContext.current
    val loader = SingletonImageLoader.get(context)
    return remember(context, loader) { PosterPrefetcher(context, loader) }
}

internal class PosterPrefetcher(private val context: PlatformContext, private val loader: ImageLoader) {
    private val requests = Semaphore(4)

    suspend fun prefetch(url: String) {
        requests.withPermit {
            loader.execute(
                ImageRequest.Builder(context)
                    .data(url)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .decoderFactory(BlackholeDecoder.Factory())
                    .build()
            )
        }
    }
}
