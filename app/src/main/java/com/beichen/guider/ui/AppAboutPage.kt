package com.beichen.guider.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.R
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.update.Channel

private const val PROJECT = "https://github.com/OnStepGuider/OnStepGuider"

@Composable
internal fun AppAboutPage(version: String?) {
    // 分享已安装构建对应的渠道，和用户下次想更新到的渠道无关。
    val buildChannel = stringResource(R.string.update_channel)
    val channel = Channel.entries.first { it.id == buildChannel }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 520.dp * LocalDensity.current.fontScale
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            if (wide) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                    AppIdentity(version, channel, Modifier.weight(1f))
                    ProjectLinks(channel, Modifier.weight(1f))
                }
            } else {
                AppIdentity(version, channel, Modifier.fillMaxWidth())
                ProjectLinks(channel, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun AppIdentity(version: String?, channel: Channel, modifier: Modifier) {
    val c = Beichen.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(
                painterResource(R.mipmap.ic_launcher), contentDescription = null,
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(13.dp)),
                colorFilter = if (c.isRedMode) ColorFilter.tint(c.accent, BlendMode.Modulate) else null,
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(stringResource(R.string.app_name), color = c.textPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                val label = listOfNotNull("OnStepGuider", version?.let { "V$it" }, channel.title)
                Text(label.joinToString("  ·  "), color = c.textSecondary, fontSize = 12.sp)
            }
        }
        Text("核心开发者", Modifier.padding(top = 6.dp).semantics { heading() },
            color = c.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        CoreDeveloperCards()
    }
}

@Composable
private fun ProjectLinks(channel: Channel, modifier: Modifier) {
    val context = LocalContext.current
    val downloads = "https://cnb.cool/OnStepGuider/${channel.repo}/-/releases"
    val app = stringResource(R.string.app_name)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AboutRow(Icons.Rounded.Link, "项目主页", "GitHub · OnStepGuider", external = true) {
            context.openAboutLink(PROJECT)
        }
        AboutRow(Icons.Rounded.ChatBubbleOutline, "问题反馈", "在 GitHub 提交问题或建议", external = true) {
            context.openAboutLink("$PROJECT/issues")
        }
        AboutRow(Icons.Rounded.Share, "分享应用", "分享${channel.title}下载链接") {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "$app · OnStepGuider ${channel.title}\n$downloads")
            }
            try {
                context.startActivity(Intent.createChooser(send, "分享应用"))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "未找到可以分享链接的应用", Toast.LENGTH_SHORT).show()
            }
        }
        AboutRow(
            Icons.Rounded.Favorite, "致谢",
            "DIY谐波赤道仪的交流群群友",
            "0426 · 实测图谱 1200KPF、尼康 D5100 和佳能 EOS R10",
            "╄→遺莣Dê · 实测富士 X-T3 并反馈手动对焦问题",
            "tifisht · 实测索尼 A7M4",
            "泡面不放辣就好了 · 实测尼康 D610",
        )
    }
}

@Composable
private fun AboutRow(icon: ImageVector, title: String, vararg details: String, external: Boolean = false, onClick: (() -> Unit)? = null) {
    val c = Beichen.colors
    val action = if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp))
            .then(action).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, tint = c.accent, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = c.textPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            details.forEach { detail ->
                Text(detail, color = c.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
        if (external) {
            Icon(Icons.Rounded.NorthEast, null, tint = c.textSecondary, modifier = Modifier.size(15.dp))
        }
    }
}
