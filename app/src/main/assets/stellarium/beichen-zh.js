/*
 * 地平线上 · 星图中文词条表
 * 引擎通过 translateFn(domain, text) 把待显示文本交给适配层，这里返回中文。
 * 覆盖：太阳系天体、88 星座、常见亮星、深空天体类型与 UI 词汇。
 * 未命中的词条原样返回（英文），并通过 BeichenSky.untranslated() 可查询以补全。
 */
(function () {
  "use strict";
  var D = {};

  function add(arr) {
    for (var i = 0; i < arr.length; i++) {
      var kv = arr[i].split("|");
      if (kv.length === 2) D[kv[0]] = kv[1];
    }
  }

  // 太阳系 / 天体
  add([
    "Sun|太阳", "Moon|月球", "Mercury|水星", "Venus|金星", "Earth|地球",
    "Mars|火星", "Jupiter|木星", "Saturn|土星", "Uranus|天王星", "Neptune|海王星",
    "Pluto|冥王星", "Ceres|谷神星", "Comet|彗星", "Asteroid|小行星",
    "Meteor|流星", "Meteor shower|流星雨", "Planet|行星", "Moons|卫星",
    "Solar System|太阳系", "Milky Way|银河", "Galaxy|星系", "Nebula|星云",
    "Globular cluster|球状星团", "Open cluster|疏散星团", "Planetary nebula|行星状星云",
    "Supernova remnant|超新星遗迹", "Galaxy cluster|星系团", "Star cluster|星团",
    "Dark nebula|暗星云", "Reflection nebula|反射星云", "Emission nebula|发射星云",
    "Double star|双星", "Variable star|变星", "Black hole|黑洞"
  ]);

  // 88 星座（拉丁名 -> 中文）
  add([
    "Andromeda|仙女座", "Antlia|唧筒座", "Apus|天燕座", "Aquarius|宝瓶座",
    "Aquila|天鹰座", "Ara|天坛座", "Aries|白羊座", "Auriga|御夫座",
    "Bootes|牧夫座", "Caelum|雕具座", "Camelopardalis|鹿豹座", "Cancer|巨蟹座",
    "Canes Venatici|猎犬座", "Canis Major|大犬座", "Canis Minor|小犬座", "Capricornus|摩羯座",
    "Carina|船底座", "Cassiopeia|仙后座", "Centaurus|半人马座", "Cepheus|仙王座",
    "Cetus|鲸鱼座", "Chamaeleon|蝘蜓座", "Circinus|圆规座", "Columba|天鸽座",
    "Coma Berenices|后发座", "Corona Australis|南冕座", "Corona Borealis|北冕座",
    "Corvus|乌鸦座", "Crater|巨爵座", "Crux|南十字座", "Cygnus|天鹅座",
    "Delphinus|海豚座", "Dorado|剑鱼座", "Draco|天龙座", "Equuleus|小马座",
    "Eridanus|波江座", "Fornax|天炉座", "Gemini|双子座", "Grus|天鹤座",
    "Hercules|武仙座", "Horologium|时钟座", "Hydra|长蛇座", "Hydrus|水蛇座",
    "Indus|印第安座", "Lacerta|蝎虎座", "Leo|狮子座", "Leo Minor|小狮座",
    "Lepus|天兔座", "Libra|天秤座", "Lupus|豺狼座", "Lynx|天猫座",
    "Lyra|天琴座", "Mensa|山案座", "Microscopium|显微镜座", "Monoceros|麒麟座",
    "Musca|苍蝇座", "Norma|矩尺座", "Octans|南极座", "Ophiuchus|蛇夫座",
    "Orion|猎户座", "Pavo|孔雀座", "Pegasus|飞马座", "Perseus|英仙座",
    "Phoenix|凤凰座", "Pictor|绘架座", "Pisces|双鱼座", "Piscis Austrinus|南鱼座",
    "Puppis|船尾座", "Pyxis|罗盘座", "Reticulum|网罟座", "Sagitta|天箭座",
    "Sagittarius|人马座", "Scorpius|天蝎座", "Sculptor|玉夫座", "Scutum|盾牌座",
    "Serpens|巨蛇座", "Sextans|六分仪座", "Taurus|金牛座", "Telescopium|望远镜座",
    "Triangulum|三角座", "Triangulum Australe|南三角座", "Tucana|杜鹃座",
    "Ursa Major|大熊座", "Ursa Minor|小熊座", "Vela|船帆座", "Virgo|室女座",
    "Volans|飞鱼座", "Vulpecula|狐狸座"
  ]);

  // 常见亮星
  add([
    "Sirius|天狼星", "Canopus|老人星", "Arcturus|大角星", "Vega|织女星",
    "Capella|五车二", "Rigel|参宿七", "Procyon|南河三", "Betelgeuse|参宿四",
    "Achernar|水委一", "Hadar|马腹一", "Altair|牛郎星", "Aldebaran|毕宿五",
    "Antares|心宿二", "Spica|角宿一", "Pollux|北河三", "Fomalhaut|北落师门",
    "Deneb|天津四", "Mimosa|十字架二", "Regulus|轩辕十四", "Adhara|弧矢七",
    "Castor|北河二", "Shaula|尾宿八", "Bellatrix|参宿五", "Elnath|五车五",
    "Miaplacidus|南船五", "Alnilam|参宿二", "Alnair|鹤一", "Alioth|玉衡",
    "Dubhe|天枢", "Mirfak|天船三", "Wezen|弧矢一", "Kaus Australis|箕宿三",
    "Avior|海石一", "Alkaid|摇光", "Schedar|王良四", "Nunki|斗宿四",
    "Menkent|库楼三", "Alpheratz|壁宿二", "Mirach|奎宿九", "Algol|大陵五",
    // 补充常见亮星 / 拱极星
    "Alderamin|天钩五", "Alfirk|天钩四", "Errai|少尉", "Polaris|北极星",
    "Thuban|右枢", "Kochab|北极二", "Pherkad|北极三", "Mizar|开阳",
    "Alcor|辅", "Rasalhague|侯", "Denebola|五帝座一", "Alphecca|贯索四",
    "Gienah|天津九", "Sadr|天津一", "Albireo|辇道增七", "Tarazed|河鼓三",
    "Alshain|河鼓二", "Enif|危宿三", "Markab|室宿一", "Scheat|室宿二",
    "Algenib|壁宿一", "Hamal|娄宿三", "Sheratan|娄宿二", "Menkar|天囷一",
    "Almach|天大将军一", "Elnath|五车五", "Mirfak|天船三", "Capella|五车二",
    "Bellatrix|参宿五", "Saiph|参宿六", "Rigel|参宿七", "Betelgeuse|参宿四",
    "Wesen|弧矢一", "Wezen|弧矢一", "Aludra|弧矢二", "Naos|弧矢七",
    "Canopus|老人星", "Miaplacidus|南船五", "Regor|南船二", "Suhail|天记",
    "Acrux|十字架二", "Gacrux|十字架一", "Mimosa|十字架三", "Imai|十字架三",
    "Hadar|马腹一", "Rigil Kentaurus|南门二", "Rigil Kent|南门二",
    "Alpha Centauri|南门二", "Beta Centauri|马腹一", "Fomalhaut|北落师门",
    "Diphda|土司空", "Achernar|水委一", "Canopus|老人星",
    "Alnair|鹤一", "Peacock|孔雀十一", "Atria|三角形三",
    "Vega|织女星", "Deneb|天津四", "Altair|牛郎星", "Sirius|天狼星",
    "Procyon|南河三", "Arcturus|大角星", "Spica|角宿一", "Antares|心宿二",
    "Aldebaran|毕宿五", "Pollux|北河三", "Castor|北河二", "Regulus|轩辕十四"
  ]);

  // UI / 其它
  add([
    "North|北", "South|南", "East|东", "West|西",
    "N|北", "S|南", "E|东", "W|西",
    "zenith|天顶", "nadir|天底", "horizon|地平线", "meridian|子午线",
    "Constellations|星座", "Stars|恒星", "Planets|行星", "Deep sky|深空",
    "Landscape|地景", "Atmosphere|大气", "Grid|网格", "Cardinal points|方位点"
  ]);

  var untranslated = {};

  // 小写索引：引擎常传全大写星名（MIRACH/CAPELLA），需大小写不敏感匹配。
  var LOWER = {};
  for (var k in D) if (Object.prototype.hasOwnProperty.call(D, k)) LOWER[k.toLowerCase()] = D[k];

  // 拜耳命名：希腊字母 + 星座属格，如 "Zeta Ursae Majoris" -> "大熊座 ζ"。
  var GREEK = {
    alpha: "α", beta: "β", gamma: "γ", delta: "δ", epsilon: "ε", zeta: "ζ",
    eta: "η", theta: "θ", iota: "ι", kappa: "κ", lambda: "λ", mu: "μ",
    nu: "ν", xi: "ξ", omicron: "ο", pi: "π", rho: "ρ", sigma: "σ",
    tau: "τ", upsilon: "υ", phi: "φ", chi: "χ", psi: "ψ", omega: "ω"
  };
  // 星座属格（拉丁所有格 -> 中文星座名）。引擎拜耳名用属格形式。
  var GENITIVE = {
    "andromedae": "仙女座", "antliae": "唧筒座", "apodis": "天燕座", "aquarii": "宝瓶座",
    "aquilae": "天鹰座", "arae": "天坛座", "arietis": "白羊座", "aurigae": "御夫座",
    "bootis": "牧夫座", "botes": "牧夫座", "caeli": "雕具座", "camelopardalis": "鹿豹座",
    "canceri": "巨蟹座", "canum venaticorum": "猎犬座", "canis majoris": "大犬座",
    "canis minoris": "小犬座", "capricorni": "摩羯座", "carinae": "船底座",
    "cassiopeiae": "仙后座", "centauri": "半人马座", "ceph ei": "仙王座", "cephei": "仙王座",
    "ceti": "鲸鱼座", "chamaeleontis": "蝘蜓座", "circini": "圆规座", "columbae": "天鸽座",
    "comae berenices": "后发座", "coronae australis": "南冕座", "coronae borealis": "北冕座",
    "corvi": "乌鸦座", "crateris": "巨爵座", "crucis": "南十字座", "cygni": "天鹅座",
    "delphini": "海豚座", "doradus": "剑鱼座", "draconis": "天龙座", "equulei": "小马座",
    "eridani": "波江座", "fornacis": "天炉座", "geminorum": "双子座", "gruis": "天鹤座",
    "herculis": "武仙座", "horologii": "时钟座", "hydrae": "长蛇座", "hydri": "水蛇座",
    "indi": "印第安座", "lacertae": "蝎虎座", "leonis": "狮子座", "leonoris minoris": "小狮座",
    "leonis minoris": "小狮座", "leporis": "天兔座", "librae": "天秤座", "lupi": "豺狼座",
    "lyncis": "天猫座", "lyrae": "天琴座", "mensae": "山案座", "microscopii": "显微镜座",
    "monocerotis": "麒麟座", "muscae": "苍蝇座", "normae": "矩尺座", "octantis": "南极座",
    "ophiuchi": "蛇夫座", "orionis": "猎户座", "pavonis": "孔雀座", "pegasi": "飞马座",
    "persei": "英仙座", "phoenicis": "凤凰座", "pictoris": "绘架座", "piscium": "双鱼座",
    "piscis austrini": "南鱼座", "puppis": "船尾座", "pyxidis": "罗盘座", "reticuli": "网罟座",
    "sagittae": "天箭座", "sagittarii": "人马座", "scorpii": "天蝎座", "sculptoris": "玉夫座",
    "scuti": "盾牌座", "serpentis": "巨蛇座", "sextantis": "六分仪座", "tauri": "金牛座",
    "telescopii": "望远镜座", "trianguli": "三角座", "trianguli australis": "南三角座",
    "tucanae": "杜鹃座", "ursae majoris": "大熊座", "ursae minoris": "小熊座",
    "velorum": "船帆座", "virginis": "室女座", "volantis": "飞鱼座", "vulpeculae": "狐狸座"
  };

  function translateBayer(t) {
    // 形如 "Zeta Ursae Majoris" / "zeta Ursae Majoris" / "α UMa"
    var m = /^([A-Za-zα-ω]+)\s+(.+)$/.exec(t);
    if (!m) return null;
    var greek = GREEK[m[1].toLowerCase()];
    if (!greek) return null;
    var gen = m[2].trim().toLowerCase().replace(/\s+/g, " ");
    var constellation = GENITIVE[gen];
    if (!constellation) return null;
    return constellation + " " + greek;
  }

  // ---- 中文 -> 拉丁反向索引：供搜索把中文名还原成引擎可识别的 designation ----
  var REVERSE = {};
  for (var rk in D) {
    if (!Object.prototype.hasOwnProperty.call(D, rk)) continue;
    var zh = D[rk];
    // 多拉丁对应同一中文时保留第一个；像「木星」这类唯一映射稳定命中。
    if (!REVERSE[zh]) REVERSE[zh] = rk;
  }
  var GREEK_REV = {};
  for (var gk in GREEK) GREEK_REV[GREEK[gk]] = gk;
  var GEN_REV = {};
  for (var gn in GENITIVE) GEN_REV[GENITIVE[gn]] = gn;

  /** 把中文名还原为拉丁 designation；已经是拉丁/编号则原样返回。 */
  function toLatin(text) {
    if (!text) return text;
    var t = String(text).trim();
    if (Object.prototype.hasOwnProperty.call(REVERSE, t)) return REVERSE[t];
    // 中文拜耳名：「大熊座 ζ」/「大熊座ζ」 -> "Zeta Ursae Majoris"
    var m = /^(.+?座)\s*([α-ω])$/.exec(t);
    if (m && GEN_REV[m[1]] && GREEK_REV[m[2]]) {
      var g = GREEK_REV[m[2]];
      g = g.charAt(0).toUpperCase() + g.slice(1);
      return g + " " + GEN_REV[m[1]];
    }
    return t; // 拉丁名/编号（Jupiter、M 31、NGC 224）原样
  }

  window.BeichenZH = {
    translate: function (domain, text) {
      if (!text) return text;
      // 引擎有时传 "NAME Sirius" / "NAME Andromeda" 之类前缀，先剥离再查。
      var t = String(text);
      var m = /^NAME\s+(.+)$/.exec(t);
      if (m) t = m[1];
      t = t.trim();
      // 1) 精确匹配
      if (Object.prototype.hasOwnProperty.call(D, t)) return D[t];
      // 2) 大小写不敏感匹配（MIRACH / CAPELLA）
      var low = t.toLowerCase();
      if (Object.prototype.hasOwnProperty.call(LOWER, low)) return LOWER[low];
      // 3) 拜耳命名（Zeta Ursae Majoris -> 大熊座 ζ）
      var bayer = translateBayer(t);
      if (bayer) return bayer;
      // 记录未翻译文本，便于后续补全（限量避免内存膨胀）。
      if (t && Object.keys(untranslated).length < 500) untranslated[t] = 1;
      return text;
    },
    toLatin: toLatin,
    /** 中文 -> 拉丁词条，供搜索联想使用。 */
    entries: function () {
      var a = [];
      for (var zh in REVERSE) {
        if (Object.prototype.hasOwnProperty.call(REVERSE, zh)) {
          a.push({ zh: zh, latin: REVERSE[zh] });
        }
      }
      return a;
    },
    untranslated: function () { return Object.keys(untranslated); },
    size: function () { return Object.keys(D).length; }
  };
})();
