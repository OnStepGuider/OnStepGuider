package com.beichen.guider.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.polar.PolarExposure
import com.beichen.guider.ui.components.KeypadInput
import com.beichen.guider.ui.theme.Beichen

/** 光学参数与三点极轴共用。GOTO 曝光单独保存，绝不使用导星镜的像元或焦距修正主镜。 */
internal data class GotoOptics(val focalMm: Double, val pixelUm: Double, val bin: Int, val exposureMs: Int) {
    companion object {
        private const val EXPOSURE = "goto_exposure_ms"
        fun focal(text: String?) = text?.toDoubleOrNull()?.takeIf { it in 1.0..30000.0 }
        fun pixel(text: String?) = text?.toDoubleOrNull()?.takeIf { it in 0.1..100.0 }
        fun exposure(seconds: String) = PolarExposure.parseUs(seconds, 100_000f, 30_000_000f)?.let { (it / 1000).toInt() }

        fun read(context: Context, raw: Boolean): GotoOptics? {
            val p = context.getSharedPreferences("polar_solver", Context.MODE_PRIVATE)
            return GotoOptics(
                focal(p.getString("dslr_focal", null)) ?: return null,
                pixel(p.getString("dslr_pixel", null)) ?: return null,
                if (raw) 1 else p.getString("dslr_bin", "1")?.toIntOrNull()?.takeIf { it in listOf(1, 2, 4) } ?: 1,
                p.getInt(EXPOSURE, 2000).takeIf { it in 100..30000 } ?: 2000,
            )
        }

        @Composable
        fun Fields() {
            val p = LocalContext.current.getSharedPreferences("polar_solver", Context.MODE_PRIVATE)
            var focus by remember { mutableStateOf(p.getString("dslr_focal", "").orEmpty()) }
            var pitch by remember { mutableStateOf(p.getString("dslr_pixel", "").orEmpty()) }
            var ms by remember { mutableStateOf(p.getInt(EXPOSURE, 2000)) }
            var error by remember { mutableStateOf("") }
            val colors = Beichen.colors
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("主镜参数与三点极轴共用", color = colors.textSecondary, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    KeypadInput("焦距 mm", focus, Modifier.weight(1f), allowSign = false) {
                        if (focal(it) == null) error = "焦距范围 1–30000 mm" else {
                            focus = it
                            p.edit().putString("dslr_focal", it).apply()
                            error = ""
                        }
                    }
                    KeypadInput("像元 μm", pitch, Modifier.weight(1f), allowSign = false) {
                        if (pixel(it) == null) error = "像元范围 0.1–100 μm" else {
                            pitch = it
                            p.edit().putString("dslr_pixel", it).apply()
                            error = ""
                        }
                    }
                }
                KeypadInput("居中曝光（秒）", PolarExposure.secondsText(ms * 1000f), Modifier.fillMaxWidth(),
                    allowSign = false) { text ->
                    val value = exposure(text)
                    if (value == null) error = "曝光范围 0.1–30 秒" else {
                        ms = value
                        p.edit().putInt(EXPOSURE, value).apply()
                        error = ""
                    }
                }
                if (error.isNotEmpty()) Text(error, color = colors.danger, fontSize = 11.sp)
            }
        }
    }
}
