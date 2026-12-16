/*
 * 地平线上 · 星图中文词条表（原生 Stellarium Web Engine 翻译层）
 * ------------------------------------------------------------------
 * 引擎按 HIP 或深空星表第一标识绘制原生标签。搜索与信息卡也加载同一份
 * western/index.json，内置词典用于翻译、别名扩展及星表加载失败时的回退。
 *
 * 覆盖：
 *   1. 太阳系天体（太阳、月球、八大行星、冥王星、主要卫星与小天体）
 *   2. 全部 88 星座（同时覆盖拉丁学名 native 与英文俗名 english）
 *   3. 200+ 常见亮星 / 拱极星 / 著名变星双星（IAU 标准名）
 *   4. 拜耳命名自动转写（全称属格如 "Zeta Ursae Majoris" 与 IAU 缩写如 "α Ori" -> "猎户座 α"）
 *   5. 梅西耶 M1–M110 及著名深空天体（英文俗名与 M 编号均支持）
 *   6. 方位与 UI 词条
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

  // 1. 太阳系与天体分类
  add([
    "Sun|太阳", "Moon|月球", "Mercury|水星", "Venus|金星", "Earth|地球",
    "Mars|火星", "Jupiter|木星", "Saturn|土星", "Uranus|天王星", "Neptune|海王星",
    "Pluto|冥王星", "Ceres|谷神星", "Vesta|灶神星", "Pallas|智神星", "Juno|婚神星",
    "Io|木卫一", "Europa|木卫二", "Ganymede|木卫三", "Callisto|木卫四",
    "Titan|土卫六", "Enceladus|土卫二", "Rhea|土卫五", "Iapetus|土卫八",
    "Dione|土卫四", "Tethys|土卫三", "Mimas|土卫一", "Phobos|火卫一", "Deimos|火卫二",
    "Triton|海卫一", "Charon|冥卫一", "Titania|天卫三", "Oberon|天卫四",
    "Comet|彗星", "Asteroid|小行星", "Meteor|流星", "Meteor shower|流星雨",
    "Planet|行星", "Moons|卫星", "Solar System|太阳系", "Milky Way|银河",
    "Galaxy|星系", "Nebula|星云", "Globular cluster|球状星团", "Open cluster|疏散星团",
    "Planetary nebula|行星状星云", "Supernova remnant|超新星遗迹", "Galaxy cluster|星系团",
    "Star cluster|星团", "Dark nebula|暗星云", "Reflection nebula|反射星云",
    "Emission nebula|发射星云", "Double star|双星", "Variable star|变星", "Black hole|黑洞"
  ]);

  // 2. 全部 88 星座（拉丁学名 native -> 中文）
  add([
    "Andromeda|仙女座", "Antlia|唧筒座", "Apus|天燕座", "Aquarius|宝瓶座",
    "Aquila|天鹰座", "Ara|天坛座", "Aries|白羊座", "Auriga|御夫座",
    "Bootes|牧夫座", "Boötes|牧夫座", "Caelum|雕具座", "Camelopardalis|鹿豹座", "Cancer|巨蟹座",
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

  // 2b. 88 星座英文俗名（skycultures/western/index.json 的 common_name.english）
  add([
    "Eagle|天鹰座", "Chained Maiden|仙女座", "Altar|天坛座", "Scales|天秤座",
    "Sea Monster|鲸鱼座", "Ram|白羊座", "Shield|盾牌座", "Compass|罗盘座",
    "Herdsman|牧夫座", "Engraving Tool|雕具座", "Chameleon|蝘蜓座", "Crab|巨蟹座",
    "Sea Goat|摩羯座", "Keel|船底座", "Seated Queen|仙后座", "Centaur|半人马座",
    "King|仙王座", "Bernice's Hair|后发座", "Berenice's Hair|后发座", "Hunting Dogs|猎犬座",
    "Charioteer|御夫座", "Dove|天鸽座", "Cup|巨爵座", "Southern Crown|南冕座",
    "Northern Crown|北冕座", "Crow|乌鸦座", "Southern Cross|南十字座", "Swan|天鹅座",
    "Dolphin|海豚座", "Swordfish|剑鱼座", "Dragon|天龙座", "Carpenter's Square|矩尺座",
    "River|波江座", "Arrow|天箭座", "Furnace|天炉座", "Twins|双子座",
    "Giraffe|鹿豹座", "Great Dog|大犬座", "Great Bear|大熊座", "Crane|天鹤座",
    "Clock|时钟座", "Female Water Snake|长蛇座", "Male Water Snake|水蛇座", "Indian|印第安座",
    "Lizard|蝎虎座", "Unicorn|麒麟座", "Hare|天兔座", "Lion|狮子座",
    "Wolf|豺狼座", "Lyre|天琴座", "Air Pump|唧筒座", "Microscope|显微镜座",
    "Fly|苍蝇座", "Octant|南极座", "Bird of Paradise|天燕座", "Serpent Bearer|蛇夫座",
    "Hunter|猎户座", "Peacock|孔雀座", "Winged Horse|飞马座", "Painter's Easel|绘架座",
    "Hero|英仙座", "Little Horse|小马座", "Lesser Dog|小犬座", "Lesser Lion|小狮座",
    "Fox|狐狸座", "Little Bear|小熊座", "Fishes|双鱼座", "Southern Fish|南鱼座",
    "Flying Fish|飞鱼座", "Stern|船尾座", "Reticle|网罟座", "Archer|人马座",
    "Scorpion|天蝎座", "Serpent|巨蛇座", "Sextant|六分仪座", "Table Mountain|山案座",
    "Bull|金牛座", "Telescope|望远镜座", "Toucan|杜鹃座", "Triangle|三角座",
    "Southern Triangle|南三角座", "Water Bearer|宝瓶座", "Maiden|室女座", "Sails|船帆座"
  ]);

  // 3. 常见亮星 / 拱极星 / 导航星 / 著名变星与双星（IAU 专名 -> 中国传统星名）
  add([
    // 一等与极亮星
    "Sirius|天狼星", "Canopus|老人星", "Rigil Kentaurus|南门二", "Rigil Kent|南门二",
    "Toliman|南门二B", "Proxima Centauri|比邻星", "Alpha Centauri|南门二",
    "Arcturus|大角星", "Vega|织女星", "Capella|五车二", "Rigel|参宿七",
    "Procyon|南河三", "Achernar|水委一", "Betelgeuse|参宿四", "Hadar|马腹一",
    "Beta Centauri|马腹一", "Altair|牛郎星", "Acrux|十字架二", "Aldebaran|毕宿五",
    "Antares|心宿二", "Spica|角宿一", "Pollux|北河三", "Fomalhaut|北落师门",
    "Deneb|天津四", "Mimosa|十字架三", "Becrux|十字架三", "Regulus|轩辕十四",
    // 二等与三等导航星
    "Adhara|弧矢七", "Castor|北河二", "Gacrux|十字架一", "Shaula|尾宿八",
    "Bellatrix|参宿五", "Elnath|五车五", "Miaplacidus|南船五", "Alnilam|参宿二",
    "Alnair|鹤一", "Alnitak|参宿一", "Alioth|玉衡", "Dubhe|天枢",
    "Mirfak|天船三", "Wezen|弧矢一", "Wesen|弧矢一", "Sargas|尾宿五",
    "Kaus Australis|箕宿三", "Avior|海石一", "Alkaid|摇光", "Menkalinan|五车三",
    "Atria|三角形三", "Alhena|井宿三", "Peacock|孔雀十一", "Alsephina|天社一",
    "Mirzam|军市一", "Polaris|北极星", "Alphard|星宿一", "Mintaka|参宿三",
    "Schedar|王良四", "Shedar|王良四", "Almaak|天大将军一", "Almach|天大将军一",
    "Diphda|土司空", "Deneb Kaitos|土司空", "Nunki|斗宿四", "Menkent|库楼三",
    "Mirach|奎宿九", "Alpheratz|壁宿二", "Rasalhague|候", "Kochab|北极二",
    "Saiph|参宿六", "Denebola|五帝座一", "Algol|大陵五", "Tiaki|鹤二",
    "Muhlifain|库楼七", "Aspidiske|海石二", "Suhail|天记", "Alphecca|贯索四",
    "Mizar|开阳", "Alcor|辅", "Sadr|天津一", "Eltanin|天棓四", "Etamin|天棓四",
    "Naos|弧矢增二十二", "Regor|天社一", "Caph|王良一", "Dschubba|房宿三",
    "Larawag|尾宿三", "Merak|天璇", "Izar|梗河一", "Enif|危宿三",
    "Ankaa|火鸟六", "Phecda|天玑", "Sabik|宋", "Scheat|室宿二",
    "Aludra|弧矢二", "Markab|室宿一", "Gienah|轸宿一", "Acrab|房宿四",
    "Graffias|房宿四", "Alderamin|天钩五", "Ruchbah|阁道三", "Cursa|玉井三",
    "Hamal|娄宿三", "Unukalhai|蜀", "Muphrid|右摄提一", "Kaus Media|箕宿二",
    "Kaus Borealis|箕宿一", "Ascella|斗宿六", "Lesath|尾宿九", "Alniyat|心宿一",
    "Zubeneschamali|氐宿四", "Zubenelgenubi|氐宿一", "Vindemiatrix|东次将",
    "Porrima|东上相", "Algieba|轩辕十二", "Zosma|西上相", "Chertan|西次相",
    "Pherkad|北极一", "Thuban|右枢", "Rastaban|天棓三", "Altais|天厨一",
    "Albireo|辇道增七", "Fawaris|天津二", "Tarazed|河鼓三", "Alshain|河鼓一",
    "Algenib|壁宿一", "Sheratan|娄宿二", "Menkar|天囷一", "Mira|蒭藁增二",
    "Baten Kaitos|天仓四", "Megrez|天权", "Cor Caroli|常陈一", "Chara|常陈四",
    "Rasalgethi|帝座", "Kornephoros|河中", "Cebalrai|宗正一", "Sadalmelik|危宿一",
    "Sadalsuud|虚宿一", "Skat|羽林军二十六", "Deneb Algedi|垒壁阵四", "Dabih|牛宿一",
    "Algedi|牛宿二", "Nashira|垒壁阵三", "Alfirk|天钩四", "Errai|少卫增八",
    "Garnet Star|造父四", "Imai|十字架四", "Arneb|厕一", "Nihal|厕二",
    "Phact|丈人一", "Wazn|丈人二", "Zaurak|天苑一", "Acamar|天园六",
    "Rana|天苑三", "Alcyone|昴宿六", "Atlas|昴宿七", "Electra|昴宿一",
    "Maia|昴宿四", "Merope|昴宿五", "Taygeta|昴宿二", "Pleione|昴宿增十二",
    "Mebsuta|井宿五", "Tejat|井宿一", "Propus|钺", "Wasat|天樽二",
    "Mekbuda|井宿七", "Gomeisa|南河二", "Acubens|柳宿增三", "Tarf|柳宿增十",
    "Alkes|翼宿一", "Algorab|轸宿三", "Kraz|轸宿四", "Minkar|轸宿二",
    "Alchiba|右辖", "Segin|阁道二", "Navi|策", "Hassaleh|五车一",
    "Almaaz|柱一", "Alrescha|外屏七", "Sualocin|瓠瓜一", "Rotanev|瓠瓜四",
    "Sham|左旗一", "Edasich|左枢", "Giausar|紫微右垣二", "Alula Borealis|三台下台一",
    "Alula Australis|三台下台二", "Tania Borealis|三台中台一", "Tania Australis|三台中台二",
    "Talitha|三台上台一", "Muscida|内阶一", "Nekkar|七公增五", "Seginus|招摇",
    "Subra|轩辕十五", "Rasalas|轩辕九", "Adhafera|轩辕十一", "Zavijava|右执法",
    "Heze|角宿二", "Auva|东次相", "Syrma|亢宿一", "Brachium|氐宿三",
    "Albaldah|建一", "Nash|箕宿一", "Polis|斗宿二", "Sadachbia|坟墓一",
    "Albali|女宿一", "Matar|离宫四", "Homam|雷电一", "Mesarthim|娄宿一",
    "Furud|孙增一", "Muliphein|天狼增四", "Gienah Cygni|天津九"
  ]);

  // 4. 梅西耶 M1–M110 及著名深空天体（英文俗名 + M 编号 -> 中文）
  add([
    "Crab Nebula|蟹状星云", "Butterfly Cluster|蝴蝶星团", "Ptolemy Cluster|托勒密星团",
    "Lagoon Nebula|礁湖星云", "Wild Duck Cluster|野鸭星团", "Hercules Cluster|武仙座球状星团",
    "Great Globular Cluster in Hercules|武仙座大球状星团", "Great Pegasus Cluster|飞马座球状星团",
    "Eagle Nebula|鹰状星云", "Omega Nebula|天鹅星云", "Swan Nebula|天鹅星云",
    "Trifid Nebula|三裂星云", "Sagittarius Cluster|人马座球状星团", "Dumbbell Nebula|哑铃星云",
    "Andromeda Galaxy|仙女座星系", "Triangulum Galaxy|三角座星系", "Orion Nebula|猎户座大星云",
    "Great Orion Nebula|猎户座大星云", "De Mairan's Nebula|德梅朗星云",
    "Beehive Cluster|蜂巢星团", "Praesepe|蜂巢星团", "Pleiades|昴星团",
    "Seven Sisters|昴星团", "Whirlpool Galaxy|涡状星系", "Ring Nebula|环状星云",
    "Sunflower Galaxy|向日葵星系", "Black Eye Galaxy|黑眼星系", "Phantom Galaxy|幻影星系",
    "Little Dumbbell Nebula|小哑铃星云", "Cetus A|鲸鱼座A星系",
    "Bode's Galaxy|波德星系", "Cigar Galaxy|雪茄星系", "Southern Pinwheel Galaxy|南风车星系",
    "Virgo A|室女座A星系", "Owl Nebula|猫头鹰星云", "Pinwheel Galaxy|风车星系",
    "Sombrero Galaxy|草帽星系", "Spindle Galaxy|纺锤星系", "Messier 110|仙女座矮星系",
    "North America Nebula|北美洲星云", "Pelican Nebula|鹈鹕星云", "Rosette Nebula|玫瑰星云",
    "Veil Nebula|面纱星云", "Eastern Veil Nebula|东面纱星云", "Western Veil Nebula|西面纱星云",
    "Carina Nebula|船底座大星云", "Eta Carinae Nebula|船底座大星云", "Tarantula Nebula|蜘蛛星云",
    "Omega Centauri|半人马座ω星团", "47 Tucanae|杜鹃座47", "Double Cluster|英仙座双星团",
    "Horsehead Nebula|马头星云", "Flame Nebula|火焰星云", "California Nebula|加利福尼亚星云",
    "Heart Nebula|心脏星云", "Soul Nebula|灵魂星云", "Pacman Nebula|吃豆人星云",
    "Bubble Nebula|气泡星云", "Elephant's Trunk Nebula|象鼻星云", "Helix Nebula|螺旋星云",
    "Cat's Eye Nebula|猫眼星云", "Sculptor Galaxy|玉夫座星系", "Centaurus A|半人马座A星系",
    "Large Magellanic Cloud|大麦哲伦星系", "Small Magellanic Cloud|小麦哲伦星系",
    "Coalsack Nebula|煤袋星云", "Jewel Box|珠宝盒星团", "Hyades|毕星团",
    "Iris Nebula|鸢尾花星云", "Cocoon Nebula|茧星云", "Wizard Nebula|巫师星云",
    "Cone Nebula|锥状星云", "Christmas Tree Cluster|圣诞树星团", "Flaming Star Nebula|火焰星星云",
    "Witch Head Nebula|女巫头星云", "Eskimo Nebula|爱斯基摩星云", "Blinking Planetary|眨眼星云",
    "Crescent Nebula|新月星云", "Thor's Helmet|雷神头盔星云", "Seagull Nebula|海鸥星云",
    "Jellyfish Nebula|水母星云", "Monkey Head Nebula|猴头星云", "Tadpole Nebula|蝌蚪星云",
    "NGC 7000|北美洲星云", "NGC7000|北美洲星云",
    "NGC 2244|玫瑰星云疏散星团", "NGC 2237|玫瑰星云",
    "NGC 6960|西面纱星云", "NGC 6992|东面纱星云",
    "NGC 7293|螺旋星云", "NGC 6543|猫眼星云",
    "NGC 2024|火焰星云", "IC 434|马头星云",
    "NGC 1499|加利福尼亚星云", "IC 1805|心脏星云", "IC 1848|灵魂星云"
  ]);

  // 5. 方位 / 网格 / UI 词条
  add([
    "North|北", "South|南", "East|东", "West|西",
    "N|北", "S|南", "E|东", "W|西",
    "NE|东北", "NW|西北", "SE|东南", "SW|西南",
    "zenith|天顶", "nadir|天底", "horizon|地平线", "meridian|子午线",
    "Constellations|星座", "Stars|恒星", "Planets|行星", "Deep sky|深空",
    "Landscape|地景", "Atmosphere|大气", "Grid|网格", "Cardinal points|方位点"
  ]);

  // 编号交叉表 https://en.wikipedia.org/wiki/List_of_Messier_objects
  // J2000 坐标（度）沿用项目中的 ofrohn/d3-celestial messier.json，仅供引擎未加载瓦片时定位。
  // 无通用中文名时用星座与类型描述，始终保留编号用于消歧。M102 采用 NGC 5866。
  var catalog = Object.create(null);
  var byName = Object.create(null);
  function normalizeId(text) {
    return text.trim().replace(/^(messier|m|ngc|ic|hip|c)\s*0*(\d+)$/i, function (_, prefix, num) {
      return (prefix.toLowerCase() === "messier" ? "M" : prefix.toUpperCase()) + " " + num;
    });
  }
  [
    ["M 1", "NGC 1952", "蟹状星云", 83.625, 22.0167],
    ["M 2", "NGC 7089", "宝瓶座球状星团", -36.625, -0.8167],
    ["M 3", "NGC 5272", "猎犬座球状星团", -154.45, 28.3833],
    ["M 4", "NGC 6121", "天蝎座球状星团", -114.1, -26.5333],
    ["M 5", "NGC 5904", "巨蛇座球状星团", -130.35, 2.0833],
    ["M 6", "NGC 6405", "蝴蝶星团", -94.9751, -32.2167],
    ["M 7", "NGC 6475", "托勒密星团", -91.525, -34.8167],
    ["M 8", "NGC 6523", "礁湖星云", -89.05, -24.3833],
    ["M 9", "NGC 6333", "蛇夫座球状星团", -100.2, -18.5167],
    ["M 10", "NGC 6254", "蛇夫座球状星团", -105.7249, -4.1],
    ["M 11", "NGC 6705", "野鸭星团", -77.225, -6.2667],
    ["M 12", "NGC 6218", "蛇夫座球状星团", -108.1999, -1.95],
    ["M 13", "NGC 6205", "武仙座星团", -109.575, 36.4667],
    ["M 14", "NGC 6402", "蛇夫座球状星团", -95.5999, -3.25],
    ["M 15", "NGC 7078", "飞马座星团", -37.5, 12.1667],
    ["M 16", "NGC 6611", "鹰状星云", -85.3, -13.7833],
    ["M 17", "NGC 6618", "天鹅星云", -84.8, -16.1833],
    ["M 18", "NGC 6613", "人马座疏散星团", -85.0249, -17.1333],
    ["M 19", "NGC 6273", "蛇夫座球状星团", -104.35, -26.2667],
    ["M 20", "NGC 6514", "三裂星云", -89.3501, -23.0333],
    ["M 21", "NGC 6531", "人马座疏散星团", -88.8499, -22.5],
    ["M 22", "NGC 6656", "人马座星团", -80.8999, -23.9],
    ["M 23", "NGC 6494", "人马座疏散星团", -90.7999, -19.0167],
    ["M 24", "IC 4715", "人马座小恒星云", -85.775, -18.4833],
    ["M 25", "IC 4725", "人马座疏散星团", -82.1, -19.25],
    ["M 26", "NGC 6694", "盾牌座疏散星团", -78.7001, -9.4],
    ["M 27", "NGC 6853", "哑铃星云", -60.1001, 22.7167],
    ["M 28", "NGC 6626", "人马座球状星团", -83.875, -24.8667],
    ["M 29", "NGC 6913", "天鹅座疏散星团", -54.025, 38.5333],
    ["M 30", "NGC 7099", "摩羯座球状星团", -34.9001, -23.1833],
    ["M 31", "NGC 224", "仙女座星系", 10.6751, 41.2667],
    ["M 32", "NGC 221", "仙女座矮星系", 10.6751, 40.8667],
    ["M 33", "NGC 598", "三角座星系", 23.475, 30.65],
    ["M 34", "NGC 1039", "英仙座疏散星团", 40.5, 42.7833],
    ["M 35", "NGC 2168", "双子座疏散星团", 92.2249, 24.3333],
    ["M 36", "NGC 1960", "御夫座疏散星团", 84.0251, 34.1333],
    ["M 37", "NGC 2099", "御夫座疏散星团", 88.1, 32.55],
    ["M 38", "NGC 1912", "御夫座疏散星团", 82.175, 35.8333],
    ["M 39", "NGC 7092", "天鹅座疏散星团", -36.9499, 48.4333],
    ["M 40", "", "温尼克双星", -174.4001, 58.0833],
    ["M 41", "NGC 2287", "大犬座疏散星团", 101.75, -20.7333],
    ["M 42", "NGC 1976", "猎户座大星云", 83.85, -5.45],
    ["M 43", "NGC 1982", "德梅朗星云", 83.9, -5.2667],
    ["M 44", "NGC 2632", "蜂巢星团", 130.025, 19.9833],
    ["M 45", "", "昴星团", 56.75, 24.1167],
    ["M 46", "NGC 2437", "船尾座疏散星团", 115.4501, -14.8167],
    ["M 47", "NGC 2422", "船尾座疏散星团", 114.15, -14.5],
    ["M 48", "NGC 2548", "长蛇座疏散星团", 123.45, -5.8],
    ["M 49", "NGC 4472", "室女座椭圆星系", -172.5499, 8],
    ["M 50", "NGC 2323", "麒麟座疏散星团", 105.8, -8.3333],
    ["M 51", "NGC 5194", "涡状星系", -157.5251, 47.2],
    ["M 52", "NGC 7654", "仙后座疏散星团", -8.95, 61.5833],
    ["M 53", "NGC 5024", "后发座球状星团", -161.775, 18.1667],
    ["M 54", "NGC 6715", "人马座球状星团", -76.2251, -30.4833],
    ["M 55", "NGC 6809", "人马座球状星团", -65, -30.9667],
    ["M 56", "NGC 6779", "天琴座球状星团", -70.85, 30.1833],
    ["M 57", "NGC 6720", "环状星云", -76.6001, 33.0333],
    ["M 58", "NGC 4579", "室女座星系", -170.575, 11.8167],
    ["M 59", "NGC 4621", "室女座椭圆星系", -169.5, 11.65],
    ["M 60", "NGC 4649", "室女座椭圆星系", -169.075, 11.55],
    ["M 61", "NGC 4303", "室女座螺旋星系", -174.525, 4.4667],
    ["M 62", "NGC 6266", "蛇夫座球状星团", -104.7, -30.1167],
    ["M 63", "NGC 5055", "向日葵星系", -161.05, 42.0333],
    ["M 64", "NGC 4826", "黑眼星系", -165.825, 21.6833],
    ["M 65", "NGC 3623", "狮子座星系", 169.725, 13.0833],
    ["M 66", "NGC 3627", "狮子座星系", 170.0501, 12.9833],
    ["M 67", "NGC 2682", "巨蟹座疏散星团", 132.6, 11.8167],
    ["M 68", "NGC 4590", "长蛇座球状星团", -170.1251, -26.75],
    ["M 69", "NGC 6637", "人马座球状星团", -82.15, -32.35],
    ["M 70", "NGC 6681", "人马座球状星团", -79.2, -32.3],
    ["M 71", "NGC 6838", "天箭座球状星团", -61.5499, 18.7833],
    ["M 72", "NGC 6981", "宝瓶座球状星团", -46.6249, -12.5333],
    ["M 73", "NGC 6994", "宝瓶座四星群", -45.2749, -12.6333],
    ["M 74", "NGC 628", "幻影星系", 24.1751, 15.7833],
    ["M 75", "NGC 6864", "人马座球状星团", -58.475, -21.9167],
    ["M 76", "NGC 650", "小哑铃星云", 25.6001, 51.5667],
    ["M 77", "NGC 1068", "鲸鱼座螺旋星系", 40.6751, -0.0167],
    ["M 78", "NGC 2068", "猎户座反射星云", 86.675, 0.05],
    ["M 79", "NGC 1904", "天兔座球状星团", 81.125, -24.55],
    ["M 80", "NGC 6093", "天蝎座球状星团", -115.7501, -22.9833],
    ["M 81", "NGC 3031", "波德星系", 148.8996, 69.0667],
    ["M 82", "NGC 3034", "雪茄星系", 148.9496, 69.6833],
    ["M 83", "NGC 5236", "南风车星系", -155.75, -29.8667],
    ["M 84", "NGC 4374", "室女座透镜状星系", -173.725, 12.8833],
    ["M 85", "NGC 4382", "后发座透镜状星系", -173.65, 18.1833],
    ["M 86", "NGC 4406", "室女座透镜状星系", -173.4499, 12.95],
    ["M 87", "NGC 4486", "室女A星系", -172.3, 12.4],
    ["M 88", "NGC 4501", "后发座螺旋星系", -172.0001, 14.4167],
    ["M 89", "NGC 4552", "室女座椭圆星系", -171.075, 12.55],
    ["M 90", "NGC 4569", "室女座螺旋星系", -170.8, 13.1667],
    ["M 91", "NGC 4548", "后发座星系", -171.15, 14.5],
    ["M 92", "NGC 6341", "武仙座球状星团", -100.725, 43.1333],
    ["M 93", "NGC 2447", "船尾座疏散星团", 116.15, -23.8667],
    ["M 94", "NGC 4736", "猎犬座螺旋星系", -167.275, 41.1167],
    ["M 95", "NGC 3351", "狮子座星系", 161, 11.7],
    ["M 96", "NGC 3368", "狮子座螺旋星系", 161.7, 11.8167],
    ["M 97", "NGC 3587", "猫头鹰星云", 168.7001, 55.0167],
    ["M 98", "NGC 4192", "后发座螺旋星系", -176.55, 14.9],
    ["M 99", "NGC 4254", "后发座螺旋星系", -175.3, 14.4167],
    ["M 100", "NGC 4321", "后发座螺旋星系", -174.2749, 15.8167],
    ["M 101", "NGC 5457", "风车星系", -149.2, 54.35],
    ["M 102", "NGC 5866", "纺锤星系", -133.3774, 55.76],
    ["M 103", "NGC 581", "仙后座疏散星团", 23.3, 60.7],
    ["M 104", "NGC 4594", "草帽星系", -170, -11.6167],
    ["M 105", "NGC 3379", "狮子座椭圆星系", 161.9501, 12.5833],
    ["M 106", "NGC 4258", "猎犬座螺旋星系", -175.2499, 47.3],
    ["M 107", "NGC 6171", "蛇夫座球状星团", -111.875, -13.05],
    ["M 108", "NGC 3556", "大熊座星系", 167.8751, 55.6667],
    ["M 109", "NGC 3992", "大熊座星系", 179.4, 53.3833],
    ["M 110", "NGC 205", "仙女座矮椭圆星系", 10.1, 41.6833]
  ].forEach(function (row) {
    var id = row[0], alias = row[1], name = row[2];
    D[id] = name + " " + id.replace(" ", "");
    catalog[id] = row;
    if (alias) {
      catalog[alias] = row;
      D[alias] = D[id];
    }
    byName[name] = byName[name] === undefined ? row : null;
  });

  var untranslated = {};

  // 小写索引：引擎常传全大写星名（MIRACH/CAPELLA/ORION），需大小写不敏感匹配。
  var LOWER = {};
  for (var k in D) if (Object.prototype.hasOwnProperty.call(D, k)) LOWER[k.toLowerCase()] = D[k];

  // 拜耳命名：希腊字母 + 星座属格或 3 字母 IAU 缩写（如 "Zeta Ursae Majoris" / "α Ori" -> "猎户座 α"）
  var GREEK = {
    alpha: "α", beta: "β", gamma: "γ", delta: "δ", epsilon: "ε", zeta: "ζ",
    eta: "η", theta: "θ", iota: "ι", kappa: "κ", lambda: "λ", mu: "μ",
    nu: "ν", xi: "ξ", omicron: "ο", pi: "π", rho: "ρ", sigma: "σ",
    tau: "τ", upsilon: "υ", phi: "φ", chi: "χ", psi: "ψ", omega: "ω",
    "α": "α", "β": "β", "γ": "γ", "δ": "δ", "ε": "ε", "ζ": "ζ",
    "η": "η", "θ": "θ", "ι": "ι", "κ": "κ", "λ": "λ", "μ": "μ",
    "ν": "ν", "ξ": "ξ", "ο": "ο", "π": "π", "ρ": "ρ", "σ": "σ",
    "τ": "τ", "υ": "υ", "φ": "φ", "χ": "χ", "ψ": "ψ", "ω": "ω"
  };

  // 星座属格 + 88 星座 IAU 三字母缩写 -> 中文星座名
  var GENITIVE = {
    "andromedae": "仙女座", "and": "仙女座",
    "antliae": "唧筒座", "ant": "唧筒座",
    "apodis": "天燕座", "aps": "天燕座",
    "aquarii": "宝瓶座", "aqr": "宝瓶座",
    "aquilae": "天鹰座", "aql": "天鹰座",
    "arae": "天坛座", "ara": "天坛座",
    "arietis": "白羊座", "ari": "白羊座",
    "aurigae": "御夫座", "aur": "御夫座",
    "bootis": "牧夫座", "boötis": "牧夫座", "boo": "牧夫座",
    "caeli": "雕具座", "cae": "雕具座",
    "camelopardalis": "鹿豹座", "cam": "鹿豹座",
    "cancri": "巨蟹座", "canceri": "巨蟹座", "cnc": "巨蟹座",
    "canum venaticorum": "猎犬座", "cvn": "猎犬座",
    "canis majoris": "大犬座", "cma": "大犬座",
    "canis minoris": "小犬座", "cmi": "小犬座",
    "capricorni": "摩羯座", "cap": "摩羯座",
    "carinae": "船底座", "car": "船底座",
    "cassiopeiae": "仙后座", "cas": "仙后座",
    "centauri": "半人马座", "cen": "半人马座",
    "cephei": "仙王座", "cep": "仙王座",
    "ceti": "鲸鱼座", "cet": "鲸鱼座",
    "chamaeleontis": "蝘蜓座", "cha": "蝘蜓座",
    "circini": "圆规座", "cir": "圆规座",
    "columbae": "天鸽座", "col": "天鸽座",
    "comae berenices": "后发座", "com": "后发座",
    "coronae australis": "南冕座", "cra": "南冕座",
    "coronae borealis": "北冕座", "crb": "北冕座",
    "corvi": "乌鸦座", "crv": "乌鸦座",
    "crateris": "巨爵座", "crt": "巨爵座",
    "crucis": "南十字座", "cru": "南十字座",
    "cygni": "天鹅座", "cyg": "天鹅座",
    "delphini": "海豚座", "del": "海豚座",
    "doradus": "剑鱼座", "dor": "剑鱼座",
    "draconis": "天龙座", "dra": "天龙座",
    "equulei": "小马座", "equ": "小马座",
    "eridani": "波江座", "eri": "波江座",
    "fornacis": "天炉座", "for": "天炉座",
    "geminorum": "双子座", "gem": "双子座",
    "gruis": "天鹤座", "gru": "天鹤座",
    "herculis": "武仙座", "her": "武仙座",
    "horologii": "时钟座", "hor": "时钟座",
    "hydrae": "长蛇座", "hya": "长蛇座",
    "hydri": "水蛇座", "hyi": "水蛇座",
    "indi": "印第安座", "ind": "印第安座",
    "lacertae": "蝎虎座", "lac": "蝎虎座",
    "leonis": "狮子座", "leo": "狮子座",
    "leonis minoris": "小狮座", "lmi": "小狮座",
    "leporis": "天兔座", "lep": "天兔座",
    "librae": "天秤座", "lib": "天秤座",
    "lupi": "豺狼座", "lup": "豺狼座",
    "lyncis": "天猫座", "lyn": "天猫座",
    "lyrae": "天琴座", "lyr": "天琴座",
    "mensae": "山案座", "men": "山案座",
    "microscopii": "显微镜座", "mic": "显微镜座",
    "monocerotis": "麒麟座", "mon": "麒麟座",
    "muscae": "苍蝇座", "mus": "苍蝇座",
    "normae": "矩尺座", "nor": "矩尺座",
    "octantis": "南极座", "oct": "南极座",
    "ophiuchi": "蛇夫座", "oph": "蛇夫座",
    "orionis": "猎户座", "ori": "猎户座",
    "pavonis": "孔雀座", "pav": "孔雀座",
    "pegasi": "飞马座", "peg": "飞马座",
    "persei": "英仙座", "per": "英仙座",
    "phoenicis": "凤凰座", "phe": "凤凰座",
    "pictoris": "绘架座", "pic": "绘架座",
    "piscium": "双鱼座", "psc": "双鱼座",
    "piscis austrini": "南鱼座", "psa": "南鱼座",
    "puppis": "船尾座", "pup": "船尾座",
    "pyxidis": "罗盘座", "pyx": "罗盘座",
    "reticuli": "网罟座", "ret": "网罟座",
    "sagittae": "天箭座", "sge": "天箭座",
    "sagittarii": "人马座", "sgr": "人马座",
    "scorpii": "天蝎座", "sco": "天蝎座",
    "sculptoris": "玉夫座", "scl": "玉夫座",
    "scuti": "盾牌座", "sct": "盾牌座",
    "serpentis": "巨蛇座", "ser": "巨蛇座",
    "sextantis": "六分仪座", "sex": "六分仪座",
    "tauri": "金牛座", "tau": "金牛座",
    "telescopii": "望远镜座", "tel": "望远镜座",
    "trianguli": "三角座", "tri": "三角座",
    "trianguli australis": "南三角座", "tra": "南三角座",
    "tucanae": "杜鹃座", "tuc": "杜鹃座",
    "ursae majoris": "大熊座", "uma": "大熊座",
    "ursae minoris": "小熊座", "umi": "小熊座",
    "velorum": "船帆座", "vel": "船帆座",
    "virginis": "室女座", "vir": "室女座",
    "volantis": "飞鱼座", "vol": "飞鱼座",
    "vulpeculae": "狐狸座", "vul": "狐狸座"
  };

  // 本地 .eph 星表采用 SIMBAD 三字母写法，如 "* alf Lyr"、"* mu.02 Cha"。
  var BAYER_ABBR = {
    alf: "α", bet: "β", gam: "γ", del: "δ", eps: "ε", zet: "ζ",
    eta: "η", the: "θ", iot: "ι", kap: "κ", lam: "λ", mu: "μ",
    nu: "ν", ksi: "ξ", omi: "ο", pi: "π", rho: "ρ", sig: "σ",
    tau: "τ", ups: "υ", phi: "φ", chi: "χ", psi: "ψ", ome: "ω"
  };

  function translateBayer(t) {
    // 形如 "Zeta Ursae Majoris" / "α Ori" / "α1 Cen" / "β2 Cyg"
    var m = /^([A-Za-zα-ω]+)\.?0?(\d*)\s+(.+)$/.exec(t.replace(/^\*\s*/, ""));
    if (!m) return null;
    var greek = GREEK[m[1].toLowerCase()] || BAYER_ABBR[m[1].toLowerCase()];
    if (!greek) return null;
    var gen = m[3].trim().toLowerCase().replace(/\s+/g, " ");
    var constellation = GENITIVE[gen];
    if (!constellation) return null;
    return constellation + " " + greek + (m[2] || "");
  }

  // ---- 中文 -> 拉丁反向索引：供搜索把中文名还原成引擎可识别的 designation ----
  var REVERSE = Object.create(null);
  for (var rk in D) {
    if (!Object.prototype.hasOwnProperty.call(D, rk)) continue;
    var zh = D[rk];
    if (!REVERSE[zh]) REVERSE[zh] = rk;
    // 兼顾带编号后缀的中文名（如 "仙女座星系 M31" 同时可通过 "仙女座星系" 搜索）
    var shortZh = zh.replace(/\s+M\d+$/, "");
    if (shortZh !== zh && byName[shortZh]) REVERSE[shortZh] = byName[shortZh][0];
  }
  REVERSE["河鼓二"] = "Altair";
  REVERSE["织女一"] = "Vega";
  REVERSE["勾陈一"] = "Polaris";
  var GREEK_REV = {};
  for (var gk in GREEK) {
    if (/^[a-z]+$/.test(gk)) GREEK_REV[GREEK[gk]] = gk;
  }
  var GEN_REV = {};
  for (var gn in GENITIVE) {
    if (gn.length > 3 && !GEN_REV[GENITIVE[gn]]) GEN_REV[GENITIVE[gn]] = gn;
  }

  /** 把中文名还原为拉丁 designation；已经是拉丁/编号则原样返回。 */
  function toLatin(text) {
    if (!text) return text;
    var t = normalizeId(String(text));
    if (Object.prototype.hasOwnProperty.call(REVERSE, t)) return REVERSE[t];
    var m = /^(.+?座)\s*([α-ω])$/.exec(t);
    if (m && GEN_REV[m[1]] && GREEK_REV[m[2]]) {
      var g = GREEK_REV[m[2]];
      g = g.charAt(0).toUpperCase() + g.slice(1);
      return g + " " + GEN_REV[m[1]];
    }
    return t;
  }

  var records = Object.create(null);
  var indexed = [];
  var suggestions = null;

  function nameKey(text) {
    var clean = String(text).trim().replace(/^NAME\s+/i, "");
    // 大小写可区分变星与拜耳编号（如船尾座 X 和船尾座 x）。
    if (/^\* |座 [A-Za-z]/.test(clean)) return clean;
    return normalizeId(clean).toLowerCase();
  }

  function lookup(text) {
    if (!text) return null;
    var key = nameKey(text);
    if (key in records) return records[key];
    var bayer = translateBayer(String(text));
    if (bayer && nameKey(bayer) in records) return records[nameKey(bayer)];
    var shortId = toLatin(text);
    if (catalog[shortId]) return records[nameKey(catalog[shortId][0])];
    return shortId !== text ? records[nameKey(shortId)] : undefined;
  }

  function loadNames(names) {
    var byKey = Object.create(null);
    var list = [];
    Object.keys(names).forEach(function (id) {
      var row = names[id][0];
      if (!row.icrf) return;
      var record = { id: id, name: row.native, aliases: row.aliases || [], icrf: row.icrf };
      list.push(record);
      var keys = [id, record.name].concat(record.aliases);
      record.aliases.forEach(function (alias) {
        var bayer = translateBayer(alias);
        if (bayer) keys.push(bayer);
      });
      keys.forEach(function (alias) {
        var key = nameKey(alias);
        // 多个目标共有的名称只用于联想，不能拿第一个目标的坐标直接定位。
        if (key in byKey && byKey[key] !== record) byKey[key] = null;
        else byKey[key] = record;
      });
    });
    // 原生标签和主标识优先于其他星表行的同名别称。
    list.forEach(function (r) { byKey[nameKey(r.name)] = r; });
    list.forEach(function (r) { byKey[nameKey(r.id)] = r; });
    records = byKey;
    indexed = list;
    suggestions = null;
  }

  function entries() {
    if (suggestions) return suggestions;
    suggestions = [];
    function addEntry(zh, id, aliases) {
      var keys = [id].concat(aliases).map(function (s) {
        return nameKey(s).toLowerCase().replace(/\s+/g, "");
      });
      suggestions.push({ zh: zh, latin: id, keys: keys });
    }
    indexed.forEach(function (r) { addEntry(r.name, r.id, r.aliases); });
    Object.keys(REVERSE).forEach(function (zh) {
      var id = REVERSE[zh];
      if (lookup(zh)) return;
      addEntry(zh, id, catalog[id] ? [catalog[id][1]] : []);
    });
    return suggestions;
  }

  window.BeichenZH = {
    translate: function (domain, text) {
      if (!text) return text;
      var t = String(text);
      if (/[一-鿿]/.test(t)) return t;
      var record = records[nameKey(t)];
      if (record) return record.name;
      var m = /^NAME\s+(.+)$/i.exec(t);
      if (m) t = m[1];
      t = normalizeId(t);
      if (Object.prototype.hasOwnProperty.call(D, t)) return D[t];
      var low = t.toLowerCase();
      if (Object.prototype.hasOwnProperty.call(LOWER, low)) return LOWER[low];
      var bayer = translateBayer(t);
      if (bayer) return bayer;
      if (t && Object.keys(untranslated).length < 500) untranslated[t] = 1;
      return text;
    },
    toLatin: toLatin,
    messier: function (text) {
      var row = catalog[toLatin(text)];
      return row && { id: row[0], alias: row[1], name: D[row[0]], raDeg: row[3], decDeg: row[4] };
    },
    lookup: lookup,
    loadNames: loadNames,
    entries: entries,
    untranslated: function () { return Object.keys(untranslated); },
    size: function () { return Object.keys(D).length; }
  };
})();
