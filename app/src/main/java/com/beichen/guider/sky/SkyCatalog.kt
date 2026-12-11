package com.beichen.guider.sky

import android.content.Context
import java.util.Locale

/**
 * 离线星表：从 apk 的 assets/sky 里读三份 CSV。
 *
 * 数据来源：OnStep Controller2 (com.onstepcontroller2) 里自带的目录文件，
 * 已抽成 CSV 放在 assets，不联网也能用。
 *   stars.csv   ：227 颗有名字的亮星（−1.46 ~ 5.8 等），字段：
 *                 hip, 拜耳名, 英文专名, RAh, RAm(分带小数), DecDeg, DecMin(分带小数), 星等, 自行RA, 自行Dec
 *   messier.csv ：110 个梅西耶天体，字段：M号, NGC号, 星座, 类型, RAh, RAm, DecDeg, DecMin, 星等, 视径
 *   ngc.csv     ：2921 个 NGC/IC 天体，字段：空, NGC号, 星座, 类型, RAh, RAm, DecDeg, DecMin, 星等(可带 p), 视径
 */
object SkyCatalog {

    /** 亮星（按星等从小到大） */
    var stars: List<SkyObj> = emptyList()
        private set
    /** 梅西耶（按 M 号） */
    var messier: List<SkyObj> = emptyList()
        private set
    /** NGC/IC（按距离/亮度无关，仅按表序） */
    var ngc: List<SkyObj> = emptyList()
        private set

    fun load(ctx: Context) {
        if (stars.isNotEmpty()) return
        stars = readStars(ctx)
        messier = readMessier(ctx)
        ngc = readNgc(ctx)
    }

    /** 中文星名 → 英文专名（搜索时允许直接打 Vega、Sirius） */
    val enOf = HashMap<String, String>()

    // ------------------------------------------------------------------ 恒星

    private fun readStars(ctx: Context): List<SkyObj> {
        val out = ArrayList<SkyObj>(260)
        forEachLine(ctx, "sky/stars.csv") { f ->
            if (f.size < 9) return@forEachLine
            val bayer = f[2].trim()
            val proper = f[3].trim()
            val raH = f[4].toDoubleOrNull() ?: return@forEachLine
            val raM = f[5].toDoubleOrNull() ?: return@forEachLine
            val decD = f[6].toIntOrNull() ?: return@forEachLine
            val decM = f[7].toDoubleOrNull() ?: return@forEachLine
            val mag = f[8].toDoubleOrNull() ?: return@forEachLine

            val ra = (raH + raM / 60.0) * 15.0
            val dec = decOf(decD, decM)
            val (zhName, cst) = zhStarName(proper, bayer)
            if (proper.isNotEmpty()) enOf[zhName] = proper
            out.add(SkyObj(zhName, cst, ra, dec, mag, true))
        }
        out.sortBy { it.mag }
        return out
    }

    // ------------------------------------------------------------------ 梅西耶

    private fun readMessier(ctx: Context): List<SkyObj> {
        val out = ArrayList<SkyObj>(120)
        forEachLine(ctx, "sky/messier.csv") { f ->
            if (f.size < 9) return@forEachLine
            val m = f[0].toIntOrNull() ?: return@forEachLine
            val raH = f[4].toDoubleOrNull() ?: return@forEachLine
            val raM = f[5].toDoubleOrNull() ?: return@forEachLine
            val decD = f[6].toIntOrNull() ?: return@forEachLine
            val decM = f[7].toDoubleOrNull() ?: return@forEachLine
            val mag = f[8].toDoubleOrNull() ?: 99.0
            out.add(
                SkyObj(
                    "M$m", MESSIER_ZH[m]?.let { "$it（${constName(f[2].trim())}）" } ?: constName(f[2].trim()),
                    (raH + raM / 60.0) * 15.0, decOf(decD, decM),
                    mag, false
                )
            )
        }
        out.sortBy { it.name.removePrefix("M").toIntOrNull() ?: 0 }
        return out
    }

    // ------------------------------------------------------------------ NGC

