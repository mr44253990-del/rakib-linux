package com.rakib.linux.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rakib.linux.ui.theme.RlAccent
import com.rakib.linux.ui.theme.RlAccent2
import com.rakib.linux.ui.theme.RlGlass
import com.rakib.linux.ui.theme.RlGlassBorder
import com.rakib.linux.ui.theme.RlMuted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Liquid-glass card: translucent surface + soft border + big radius. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val base = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(20.dp))
        .background(RlGlass)
        .border(1.dp, RlGlassBorder, RoundedCornerShape(20.dp))
        .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
        .padding(16.dp)
    Column(modifier = modifier.then(base), content = content)
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = Color.White,
        modifier = modifier.padding(bottom = 8.dp)
    )
}

@Composable
fun MutedText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = RlMuted,
        modifier = modifier
    )
}

/** Gradient header used at the top of Home / Onboarding. */
@Composable
fun BrandHeader(title: String, subtitle: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF0EA5E9), Color(0xFF7C3AED), Color(0xFFDB2777))
                )
            )
            .padding(20.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.ExtraBold,
            color = Color.White
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFE2E8F0)
        )
    }
}

/** Catalog icon by key (no binary icon assets — Material icons + tint). */
fun catalogIcon(key: String): ImageVector = when (key) {
    "web" -> Icons.Default.Language
    "public" -> Icons.Default.Public
    "brush" -> Icons.Default.Brush
    "draw" -> Icons.Default.Draw
    "movie" -> Icons.Default.Movie
    "audio" -> Icons.Default.AudioFile
    "doc" -> Icons.Default.Description
    "code" -> Icons.Default.Code
    "mail" -> Icons.Default.Mail
    "cube" -> Icons.Default.PhotoCamera
    "photo" -> Icons.Default.PhotoCamera
    "photos" -> Icons.Default.PhotoLibrary
    "image" -> Icons.Default.Image
    "video" -> Icons.Default.Videocam
    "videoedit" -> Icons.Default.VideoLibrary
    "pdf" -> Icons.Default.PictureAsPdf
    "text" -> Icons.Default.TextFields
    "ftp" -> Icons.Default.CloudUpload
    "torrent" -> Icons.Default.Download
    "terminal" -> Icons.Default.Terminal
    "calc" -> Icons.Default.Calculate
    else -> Icons.Default.Apps
}

/** An installed Linux app's icon: the real .desktop icon when resolved,
 *  otherwise a generic tinted tile. */
@Composable
fun LinuxAppIcon(iconPath: String?, name: String, accent: Color = RlAccent, modifier: Modifier = Modifier) {
    val bitmap by produceState<android.graphics.Bitmap?>(null, iconPath) {
        value = withContext(Dispatchers.IO) {
            try {
                if (iconPath != null) BitmapFactory.decodeFile(iconPath) else null
            } catch (_: Exception) {
                null
            }
        }
    }
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = name,
                modifier = Modifier.size(40.dp).clip(CircleShape)
            )
        } else {
            Icon(
                imageVector = Icons.Default.Apps,
                contentDescription = name,
                tint = accent,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
fun AppRowIcon(iconKey: String, accentHex: Long) {
    val accent = Color(accentHex)
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = catalogIcon(iconKey),
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(26.dp)
        )
    }
}

@Composable
fun LabeledRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = RlMuted, style = MaterialTheme.typography.bodyMedium)
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}
