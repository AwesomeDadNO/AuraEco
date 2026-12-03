package no.aura.amp.desktop.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.crossfade
import io.ktor.client.HttpClient
import no.aura.amp.desktop.model.ArtworkPalette

internal expect fun createAuraImageHttpClient(): HttpClient

/**
 * Configures Coil 3 globally with Ktor 3 networking (`ktor-client-java` on Desktop).
 */
@Composable
fun ConfigureAuraImageLoader() {
    setSingletonImageLoaderFactory { context ->
        ImageLoader.Builder(context)
            .components {
                add(KtorNetworkFetcherFactory(httpClient = { createAuraImageHttpClient() }))
            }
            .crossfade(true)
            .build()
    }
}

/**
 * Loads real remote album/artist artwork via Coil 3 (`AsyncImage`) while keeping the vibrant
 * procedural [AuraArtworkCanvas] underneath as an immediate zero-flicker offline fallback.
 */
@Composable
fun AuraArtworkImage(
    imageUrl: String?,
    palette: ArtworkPalette,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    Box(modifier = modifier) {
        AuraArtworkCanvas(
            palette = palette,
            modifier = Modifier.fillMaxSize(),
        )
        if (!imageUrl.isNullOrBlank()) {
            AsyncImage(
                model = imageUrl,
                contentDescription = contentDescription,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
