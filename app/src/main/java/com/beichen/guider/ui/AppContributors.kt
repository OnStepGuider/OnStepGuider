package com.beichen.guider.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.beichen.guider.R
import com.beichen.guider.ui.theme.Beichen

private data class Contributor(
    val name: String,
    @DrawableRes val avatar: Int,
    val platform: String,
    val profile: String,
    val contribution: String,
)

// 与 README 的署名顺序一致。头像随 APK 分发，查看贡献者无需联网。
private val contributors = listOf(
    Contributor("泡面不放辣就好了", R.drawable.contributor_paomian,
        "哔哩哔哩", "https://space.bilibili.com/277748832", "项目发起人\n导星算法与星图"),
    Contributor("tifisht", R.drawable.contributor_tifisht,
        "GitHub", "https://github.com/tifisht", "项目维护者\n界面与设备适配"),
)

internal fun Context.openAboutLink(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "未找到可以打开链接的浏览器", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, "系统未允许打开外部链接", Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun AppContributors(layout: ToolsLayout) {
    val c = Beichen.colors
    @Composable
    fun Title(modifier: Modifier = Modifier) {
        Text("贡献者", modifier, color = c.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!layout.inlineContributorTitle) Title()
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = layout.contributorHeight),
            horizontalArrangement = Arrangement.spacedBy(layout.gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (layout.inlineContributorTitle) {
                Title(if (layout.alignContributorColumns) Modifier.weight(1f) else Modifier)
            }
            contributors.forEach { ContributorCard(it, Modifier.weight(1f)) }
        }
    }
}

@Composable
internal fun AboutContributors() {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 32.dp + 208.dp * LocalDensity.current.fontScale) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                contributors.forEach { ContributorCard(it, Modifier.weight(1f).fillMaxHeight(), detailed = true) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                contributors.forEach { ContributorCard(it, Modifier.fillMaxWidth(), detailed = true) }
            }
        }
    }
}

@Composable
private fun ContributorCard(person: Contributor, modifier: Modifier, detailed: Boolean = false) {
    val c = Beichen.colors
    val context = LocalContext.current
    @Composable
    fun Avatar(modifier: Modifier) {
        Image(
            painter = painterResource(person.avatar),
            contentDescription = null,
            modifier = modifier.clip(CircleShape),
            contentScale = ContentScale.Crop,
            colorFilter = if (c.isRedMode) ColorFilter.tint(c.accent, BlendMode.Modulate) else null,
        )
    }
    Surface(
        onClick = { context.openAboutLink(person.profile) },
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = c.surfaceElevated,
        border = BorderStroke(0.8.dp, c.borderSubtle),
    ) {
        if (detailed) {
            Column(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Avatar(Modifier.size(44.dp))
                Text(person.name, color = c.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center)
                Text(person.contribution, color = c.textSecondary, fontSize = 12.sp, lineHeight = 17.sp,
                    textAlign = TextAlign.Center)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(person.platform, color = c.accent, fontSize = 11.sp)
                    Icon(Icons.Rounded.NorthEast, "打开主页", tint = c.accent, modifier = Modifier.size(13.dp))
                }
            }
        } else Row(
            modifier = Modifier.heightIn(min = 42.dp).padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(Modifier.size(28.dp))
            Column(Modifier.weight(1f)) {
                Text(person.name, color = c.textPrimary, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
                Text(person.platform, color = c.textSecondary, fontSize = 10.sp, lineHeight = 13.sp)
            }
            Icon(Icons.Rounded.NorthEast, contentDescription = "打开主页", tint = c.accent, modifier = Modifier.size(13.dp))
        }
    }
}
