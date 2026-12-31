package com.focusvault.wallet.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.focusvault.wallet.ui.theme.ElevatedSlate
import com.focusvault.wallet.ui.theme.SlateMuted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Process-wide icon cache so app icons load once off the main thread and never flicker. */
object AppIconCache {
    private const val MAX_ENTRIES = 200
    private const val ICON_SIZE_PX = 96
    private val cache = LruCache<String, ImageBitmap>(MAX_ENTRIES)

    fun getCached(packageName: String): ImageBitmap? = synchronized(cache) {
        cache.get(packageName)
    }

    suspend fun load(context: Context, packageName: String): ImageBitmap? {
        getCached(packageName)?.let { return it }
        return withContext(Dispatchers.IO) {
            synchronized(cache) { cache.get(packageName) }?.let { return@withContext it }
            try {
                val drawable = context.applicationContext.packageManager.getApplicationIcon(packageName)
                val image = drawable.toSmallBitmap().asImageBitmap()
                synchronized(cache) { cache.put(packageName, image) }
                image
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun Drawable.toSmallBitmap(): Bitmap {
        if (this is BitmapDrawable && bitmap != null) {
            return Bitmap.createScaledBitmap(bitmap, ICON_SIZE_PX, ICON_SIZE_PX, true)
        }
        val bitmap = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        setBounds(0, 0, canvas.width, canvas.height)
        draw(canvas)
        return bitmap
    }
}

@Composable
fun CachedAppIcon(
    packageName: String,
    contentDescription: String? = null,
    size: Dp = 36.dp
) {
    val context = LocalContext.current
    var icon by remember(packageName) { mutableStateOf(AppIconCache.getCached(packageName)) }
    LaunchedEffect(packageName) {
        if (icon == null) {
            icon = AppIconCache.load(context, packageName)
        }
    }
    val corner = RoundedCornerShape((size.value * 0.24f).dp)
    Box(
        modifier = Modifier
            .size(size)
            .clip(corner)
            .background(ElevatedSlate),
        contentAlignment = Alignment.Center
    ) {
        val bitmap = icon
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = contentDescription,
                modifier = Modifier.size(size),
                contentScale = ContentScale.Crop
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Apps,
                contentDescription = contentDescription,
                tint = SlateMuted,
                modifier = Modifier.size(size * 0.55f)
            )
        }
    }
}
