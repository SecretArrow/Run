package com.advancedvirtualspace.ui.screens.common

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Icon results cached for the process lifetime (misses cached as null so a
 * dead package is not looked up again on every recomposition).
 */
private val iconCache = ConcurrentHashMap<String, ImageBitmap?>()

/**
 * Loads a package icon OFF the composition path: decoding synchronously in
 * remember() used to block composition while the picker composed dozens of
 * PackageManager round-trips, which on slow devices made the whole screen
 * janky and unresponsive for minutes. Icons stream in from a background
 * dispatcher instead; text and click targets are interactive immediately.
 */
@Composable
fun appIconState(packageName: String): State<ImageBitmap?> {
    val context = LocalContext.current
    return produceState<ImageBitmap?>(initialValue = iconCache[packageName], packageName) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.Default) {
            loadIcon(context, packageName)
        }
    }
}

/** Synchronous icon loading — background use only. */
fun loadIcon(context: Context, packageName: String): ImageBitmap? {
    val cached = iconCache[packageName]
    if (cached != null || iconCache.containsKey(packageName)) return cached
    val bitmap = runCatching {
        context.packageManager.getApplicationIcon(packageName)
            .toBitmap(96, 96)
            .asImageBitmap()
    }.getOrNull()
    iconCache[packageName] = bitmap
    return bitmap
}
