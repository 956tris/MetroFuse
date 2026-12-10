package com.metrolist.shared.ui.components.images

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.compose.rememberConstraintsSizeResolver
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Scale
import com.metrolist.shared.api.artwork.AppleMusicAlbumArtworkStore
import com.metrolist.shared.utils.rememberCachedArtworkPreview

@Composable
actual fun AsyncImage(
    url: String?,
    modifier: Modifier,
    contentDescription: String?,
    contentScale: ContentScale,
    alignment: androidx.compose.ui.Alignment,
    shape: Shape?,
    error: Painter?,
    previewUrl: String?,
    saturation: Float,
) {
    val context = LocalPlatformContext.current
    val effectiveUrl = AppleMusicAlbumArtworkStore.rememberOverrideFor(url) ?: url
    val effectivePreviewUrl = AppleMusicAlbumArtworkStore.rememberOverrideFor(previewUrl) ?: previewUrl
    val sizeResolver = rememberConstraintsSizeResolver()
    val preview = rememberCachedArtworkPreview(effectiveUrl, effectivePreviewUrl)
    val decodeScale = if (contentScale == ContentScale.Fit || contentScale == ContentScale.Inside) Scale.FIT else Scale.FILL
    val request =
        remember(effectiveUrl, context, sizeResolver, decodeScale, preview) {
            ImageRequest
                .Builder(context)
                .data(effectiveUrl)
                .placeholderMemoryCacheKey(preview?.first)
                .error(preview?.second?.image)
                .size(sizeResolver)
                .scale(decodeScale)
                .crossfade(true)
                .build()
        }
    val painter = rememberAsyncImagePainter(model = request)
    val state by painter.state.collectAsState()
    val errorPainter = error.takeIf { state is AsyncImagePainter.State.Error }
    val showImage = state is AsyncImagePainter.State.Success || errorPainter != null

    val saturationFilter =
        remember(saturation) {
            if (saturation == 1f) null else ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(saturation) })
        }

    Box(
        modifier =
            (if (shape != null) modifier.clip(shape) else modifier)
                .then(sizeResolver)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        if (!effectiveUrl.isNullOrBlank() && !showImage && preview == null) {
            if (effectivePreviewUrl != null && effectivePreviewUrl != effectiveUrl) {
                AsyncImage(
                    effectivePreviewUrl,
                    Modifier.fillMaxSize(),
                    contentScale = contentScale,
                    alignment = alignment,
                    saturation = saturation,
                )
            } else {
                ImageLoadingPlaceholder(
                    modifier = Modifier.fillMaxSize(),
                    animated = state !is AsyncImagePainter.State.Error,
                )
            }
        }
        Image(
            painter = errorPainter ?: painter,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale,
            alignment = alignment,
            colorFilter = saturationFilter,
        )
    }
}
