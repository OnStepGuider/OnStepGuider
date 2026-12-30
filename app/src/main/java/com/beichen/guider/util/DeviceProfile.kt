package com.beichen.guider.util

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一套「导星镜 + 导星相机」的设备参数。
 *
 * 为什么要它：焦距和像元决定像元比例（角秒/像素），校准数据又是按「焦距|像元|binning|
 * 导星速率|相机分辨率」这串指纹存下来的。换一支镜子或换一台相机的代价是一整套重新校准，
 * 而手机端只能记一份参数——不存下来就得每次手抄。
 *
 * 所以这里按「设备」为粒度归档：名字、焦距、像元、binning、相机分辨率、校准记录。
 * 切换设备就是把这几项一次性写回 [Prefs]，校准记录跟着设备走（PHD2 的 profile 思路，
 * guider.cpp:1194-1208 也是把校准写进 profile 按设备复用）。
 */
data class DeviceProfile(
    val name: String,
    val focalMm: Double,
    val pixelUm: Double,
    val binning: Int,
    val camWidth: Int,
    val camHeight: Int,
    val camName: String = "",
    val calibRecord: String = "",
    val updatedAt: Long = 0L,
) {
    /** 角秒/像素 = 206.2648 × 像元(µm) × binning / 焦距(mm) */
    val pixelScale: Double
        get() = if (focalMm <= 1.0 || pixelUm <= 0.0) 2.0
        else 206.2648 * pixelUm * binning.coerceIn(1, 4) / focalMm

    fun scaleText(): String = "%.2f″/px".format(pixelScale)

    fun opticsText(): String = "焦距 %.0f mm · 像元 %.2f µm · B%d · %s"
        .format(focalMm, pixelUm, binning, scaleText())

    fun camText(): String =
        if (camWidth > 0 && camHeight > 0) "$camWidth×$camHeight${if (camName.isEmpty()) "" else " · $camName"}"
        else if (camName.isNotEmpty()) camName else "相机未记录"

    val hasCalib: Boolean get() = calibRecord.isNotEmpty()

    fun calibText(): String = if (hasCalib) "校准：已保存" else "校准：无（切过去要重新校）"

    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("focalMm", focalMm)
        put("pixelUm", pixelUm)
        put("binning", binning)
        put("camW", camWidth)
        put("camH", camHeight)
        put("camName", camName)
        put("calib", calibRecord)
        put("at", updatedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): DeviceProfile = DeviceProfile(
            name = o.optString("name", "设备"),
            focalMm = o.optDouble("focalMm", 200.0),
            pixelUm = o.optDouble("pixelUm", 3.75),
            binning = o.optInt("binning", 1).coerceIn(1, 4),
            camWidth = o.optInt("camW", 0),
            camHeight = o.optInt("camH", 0),
            camName = o.optString("camName", ""),
            calibRecord = normalizeCalibrationPrefix(o.optString("calib", "")),
            updatedAt = o.optLong("at", 0L),
        )
    }
}

/**
 * 设备配置的存取。单独一个 SharedPreferences 文件，不跟 guider_prefs 混，
 * 免得以后参数结构改了把设备表一起冲掉。
 */
object DeviceStore {

    private const val FILE = "device_profiles"
    private const val K_LIST = "devices"
    private const val K_CURRENT = "current"
    private const val K_WIZARD = "wizard_done"

    private fun sp(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun all(ctx: Context): MutableList<DeviceProfile> {
        val raw = sp(ctx).getString(K_LIST, "") ?: ""
        if (raw.isEmpty()) return mutableListOf()
        return runCatching {
            val arr = JSONArray(raw)
            val out = mutableListOf<DeviceProfile>()
            for (i in 0 until arr.length()) out.add(DeviceProfile.fromJson(arr.getJSONObject(i)))
            out
        }.getOrElse { mutableListOf() }
    }

    fun saveAll(ctx: Context, list: List<DeviceProfile>) {
        val arr = JSONArray()
        for (p in list) arr.put(p.toJson())
        sp(ctx).edit().putString(K_LIST, arr.toString()).apply()
    }

    fun currentName(ctx: Context): String = sp(ctx).getString(K_CURRENT, "") ?: ""

    fun setCurrent(ctx: Context, name: String) {
        sp(ctx).edit().putString(K_CURRENT, name).apply()
    }

    fun current(ctx: Context): DeviceProfile? =
        all(ctx).firstOrNull { it.name == currentName(ctx) }

    fun find(ctx: Context, name: String): DeviceProfile? = all(ctx).firstOrNull { it.name == name }

    /** 同名覆盖，没有就追加 */
    fun upsert(ctx: Context, p: DeviceProfile) {
        val list = all(ctx)
        val i = list.indexOfFirst { it.name == p.name }
        if (i >= 0) list[i] = p else list.add(p)
        saveAll(ctx, list)
    }

    fun remove(ctx: Context, name: String) {
        val list = all(ctx)
        list.removeAll { it.name == name }
        saveAll(ctx, list)
        if (currentName(ctx) == name) setCurrent(ctx, "")
    }

    /** 把设备参数写回当前运行用的 Prefs（先写光学参数，再写校准记录：记录里的指纹要跟新参数对得上） */
    fun applyToPrefs(p: DeviceProfile, prefs: Prefs) {
        prefs.focalMm = p.focalMm
        prefs.pixelUm = p.pixelUm
        prefs.binning = p.binning
        if (p.camWidth > 0 && p.camHeight > 0) {
            prefs.camWidth = p.camWidth
            prefs.camHeight = p.camHeight
        }
        prefs.calibrationRecord = p.calibRecord
    }

    /** 按当前 Prefs 的快照生成一条设备记录 */
    fun capture(prefs: Prefs, name: String, camName: String = ""): DeviceProfile = DeviceProfile(
        name = name,
        focalMm = prefs.focalMm,
        pixelUm = prefs.pixelUm,
        binning = prefs.binning,
        camWidth = prefs.camWidth,
        camHeight = prefs.camHeight,
        camName = camName,
        calibRecord = prefs.calibrationRecord,
        updatedAt = System.currentTimeMillis(),
    )

    /**
     * 把「当前正在用的这套参数 + 校准」回写进当前设备。
     * 校准存完、参数弹窗保存完都调它，设备表里那一份才不会跟运行状态脱节。
     */
    fun syncCurrent(ctx: Context, prefs: Prefs, camName: String = "") {
        val name = currentName(ctx)
        if (name.isEmpty()) return
        val old = find(ctx, name)
        upsert(ctx, capture(prefs, name, old?.camName?.takeIf { it.isNotEmpty() } ?: camName))
    }

    /** 新建向导是否已经走过（走过就不再每次开机弹） */
    fun wizardDone(ctx: Context): Boolean = sp(ctx).getBoolean(K_WIZARD, false)

    fun setWizardDone(ctx: Context, done: Boolean) {
        sp(ctx).edit().putBoolean(K_WIZARD, done).apply()
    }
}