    private fun readNgc(ctx: Context): List<SkyObj> {
        val out = ArrayList<SkyObj>(3000)
        forEachLine(ctx, "sky/ngc.csv") { f ->
            if (f.size < 9) return@forEachLine
            val n = f[1].toIntOrNull() ?: return@forEachLine
            val raH = f[4].toDoubleOrNull() ?: return@forEachLine
            val raM = f[5].toDoubleOrNull() ?: return@forEachLine
            val decD = f[6].toIntOrNull() ?: return@forEachLine
            val decM = f[7].toDoubleOrNull() ?: return@forEachLine
            // 星等可能写成 "13p"（ photographic ）、"15.5" 之类，p 去掉再解析
            val mag = f[8].trim().removeSuffix("p").toDoubleOrNull() ?: 99.0
            out.add(
                SkyObj(
                    "NGC$n", constName(f[2].trim()),
                    (raH + raM / 60.0) * 15.0, decOf(decD, decM),
                    mag, false
                )
            )
        }
        return out
    }

    // ------------------------------------------------------------------ 工具

    /** 赤纬：整数度 + 分（分可带小数），度数为负时整段取负 */
    private fun decOf(deg: Int, min: Double): Double =
        if (deg < 0) deg - min / 60.0 else deg + min / 60.0

    private inline fun forEachLine(ctx: Context, asset: String, block: (List<String>) -> Unit) {
        runCatching {
            ctx.assets.open(asset).bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val t = line.trim()
                    if (t.isEmpty()) return@forEach
                    // 引号里的逗号（如 60" x 40"）不会出现逗号，直接切即可
                    block(t.split(','))
                }
            }
        }
    }

    /** IAU 三字母星座缩写 → 中文 */
    private val CONST = mapOf(
        "And" to "仙女座", "Ant" to "唧筒座", "Aps" to "天燕座", "Aqr" to "宝瓶座",
        "Aql" to "天鹰座", "Ara" to "天坛座", "Ari" to "白羊座", "Aur" to "御夫座",
        "Boo" to "牧夫座", "Cae" to "雕具座", "Cam" to "鹿豹座", "Cnc" to "巨蟹座",
        "CVn" to "猎犬座", "CMa" to "大犬座", "CMi" to "小犬座", "Cap" to "摩羯座",
        "Car" to "船底座", "Cas" to "仙后座", "Cen" to "半人马座", "Cep" to "仙王座",
        "Cet" to "鲸鱼座", "Cha" to "蝘蜓座", "Cir" to "圆规座", "Col" to "天鸽座",
        "Com" to "后发座", "CrA" to "南冕座", "CrB" to "北冕座", "Crv" to "乌鸦座",
        "Crt" to "巨爵座", "Cru" to "南十字座", "Cyg" to "天鹅座", "Del" to "海豚座",
        "Dor" to "剑鱼座", "Dra" to "天龙座", "Equ" to "小马座", "Eri" to "波江座",
        "For" to "天炉座", "Gem" to "双子座", "Gru" to "天鹤座", "Her" to "武仙座",
        "Hor" to "时钟座", "Hya" to "长蛇座", "Hyi" to "水蛇座", "Ind" to "印第安座",
        "Lac" to "蝎虎座", "Leo" to "狮子座", "LMi" to "小狮座", "Lep" to "天兔座",
        "Lib" to "天秤座", "Lup" to "豺狼座", "Lyn" to "天猫座", "Lyr" to "天琴座",
        "Men" to "山案座", "Mic" to "显微镜座", "Mon" to "麒麟座", "Mus" to "苍蝇座",
        "Nor" to "矩尺座", "Oct" to "南极座", "Oph" to "蛇夫座", "Ori" to "猎户座",
        "Pav" to "孔雀座", "Peg" to "飞马座", "Per" to "英仙座", "Phe" to "凤凰座",
        "Pic" to "绘架座", "Psc" to "双鱼座", "PsA" to "南鱼座", "Pup" to "船尾座",
        "Pyx" to "罗盘座", "Ret" to "网罟座", "Sge" to "天箭座", "Sgr" to "人马座",
        "Sco" to "天蝎座", "Scl" to "玉夫座", "Sct" to "盾牌座", "Ser" to "巨蛇座",
        "Sex" to "六分仪座", "Tau" to "金牛座", "Tel" to "望远镜座", "Tri" to "三角座",
        "TrA" to "南三角座", "Tuc" to "杜鹃座", "UMa" to "大熊座", "UMi" to "小熊座",
        "Vel" to "船帆座", "Vir" to "室女座", "Vol" to "飞鱼座", "Vul" to "狐狸座"
    )

    fun constName(abbr: String): String = if (abbr.isEmpty()) "" else (CONST[abbr] ?: abbr)

    // ------------------------------------------------------- 星名的中文化

    /**
     * 星名的中文显示规则（按优先顺序）：
     *   1. 有传统中文星名（天狼星、织女一、北落师门…）→ 直接用
     *   2. 没传统名的暗星 → 「星座中文名 + 拜耳希腊字母」，例如 南鱼座α、天龙座δ
     *      （拜耳名的属格 "Piscis Austrini" 查表得星座；查不到才退回英文原名，绝不自造译名）
     */
    private fun zhStarName(proper: String, bayer: String): Pair<String, String> {
        val parts = bayer.split(" ").filter { it.isNotEmpty() }
        val greek = parts.firstOrNull()?.takeWhile { it.isLetter() }?.let { GREEK[it] }
        val genitive = if (parts.size > 1) parts.drop(1).joinToString(" ") else ""
        val cst = GENITIVE[genitive].orEmpty()
        val zh = STAR_ZH[proper]
        val name = when {
            zh != null -> zh
            greek != null && cst.isNotEmpty() -> "$cst$greek"
            proper.isNotEmpty() -> proper
            else -> bayer
        }
        return name to cst
    }

    /** 拉丁属格 → 中文星座（只收录本星表里出现过的 53 个） */
    private val GENITIVE = mapOf(
        "Ursae Majoris" to "大熊座", "Tauri" to "金牛座", "Draconis" to "天龙座",
        "Eridani" to "波江座", "Geminorum" to "双子座", "Sagittarii" to "人马座",
        "Pegasi" to "飞马座", "Orionis" to "猎户座", "Leonis" to "狮子座",
        "Virginis" to "室女座", "Scorpii" to "天蝎座", "Cassiopeiae" to "仙后座",
        "Ophiuchi" to "蛇夫座", "Canis Majoris" to "大犬座", "Aquarii" to "宝瓶座",
        "Herculis" to "武仙座", "Bootis" to "牧夫座", "Cancri" to "巨蟹座",
        "Ceti" to "鲸鱼座", "Corvi" to "乌鸦座", "Arietis" to "白羊座",
        "Persei" to "英仙座", "Cephei" to "仙王座", "Centauri" to "半人马座",
        "Carinae" to "船底座", "Ursae Minoris" to "小熊座", "Capricorni" to "摩羯座",
        "Aquilae" to "天鹰座", "Librae" to "天秤座", "Aurigae" to "御夫座",
        "Lyrae" to "天琴座", "Andromedae" to "仙女座", "Crucis" to "南十字座",
        "Cygni" to "天鹅座", "Leporis" to "天兔座", "Columbae" to "天鸽座",
        "Velorum" to "船帆座", "Coronae Borealis" to "北冕座", "Canis Minoris" to "小犬座",
        "Serpentis" to "巨蛇座", "Canum Venaticorum" to "猎犬座",
        "Trianguli Australis" to "南三角座", "Trianguli" to "三角座",
        "Crateris" to "巨爵座", "Puppis" to "船尾座", "Piscis Austrini" to "南鱼座",
        "Phoenicis" to "凤凰座", "Delphini" to "海豚座", "Pavonis" to "孔雀座",
        "Equulei" to "小马座", "Gruis" to "天鹤座", "Piscium" to "双鱼座",
        "Hydrae" to "长蛇座"
    )

    private val GREEK = mapOf(
        "Alpha" to "α", "Beta" to "β", "Gamma" to "γ", "Delta" to "δ",
        "Epsilon" to "ε", "Zeta" to "ζ", "Eta" to "η", "Theta" to "θ",
        "Iota" to "ι", "Kappa" to "κ", "Lambda" to "λ", "Mu" to "μ",
        "Nu" to "ν", "Xi" to "ξ", "Omicron" to "ο", "Pi" to "π",
        "Rho" to "ρ", "Sigma" to "σ", "Tau" to "τ", "Upsilon" to "υ",
        "Phi" to "φ", "Chi" to "χ", "Psi" to "ψ", "Omega" to "ω"
    )

    /** 传统中文星名（只收录能确定的；拿不准的星走「星座+希腊字母」，不硬翻） */
    private val STAR_ZH = mapOf(
        "Sirius" to "天狼星", "Canopus" to "老人星", "Arcturus" to "大角星",
        "Vega" to "织女一", "Capella" to "五车二", "Rigel" to "参宿七",
        "Procyon" to "南河三", "Betelgeuse" to "参宿四", "Achernar" to "水委一",
        "Hadar" to "马腹一", "Agena" to "马腹一", "Altair" to "河鼓二",
        "Acrux" to "十字架二", "Aldebaran" to "毕宿五", "Antares" to "心宿二",
        "Spica" to "角宿一", "Pollux" to "北河三", "Fomalhaut" to "北落师门",
        "Deneb" to "天津四", "Mimosa" to "十字架三", "Regulus" to "轩辕十四",
        "Adhara" to "弧矢七", "Castor" to "北河二", "Gacrux" to "十字架一",
        "Shaula" to "尾宿八", "Bellatrix" to "参宿五", "Elnath" to "五车五",
        "Miaplacidus" to "南船五", "Alnilam" to "参宿二", "Alnair" to "鹤一",
        "Alnitak" to "参宿一", "Alioth" to "玉衡", "Dubhe" to "天枢",
        "Mirfak" to "天船三", "Wezen" to "弧矢一", "Sargas" to "尾宿五",
        "Kaus Australis" to "箕宿三", "Avior" to "海石一", "Alkaid" to "摇光",
        "Menkalinan" to "五车三", "Atria" to "三角形三", "Alhena" to "井宿三",
        "Peacock" to "孔雀十一", "Mirzam" to "军市一", "Alphard" to "星宿一",
        "Algieba" to "轩辕十二", "Hamal" to "娄宿三", "Diphda" to "土司空",
        "Deneb Kaitos" to "土司空", "Nunki" to "斗宿四", "Menkent" to "库楼三",
        "Alpheratz" to "壁宿二", "Sirrah" to "壁宿二", "Mirach" to "奎宿九",
        "Saiph" to "参宿六", "Kochab" to "北极二", "Rasalhague" to "侯",
        "Algol" to "大陵五", "Denebola" to "五帝座一", "Mizar" to "开阳",
        "Alphecca" to "贯索四", "Sadr" to "天津一", "Scheat" to "室宿二",
        "Markab" to "室宿一", "Vindemiatrix" to "东次将", "Unukalhai" to "蜀",
        "Eltanin" to "天棓四", "Rastaban" to "天棓三", "Alcor" to "辅",
        "Phecda" to "天玑", "Megrez" to "天权", "Merak" to "天璇",
        "Thuban" to "右枢", "Polaris" to "勾陈一", "Alcyone" to "昴宿六",
        "Sadalsuud" to "虚宿一", "Sadalmelik" to "危宿一", "Algenib" to "壁宿一",
        "Enif" to "危宿三", "Aludra" to "弧矢二", "Tarazed" to "河鼓三",
        "Alshain" to "河鼓一", "Sabik" to "天市右垣十一", "Rasalgethi" to "帝座",
        "Zubenelgenubi" to "氐宿一", "Zubeneschamali" to "氐宿四",
        "Schedar" to "王良四", "Caph" to "王良一", "Ruchbah" to "阁道三",
        "Tsih" to "策", "Segin" to "阁道二", "Alderamin" to "天钩五",
        "Seginus" to "招摇", "Izar" to "梗河一", "Muphrid" to "右摄提一",
        "Zosma" to "西上相", "Algorab" to "轸宿三", "Kraz" to "轸宿四",
        "Minkar" to "轸宿二", "Alchiba" to "轸宿一", "Gienah" to "轸宿一",
        "Menkar" to "天囷一", "Mira" to "蒭藁增二", "Dabih" to "牛宿一",
        "Algedi" to "牛宿二", "Albireo" to "辇道增七"
    )

    /** 著名梅西耶天体的中文名（其余只显示 M 号，编号本身就是国际通用名） */
    private val MESSIER_ZH = mapOf(
        1 to "蟹状星云", 6 to "蝴蝶星团", 7 to "托勒密星团", 8 to "礁湖星云",
        11 to "野鸭星团", 13 to "武仙座球状星团", 16 to "鹰状星云", 17 to "欧米伽星云",
        20 to "三裂星云", 27 to "哑铃星云", 31 to "仙女座大星系", 33 to "三角座星系",
        42 to "猎户座大星云", 44 to "蜂巢星团", 45 to "昴星团", 51 to "涡状星系",
        57 to "环状星云", 63 to "向日葵星系", 64 to "黑眼星系", 76 to "小哑铃星云",
        81 to "波德星系", 82 to "雪茄星系", 83 to "南风车星系", 97 to "猫头鹰星云",
        101 to "风车星系", 104 to "草帽星系"
    )

    /** 供日志用的统计字符串 */
    fun summary(): String =
        String.format(Locale.US, "星表：亮星 %d、梅西耶 %d、NGC %d", stars.size, messier.size, ngc.size)
}
