/*
 * 地平线上 · Stellarium Web 精简适配层
 * ------------------------------------------------------------------
 * 只调用原版 Stellarium Web Engine 的公开 API（window.StelWebEngine），
 * 不含靛空台 MercStelMap 胶水层。Kotlin 侧通过 window.BeichenSky 调用，
 * 引擎状态/交互通过 window.AndroidSky 回调。
 *
 * 原版引擎 API 参考（stellarium-web-engine.js 导出）：
 *   StelWebEngine({wasmFile, canvas, translateFn, onReady})
 *   engine.core / engine.observer / engine.D2R / engine.R2D
 *   engine.date2MJD(date) / MJD2date
 *   engine.s2c(theta,phi) / c2s(v) / convertFrame(obs,src,dst,v)
 *   engine.lookAt(v,dur) / zoomTo(fov,dur) / pointAndLock(obj,dur)
 *   engine.search(query) -> SweObj | null
 *   engine.core.stars/dso/landscapes/skycultures/planets/comets/milkyway .addDataSource({url,key})
 *   engine.on('click', cb) / engine.on('rectSelection', cb)
 *   engine.core.fov (弧度)
 */
(function () {
  "use strict";

  var engine = null;
  var canvas = null;
  var ready = false;
  var skydataBase = "./skydata/";
  var pendingObserver = null;
  var pendingTimeMillis = null;
  var pendingFov = null;          // 弧度
  var mountVec = null;            // VIEW 前先存 JNOW [x,y,z]
  var followMount = false;
  var lastViewPushMs = 0;
  var lastSelectionKey = "";   // 选中去重，避免 change 回调刷屏
  var compassEnabled = true;
  var pendingAtmosphereVisible = false;
  var pendingLandscapeVisible = false;
  var pendingDssVisible = false;   // 深空影像默认关闭；开启后才按需下载 HiPS 瓦片
  var dssSourceAdded = false;
  var overlayPending = false;      // 合并引擎 change 回调，一帧最多刷新一次叠加层
  // 网格/星座开关；在引擎 ready 后统一应用。
  var pendingSkyAppearance = {
    equatorialGrid: false,
    azimuthalGrid: false,
    meridian: false,
    constellationLines: false,
    constellationLabels: true
  };

  function bridge() { return window.AndroidSky; }
  function notify(method, value) {
    var b = bridge();
    if (!b || typeof b[method] !== "function") return;
    try { b[method](value); } catch (e) { /* 忽略桥接异常 */ }
  }
  function absUrl(rel) { return new URL(rel, window.location.href).href; }
  function finite(n) { return typeof n === "number" && isFinite(n); }

  /** 用独立 canvas 探测 WebGL，避免提前在引擎画布上创建 context 导致属性被锁定。 */
  function webglSupported() {
    try {
      var probe = document.createElement("canvas");
      var gl = probe.getContext("webgl") || probe.getContext("experimental-webgl");
      if (!gl) return false;
      var lose = gl.getExtension("WEBGL_lose_context");
      if (lose) lose.loseContext();
      return true;
    } catch (e) { return false; }
  }

  /** 把页面/引擎/canvas 状态回报给 Kotlin，真机黑屏时不用接电脑也能判断卡在哪一层。 */
  function reportDiag(extra) {
    var c = canvas || document.getElementById("stel-canvas");
    var info = {
      webgl: webglSupported(),
      buffer: c ? c.width + "x" + c.height : null,
      css: c ? c.clientWidth + "x" + c.clientHeight : null,
      engine: typeof window.StelWebEngine,
      stage: ready ? "ready" : "loading"
    };
    if (extra) { for (var k in extra) info[k] = extra[k]; }
    notify("onDiag", JSON.stringify(info));
  }

  /**
   * 网格采样读回引擎绘制的像素，统计亮点数（仅供主动诊断，不在主循环里跑）。
   * 靛空台路径下引擎拥有 WebGL context；这里从 canvas 现场取同一个 context。
   */
  function probePixels() {
    var gl = null;
    try { gl = canvas && (canvas.getContext("webgl") || canvas.getContext("experimental-webgl")); } catch (e) {}
    if (!gl) { reportDiag({ stage: "pixel", error: "no-gl" }); return; }
    function read() {
      try {
        var w = gl.drawingBufferWidth, h = gl.drawingBufferHeight;
        var buf = new Uint8Array(w * h * 4);
        gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, buf);
        var gt128 = 0, gt40 = 0, gt10 = 0, maxLum = 0, sum = 0, n = 0;
        for (var y = 0; y < h; y += 4) {
          for (var x = 0; x < w; x += 4) {
            var i = (y * w + x) * 4;
            var lum = (buf[i] + buf[i + 1] + buf[i + 2]) / 3;
            if (lum > maxLum) maxLum = lum;
            if (lum > 128) gt128++;
            if (lum > 40) gt40++;
            if (lum > 10) gt10++;
            sum += lum; n++;
          }
        }
        reportDiag({
          stage: "pixel", max: Math.round(maxLum),
          g128: gt128, g40: gt40, g10: gt10,
          avg: Math.round(sum / Math.max(1, n)), n: n,
          size: w + "x" + h
        });
      } catch (e) {
        reportDiag({ stage: "pixel", error: String(e) });
      }
    }
    requestAnimationFrame(function () { requestAnimationFrame(read); });
  }

  /**
   * 移植自靛空台：修复引擎触摸状态机残留“手指”的问题。
   * touchend/mouseup 被吞掉后，引擎内部仍认为有触点未抬起，导致后续拖动/缩放失效。
   * 这里对已经消失的触点补发一次 up 事件，恢复交互。
   */
  function installTouchRecovery(stel) {
    if (!canvas) return;
    var core = stel && stel.core;
    if (!core || typeof stel._core_on_mouse !== "function") return;
    var tracked = new Map();
    function record(list) {
      var rect = canvas.getBoundingClientRect();
      for (var i = 0; i < list.length; i++) {
        var t = list[i];
        tracked.set(t.identifier, { x: t.clientX - rect.left, y: t.clientY - rect.top });
      }
    }
    function changedIds(event) {
      var s = {};
      for (var i = 0; i < event.changedTouches.length; i++) s[event.changedTouches[i].identifier] = true;
      return s;
    }
    function releaseVanished(event, already) {
      var alive = {};
      for (var i = 0; i < event.touches.length; i++) alive[event.touches[i].identifier] = true;
      tracked.forEach(function (pos, id) {
        if (alive[id]) return;
        tracked.delete(id);
        if (already[id]) return;
        try { stel._core_on_mouse(id, 0, pos.x, pos.y, 1); } catch (e) {}
      });
    }
    canvas.addEventListener("touchstart", function (e) { record(e.changedTouches); }, {passive: true});
    canvas.addEventListener("touchmove", function (e) { record(e.changedTouches); }, {passive: true});
    canvas.addEventListener("touchend", function (e) { record(e.changedTouches); releaseVanished(e, changedIds(e)); }, {passive: true});
    canvas.addEventListener("touchcancel", function (e) { record(e.changedTouches); releaseVanished(e, {}); }, {passive: true});
  }

  /**
   * 靛空台同款：只同步 CSS 尺寸，drawing buffer 交给引擎自己管理。
   * 之前手动设 canvas.width/height + 预建 preserveDrawingBuffer context 与引擎冲突，
   * 是黑屏与卡顿的共同根源，现全部移除。
   */
  function syncCanvasSize() {
    if (!canvas) return;
    var w = Math.max(window.innerWidth || 0, document.documentElement.clientWidth || 0, 1);
    var h = Math.max(window.innerHeight || 0, document.documentElement.clientHeight || 0, 1);
    canvas.style.width = w + "px";
    canvas.style.height = h + "px";
    if (ready) publishCompass(true);
  }

  function setStatus(text, isError) {
    var el = document.getElementById("engine-status");
    if (!el) return;
    el.textContent = text || "";
    el.style.display = text ? "block" : "none";
    el.style.color = isError ? "#ff8a80" : "#cfd8dc";
  }

  // 把数据源挂到引擎各 module；失败逐一吞掉，不能因为某个可选数据源缺失而整体崩。
  function addDataSources(stel) {
    var base = absUrl(skydataBase);
    var core = stel.core;
    function add(module, url, key) {
      try {
        var m = module;
        if (!m || typeof m.addDataSource !== "function") return;
        var spec = { url: base + url };
        if (key) spec.key = key;
        m.addDataSource(spec);
      } catch (e) { /* 可选数据缺失忽略 */ }
    }
    add(core && core.stars, "stars");
    // 引擎 wasm 注册的是 core.dsos（复数）；保留 core.dso 兼容旧版本。
    add(core && (core.dsos || core.dso), "dso");
    add(core && core.milkyway, "surveys/milkyway");
    add(core && core.skycultures, "skycultures/western", "western");
    add(core && core.landscapes, "landscapes/guereins", "guereins");
    add(core && core.planets, "surveys/sso/moon", "moon");
    add(core && core.planets, "surveys/sso/sun", "sun");
    add(core && core.comets, "CometEls.txt", "mpc_comets");
    add(core && core.minor_planets, "mpcorb.dat", "mpc_asteroids");
  }

  /** DSS 深空影像：只在用户打开开关时挂一次在线 HiPS 数据源（瓦片由 Kotlin 侧缓存代理）。 */
  function applyDssVisibility() {
    if (!engine || !engine.core || !engine.core.dss) return;
    var dss = engine.core.dss;
    try {
      if (pendingDssVisible && !dssSourceAdded) {
        // 引擎只在小视场（约 <10°）请求 HiPS 瓦片；Kotlin 侧按需从 CDS 拉取并缓存。
        dss.addDataSource({ url: absUrl("./hips/dss") });
        dssSourceAdded = true;
      }
      dss.visible = Boolean(pendingDssVisible);
    } catch (e) { /* 老版本引擎无 dss 模块时静默降级 */ }
  }

  function applyObserver() {
    if (!engine || !pendingObserver) return;
    var lat = Number(pendingObserver.latDeg);
    var lon = Number(pendingObserver.lonDeg);
    if (!finite(lat) || !finite(lon)) return;
    engine.observer.latitude = lat * engine.D2R;
    engine.observer.longitude = lon * engine.D2R;
  }

  function applyTime() {
    if (!engine || !finite(pendingTimeMillis)) return;
    try {
      engine.observer.utc = engine.date2MJD(new Date(pendingTimeMillis));
    } catch (e) { /* 忽略 */ }
  }

  function applyFov() {
    if (!engine || !finite(pendingFov) || pendingFov <= 0) return;
    try { engine.zoomTo(pendingFov, 0); } catch (e) { /* 忽略 */ }
  }

  /** 靛空台同款：按 id 设置引擎 lines 子网格显隐。 */
  function setChildVisible(parent, id, visible) {
    if (!parent || !parent[id]) return;
    try { parent[id].visible = Boolean(visible); } catch (e) { /* 引擎版本可能无此网格 */ }
  }

  function applySkyAppearance() {
    if (!engine || !engine.core) return;
    var lines = engine.core.lines;
    if (lines) {
      try { lines.visible = true; } catch (e) {}
      // JNOW 赤道网格与赤道仪坐标一致；azimuthal 是地平坐标；meridian 是子午圈。
      setChildVisible(lines, "equatorial_jnow", pendingSkyAppearance.equatorialGrid);
      setChildVisible(lines, "azimuthal", pendingSkyAppearance.azimuthalGrid);
      setChildVisible(lines, "meridian", pendingSkyAppearance.meridian);
    }
    var cs = engine.core.constellations;
    if (cs) {
      try { cs.lines_visible = Boolean(pendingSkyAppearance.constellationLines); } catch (e) {}
      try { cs.labels_visible = Boolean(pendingSkyAppearance.constellationLabels); } catch (e) {}
    }
  }

  function applyAtmosphereVisibility() {
    if (!engine || !engine.core || !engine.core.atmosphere) return;
    var a = engine.core.atmosphere;
    try { a.visible = Boolean(pendingAtmosphereVisible); } catch (e) {}
    try { a.setAttr("visible", Boolean(pendingAtmosphereVisible)); } catch (e) {}
  }

  function applyLandscapeVisibility() {
    if (!engine || !engine.core) return;
    setChildVisible(engine.core, "landscapes", pendingLandscapeVisible);
  }

  // JNOW 赤道坐标 -> VIEW 向量（仅用于屏幕投影，不喂给 lookAt）
  function jnowToView(raHours, decDeg) {
    if (!engine) return null;
    try {
      var ra = raHours * 15 * engine.D2R;
      var dec = decDeg * engine.D2R;
      var jnow = engine.s2c(ra, dec);
      // 球面点必须用 w=1；w=0 会按纯向量变换，结果跑到对踵点。
      var view = engine.convertFrame(engine.observer, "JNOW", "VIEW", [jnow[0], jnow[1], jnow[2], 1]);
      return [view[0], view[1], view[2]];
    } catch (e) { return null; }
  }

  /**
   * JNOW 赤道坐标 -> OBSERVED 方向，供引擎 lookAt() 使用。
   * 与靛空台 app.js 的 centerOnRaDec 完全一致：core_lookat() 消费 OBSERVED 方向，
   * 且必须直接传入 convertFrame 的结果，不能取负，否则目标会落到视场背后（看起来没居中）。
   */
  function jnowToLook(raHours, decDeg) {
    if (!engine) return null;
    try {
      var ra = Number(raHours) * Math.PI / 12;
      var dec = Number(decDeg) * engine.D2R;
      var obs = engine.convertFrame(
        (engine.core && engine.core.observer) || engine.observer,
        "JNOW", "OBSERVED", engine.s2c(ra, dec));
      if (!obs) return null;
      return [obs[0], obs[1], obs[2]];
    } catch (e) { return null; }
  }

  /** 本引擎 VIEW 光轴实际指向 -Z（靛空台按 observer yaw/pitch 动态判断，写法保持一致）。 */
  function viewForwardSign() {
    if (!engine) return -1;
    try {
      var o = (engine.core && engine.core.observer) || engine.observer;
      var look = engine.s2c(o.yaw, o.pitch);
      var v = engine.convertFrame(o, "OBSERVED", "VIEW", look);
      return (v && v[2] >= 0) ? 1 : -1;
    } catch (e) { return -1; }
  }

  function publishView(force) {
    if (!engine || !ready) return;
    var now = Date.now();
    if (!force && now - lastViewPushMs < 200) return;
    lastViewPushMs = now;
    try {
      var fovDeg = finite(engine.core.fov) ? engine.core.fov * engine.R2D : 0;
      // VIEW 光轴是 -Z（不是 +Z），直接取 [0,0,1] 会把中心报成对踵点。
      var jnow = engine.convertFrame(
        (engine.core && engine.core.observer) || engine.observer,
        "VIEW", "JNOW", [0, 0, viewForwardSign(), 1]);
      var raHours = engine.anp(Math.atan2(jnow[1], jnow[0])) * engine.R2D / 15;
      var decDeg = Math.asin(Math.max(-1, Math.min(1, jnow[2]))) * engine.R2D;
      notify("onViewChanged", JSON.stringify({
        raHours: raHours,
        decDegrees: decDeg,
        fovDegrees: fovDeg
      }));
    } catch (e) { /* 忽略 */ }
  }

  /** 从引擎对象读取 JNOW 赤经(小时)/赤纬(度)。引擎官方写法：getInfo("radec") -> ICRF -> JNOW -> c2s。 */
  function objectRadDec(obj) {
    if (!engine || !obj) return { raHours: null, decDegrees: null };
    try {
      return icrfToJnow(obj.getInfo("radec"));
    } catch (e) { return { raHours: null, decDegrees: null }; }
  }

  function icrfToJnow(icrf) {
    try {
      var jnow = engine.convertFrame(engine.observer, "ICRF", "JNOW", icrf);
      var sph = engine.c2s(jnow);
      var raH = engine.anp(sph[0]) * 12 / Math.PI;
      var decD = engine.anpm(sph[1]) * 180 / Math.PI;
      return { raHours: raH, decDegrees: decD };
    } catch (e) { return { raHours: null, decDegrees: null }; }
  }

  /**
   * 取天体别名列表。靛空台/引擎的正确 API 是 designations()；
   * 旧版 getDesignations() 仅作兼容兜底。
   */
  function objNames(obj) {
    if (!obj) return [];
    try {
      if (typeof obj.designations === "function") {
        var d = obj.designations();
        if (d && d.length) return d;
      }
    } catch (e) {}
    try {
      if (typeof obj.getDesignations === "function") return obj.getDesignations() || [];
    } catch (e) {}
    return [];
  }

  /** 把天体名翻成中文（大写/拜耳命名也能命中）；未命中则原样返回。 */
  function zhName(raw) {
    if (!raw) return raw;
    try {
      if (window.BeichenZH && typeof window.BeichenZH.translate === "function") {
        return window.BeichenZH.translate("", String(raw)) || raw;
      }
    } catch (e) {}
    return raw;
  }

  /**
   * 靛空台同款：从引擎原生选中对象读取 JNOW 坐标和名称。
   * 引擎在 touchend 时自己设置 core.selection，只需读取，不必手动算角距。
   */
  function selectedTarget() {
    if (!engine || !engine.core || !engine.core.selection) return null;
    var obj = engine.core.selection;
    try {
      var rd = objectRadDec(obj);
      if (!finite(rd.raHours) || !finite(rd.decDegrees)) return null;
      var names = objNames(obj);
      var rawName = (names[0] || "选中天体").replace(/^NAME\s+/, "");
      return {
        name: displayName(names, rawName),
        rawName: rawName,
        designations: names,
        raHours: rd.raHours,
        decDegrees: rd.decDegrees,
        frame: "JNOW"
      };
    } catch (e) { return null; }
  }

  /** 读取引擎选中并上报，带去重；explicit=true 时强制上报（用户主动点选）。 */
  // WASM 自行格式化选中标记的 Messier 编号，未经过 translateFn。
  // 仅给选中的梅西耶目标补一行中文，保留引擎的原始编号及选中框。
  function drawMessierSelection(t) {
    var el = document.getElementById("messier-selection");
    if (!el) return;
    var match = t && /^(.+) M\d+$/.exec(t.name);
    var p = match && viewToScreen(jnowToView(t.raHours, t.decDegrees));
    if (!p) { el.style.display = "none"; return; }
    if (el.textContent !== match[1]) el.textContent = match[1];
    el.setAttribute("x", p.x);
    el.setAttribute("y", p.y - 38);
    el.style.display = "";
  }

  function publishSelectionFromEngine(explicit) {
    var t = selectedTarget();
    drawMessierSelection(t);
    if (!t) return;
    var key = t.name + "|" + t.raHours.toFixed(6) + "|" + t.decDegrees.toFixed(6);
    if (key === lastSelectionKey && !explicit) return;
    lastSelectionKey = key;
    notify("onTargetSelected", JSON.stringify({
      name: t.name,
      rawName: t.rawName,
      designations: t.designations,
      raHours: t.raHours,
      decDegrees: t.decDegrees,
      frame: "JNOW"
    }));
  }

  /** 显式把某个对象设为引擎选中并居中（GOTO/搜索共用）。 */
  function publishSelection(obj) {
    if (!obj) { notify("onSelectionCleared", ""); return; }
    try {
      if (engine && engine.core) engine.core.selection = obj;
      var names = objNames(obj);
      var rd = objectRadDec(obj);
      var rawName = (names[0] || "").replace(/^NAME\s+/, "");
      notify("onTargetSelected", JSON.stringify({
        name: displayName(names, rawName),
        rawName: rawName,
        designations: names,
        raHours: rd.raHours,
        decDegrees: rd.decDegrees,
        frame: "JNOW"
      }));
    } catch (e) { /* 忽略 */ }
  }

  /**
   * 兜底拾取：仅当引擎没有自动选中时，用坐标反查视野内最近天体并设置 core.selection。
   * 靛空台主路径靠引擎 click 自动选中，这个函数只在引擎不触发时兜底。
   */
  function fallbackPickAt(px, py) {
    if (!engine || !engine.core || !canvas) return false;
    try {
      var w = canvas.clientWidth || canvas.width || 1;
      var h = canvas.clientHeight || canvas.height || 1;
      var fov = finite(engine.core.fov) ? engine.core.fov : (45 * engine.D2R);
      var halfY = Math.tan(fov / 2);
      var halfX = halfY * (w / h);
      var nx = (px - w / 2) / (w / 2) * halfX;
      var ny = -(py - h / 2) / (h / 2) * halfY;
      var vx = nx, vy = ny, vz = 1;
      var len = Math.sqrt(vx * vx + vy * vy + vz * vz);
      var target = engine.convertFrame(engine.observer, "VIEW", "JNOW",
        [vx / len, vy / len, vz / len, 0]);
      var tn = Math.sqrt(target[0] * target[0] + target[1] * target[1] + target[2] * target[2]);
      var tx = target[0] / tn, ty = target[1] / tn, tz = target[2] / tn;
      var core = engine.core;
      if (!core.listObjs) return false;
      var objs = core.listObjs(engine.observer, 6.5, function () { return true; });
      var best = null, bestDot = -2;
      for (var i = 0; i < objs.length; i++) {
        var o = objs[i];
        var r = o.getInfo ? o.getInfo("radec") : null;
        if (!r || r.length < 3) continue;
        var jn = engine.convertFrame(engine.observer, "ICRF", "JNOW", [r[0], r[1], r[2], 0]);
        var jl = Math.sqrt(jn[0] * jn[0] + jn[1] * jn[1] + jn[2] * jn[2]);
        if (!jl) continue;
        var dot = (tx * jn[0] + ty * jn[1] + tz * jn[2]) / jl;
        if (dot > bestDot) { bestDot = dot; best = o; }
      }
      var maxAngle = fov * 0.05;
      if (!best || Math.acos(Math.max(-1, Math.min(1, bestDot))) > maxAngle) return false;
      engine.core.selection = best;
      return true;
    } catch (e) { return false; }
  }

  /**
   * 短按回调：优先读取引擎原生选中态，未命中时再用视野坐标兜底拾取。
   */
  function onCanvasTap(px, py) {
    if (selectedTarget()) {
      publishSelectionFromEngine(true);
    } else if (fallbackPickAt(px, py) && selectedTarget()) {
      publishSelectionFromEngine(true);
    } else {
      notify("onSelectionCleared", "");
    }
  }

  // ---- 视场框默认关闭；方位罗盘默认开启 ----
  var scopeEnabled = false;
  var lastScopeDrawMs = 0;

  /** 把 VIEW 单位向量投影到画布 CSS 像素坐标。光轴是 ±Z（本引擎为 -Z），+X 右、+Y 上。 */
  function viewToScreen(v) {
    if (!engine || !v) return null;
    var w = canvas ? (canvas.clientWidth || window.innerWidth || 1) : (window.innerWidth || 1);
    var h = canvas ? (canvas.clientHeight || window.innerHeight || 1) : (window.innerHeight || 1);
    if (!finite(v[0]) || !finite(v[1]) || !finite(v[2])) return null;
    try {
      var fov = finite(engine.core.fov) ? engine.core.fov : (45 * engine.D2R);
      var halfY = Math.tan(fov / 2);
      var halfX = halfY * (w / h);
      var depth = v[2] * viewForwardSign();
      if (!(depth > 1e-6)) return null; // 目标在视场背后
      var nx = v[0] / depth / halfX; // -1..1 映射到 0..w
      var ny = v[1] / depth / halfY;
      return { x: (nx + 1) * 0.5 * w, y: (1 - ny) * 0.5 * h };
    } catch (e) { return null; }
  }

  /** 视场框旋转角：视图中心处“天球北”(赤纬增大方向)在屏幕内的投影角，全天区稳定。 */
  function northAngleDeg() {
    if (!engine) return 0;
    try {
      // 视图中心是 ±Z（本引擎 -Z），先转到 JNOW 再算“天球北”的屏幕投影角。
      var cJ = engine.convertFrame(
        (engine.core && engine.core.observer) || engine.observer,
        "VIEW", "JNOW", [0, 0, viewForwardSign(), 0]);
      if (!cJ) return 0;
      var x = cJ[0], y = cJ[1], z = cJ[2];
      var ra = Math.atan2(y, x);
      var dec = Math.atan2(z, Math.sqrt(x * x + y * y));
      // JNOW 天球“北”切向量（赤纬增大方向），w=0 表示纯方向
      var northJ = [-Math.sin(dec) * Math.cos(ra), -Math.sin(dec) * Math.sin(ra), Math.cos(dec), 0];
      var northV = engine.convertFrame(engine.observer, "JNOW", "VIEW", northJ);
      if (!northV) return 0;
      var vx = northV[0], vy = northV[1]; // VIEW +Y = 屏幕上
      if (!finite(vx) || !finite(vy) || (vx * vx + vy * vy) < 1e-12) return 0;
      // SVG 北箭头默认指向 -Y（上）；atan2(vx, vy) 给出从“上”顺时针的旋转角。
      return Math.atan2(vx, vy) * engine.R2D;
    } catch (e) { return 0; }
  }

  function publishMountOverlay(force) {
    var g = document.getElementById("scope-model");
    if (!g) return;
    var now = Date.now();
    if (!force && now - lastScopeDrawMs < 60) return; // ~16fps，足够顺滑且不吃性能
    lastScopeDrawMs = now;
    if (!scopeEnabled || !engine || !ready) {
      g.style.display = "none";
      return;
    }
    try {
      // 未连接赤道仪时固定在星图中心（VIEW 光轴 [0,0,1]），演示模式也能看到视场框。
      var vec = mountVec || [0, 0, 1];
      var p = viewToScreen(vec);
      if (!p) { g.style.display = "none"; return; }
      var ang = northAngleDeg();
      g.style.display = "";
      // translate 到指向像素，rotate 到北向角；viewBox 用像素坐标，框大小随视场缩放。
      g.setAttribute("transform",
        "translate(" + p.x.toFixed(1) + "," + p.y.toFixed(1) + ") rotate(" + ang.toFixed(1) + ")");
    } catch (e) { g.style.display = "none"; }
  }

  /**
   * 罗盘：固定在屏幕底部中央的小十字，四个字按“当前视线方位”绕中心排布。
   * 视线朝北时 北在上/东在右/南在下/西在左；朝南时自动翻转，和真实星空一致。
   * 实测引擎 OBSERVED→VIEW：yaw=0 视线朝北，yaw=90 朝东，yaw=180 朝南，yaw=270 朝西。
   */
  function publishCompass(force) {
    var g = document.getElementById("compass-model");
    if (!g) return;
    if (!compassEnabled) { g.style.display = "none"; return; }
    var w = canvas ? (canvas.clientWidth || window.innerWidth || 1) : (window.innerWidth || 1);
    var h = canvas ? (canvas.clientHeight || window.innerHeight || 1) : (window.innerHeight || 1);
    var yaw = 0;
    if (engine && engine.core && engine.core.observer && finite(engine.core.observer.yaw)) {
      yaw = engine.core.observer.yaw * engine.R2D;
    }
    var r = 23;
    function place(id, azDeg) {
      var el = document.getElementById(id);
      if (!el) return;
      // 相对视线的方位差：0° 在罗盘正上方，顺时针为正（右手边）。
      var a = (azDeg - yaw) * (engine ? engine.D2R : Math.PI / 180);
      el.setAttribute("x", (Math.sin(a) * r).toFixed(1));
      el.setAttribute("y", (-Math.cos(a) * r).toFixed(1));
    }
    place("compass-n", 0);
    place("compass-e", 90);
    place("compass-s", 180);
    place("compass-w", 270);
    g.setAttribute("transform", "translate(" + (w / 2).toFixed(1) + "," + (h - 52).toFixed(1) + ")");
    g.style.display = "";
  }

  function targetHit(query, fallbackName) {
    if (!engine) return null;
    var m = window.BeichenZH && BeichenZH.messier(query);
    var obj = window.BeichenSky.resolveObj(query);
    var rd = objectRadDec(obj);
    var names = obj ? objNames(obj) : [];
    if (m && (!finite(rd.raHours) || !finite(rd.decDegrees))) {
      rd = icrfToJnow(engine.s2c(m.raDeg * Math.PI / 180, m.decDeg * Math.PI / 180));
    }
    if (!finite(rd.raHours) || !finite(rd.decDegrees)) return null;
    return {
      name: m ? m.name : fallbackName || displayName(names, query),
      designations: names.length ? names : [query],
      raHours: rd.raHours, decDegrees: rd.decDegrees
    };
  }

  function displayName(names, fallback) {
    var translated;
    for (var i = 0; i < names.length; i++) {
      var label = zhName(String(names[i]).replace(/^NAME\s+/, ""));
      if (/[一-鿿]/.test(label)) {
        if (/ M\d+$/.test(label)) return label;
        if (!translated) translated = label;
      }
    }
    return translated || zhName(fallback);
  }

  /** 只显示具有有效坐标的候选，避免将未解析的目标定位到零点。 */
  function suggestTargets(query) {
    var q = String(query || "").trim();
    if (!q) return "[]";
    var ql = q.toLowerCase();
    var compact = ql.replace(/\s+/g, "");
    var out = [];
    var seen = {};
    function push(name, latin) {
      if (!name || seen[name]) return;
      var hit = targetHit(latin, name);
      if (hit && !seen[hit.name]) {
        seen[hit.name] = 1;
        out.push(hit);
      }
    }
    // 中文词条（水 -> 水星 / 水委一 / 水蛇座 / 仙女 -> 仙女座星系 M31…）
    if (window.BeichenZH && typeof BeichenZH.entries === "function") {
      BeichenZH.entries().forEach(function (e) {
        if (e.zh.indexOf(q) === 0 && out.length < 12) push(e.zh, e.latin);
      });
    }
    // 编号 / 拉丁名前缀（jup -> Jupiter，m3 -> M 31 / M 32 / M 33…）
    if (window.BeichenZH && typeof BeichenZH.entries === "function" && out.length < 12) {
      BeichenZH.entries().forEach(function (e) {
        if (!e.latin || out.length >= 12) return;
        var latLow = e.latin.toLowerCase();
        var latCompact = latLow.replace(/\s+/g, "");
        var alias = (e.alias || "").replace(/\s+/g, "").toLowerCase();
        if (latLow.indexOf(ql) === 0 || latCompact.indexOf(compact) === 0 || alias.indexOf(compact) === 0) {
          push(e.zh, e.latin);
        }
      });
    }
    return JSON.stringify(out);
  }

  window.BeichenSky = {
    /** 初始化引擎。config: {wasmFile, skydataBase?, canvas} */
    init: function (config) {
      config = config || {};
      if (config.skydataBase) skydataBase = config.skydataBase;
      if (window.__stellariumLoadError || typeof window.StelWebEngine !== "function") {
        setStatus("Stellarium 引擎脚本加载失败", true);
        notify("onEngineError", "Stellarium 引擎脚本加载失败");
        return false;
      }
      canvas = config.canvas || document.getElementById("stel-canvas");
      var wasmFile = config.wasmFile || absUrl("./stellarium-web-engine.wasm");
      syncCanvasSize();
      window.addEventListener("resize", syncCanvasSize);
      if (window.visualViewport) window.visualViewport.addEventListener("resize", syncCanvasSize);
      // Compose/Fragment 的布局可能在脚本执行后才稳定，补几次尺寸同步。
      if (typeof ResizeObserver !== "undefined") {
        try { new ResizeObserver(syncCanvasSize).observe(canvas); } catch (e) {}
      }
      setTimeout(syncCanvasSize, 60);
      setTimeout(syncCanvasSize, 400);
      reportDiag({ stage: "init" });
      if (!webglSupported()) {
        var noGl = "此设备 WebView 不支持 WebGL（请更新 Android System WebView/Chrome 或开启硬件加速）";
        setStatus(noGl, true);
        reportDiag({ stage: "no-webgl" });
        notify("onEngineError", noGl);
        return false;
      }
      // 靛空台路径：WebGL context 完全交给引擎创建，只同步 CSS 尺寸。
      syncCanvasSize();
      setStatus("正在加载 Stellarium Web Engine…", false);
      try {
        window.StelWebEngine({
          wasmFile: wasmFile,
          canvas: canvas,
          translateFn: function (domain, text) {
            if (window.BeichenZH && typeof window.BeichenZH.translate === "function") {
              return window.BeichenZH.translate(domain, text);
            }
            return text;
          },
          onReady: function (stel) {
            engine = stel;
            syncCanvasSize();
            setTimeout(syncCanvasSize, 50);
            // 注册开源思源黑体中文子集 TTF（保留引擎内置 NotoSans 作为拉丁/希腊自动回退），
            // 让 WebGL 原生以 60fps 直接渲染中文星名、星座名与深空天体名。
            if (typeof stel.setFont === "function") {
              Promise.all([
                stel.setFont("regular", absUrl("./fonts/beichen-zh-regular.ttf")),
                stel.setFont("bold", absUrl("./fonts/beichen-zh-bold.ttf"))
              ]).then(function () {
                reportDiag({ stage: "font-ready" });
              }).catch(function (fe) {
                reportDiag({ stage: "font-err", error: String(fe) });
              });
            }
            reportDiag({ stage: "ready", gl: !!(canvas && (canvas.getContext("webgl") || canvas.getContext("experimental-webgl"))) });
            try { addDataSources(stel); } catch (e) {}
            applyObserver();
            applyTime();
            applyFov();
            applySkyAppearance();
            applyAtmosphereVisibility();
            applyLandscapeVisibility();
            // 靛空台①：修复引擎触摸状态机残留触点导致的拖动/缩放失效。
            try { installTouchRecovery(stel); } catch (e) {}
            // 靛空台②：短按检测走 sky-tap.js；引擎在 touchend 时自己设置 core.selection，
            // 这里延后读取选中并上报，不再手动算角距。
            try {
              if (window.BeichenSkyTap) {
                window.BeichenSkyTap.install(canvas, function (x, y) { onCanvasTap(x, y); });
              }
            } catch (e) {}
            // 靛空台③：引擎 change 回调里读 core.selection，点选/搜索/GOTO 全部走同一路径。
            // 用 rAF 合并：引擎拖动时一帧可能触发多次 change，只刷新一次叠加层。
            try {
              stel.change(function () {
                if (overlayPending) return;
                overlayPending = true;
                requestAnimationFrame(function () {
                  overlayPending = false;
                  publishView(false);
                  publishSelectionFromEngine(false);
                  publishMountOverlay(false);
                  publishCompass(false);
                });
              });
            } catch (e) {}
            applyDssVisibility();
            ready = true;
            publishCompass(true);
            setStatus("", false);
            notify("onReady", "");
          }
        });
      } catch (e) {
        setStatus("Stellarium 引擎初始化失败：" + String(e), true);
        reportDiag({ stage: "init-throw", error: String(e) });
        notify("onEngineError", String(e));
      }
      return true;
    },

    isReady: function () { return ready; },

    /** 设置观测者位置。经度约定：东经为正（与 Android Location 一致）。 */
    setObserver: function (latDeg, lonDeg, epochMillis) {
      pendingObserver = { latDeg: Number(latDeg), lonDeg: Number(lonDeg) };
      if (finite(epochMillis)) pendingTimeMillis = Number(epochMillis);
      applyObserver();
      applyTime();
      return true;
    },

    setTime: function (epochMillis) {
      if (!finite(epochMillis)) return false;
      pendingTimeMillis = Number(epochMillis);
      applyTime();
      return true;
    },

    /** 设置视场角（度）。 */
    setFov: function (deg) {
      if (!finite(deg) || deg <= 0) return false;
      pendingFov = Number(deg) * (engine ? engine.D2R : Math.PI / 180);
      applyFov();
      return true;
    },

    /** 居中到 JNOW 赤道坐标（raHours, decDegrees）。 */
    centerOnRaDec: function (raHours, decDeg, duration) {
      var v = jnowToLook(Number(raHours), Number(decDeg));
      if (!v || !engine) return false;
      try { engine.lookAt(v, duration === undefined ? 0.6 : Number(duration)); }
      catch (e) { return false; }
      return true;
    },

    /** 居中到当前赤道仪指向（先 setMount 设置）。 */
    centerOnMount: function (duration) {
      if (!mountVec || !engine) return false;
      try {
        engine.lookAt(mountVec.slice(0, 3), duration === undefined ? 0.6 : Number(duration));
        return true;
      } catch (e) { return false; }
    },

    /** 设置赤道仪当前指向（JNOW），用于准星与跟随。 */
    setMount: function (raHours, decDeg) {
      var ra = Number(raHours), dec = Number(decDeg);
      // 断链时 Kotlin 会传 NaN：清空指向，视场框回落显示到星图中心
      mountVec = (isFinite(ra) && isFinite(dec)) ? jnowToLook(ra, dec) : null;
      if (followMount && mountVec && engine) {
        try { engine.lookAt(mountVec.slice(0, 3), 0); } catch (e) {}
      }
      publishMountOverlay(true);
      return true;
    },

    setFollowMount: function (enabled) {
      followMount = !!enabled;
      if (followMount && mountVec && engine) {
        try { engine.lookAt(mountVec.slice(0, 3), 0); } catch (e) {}
      }
      notify("onFollowMountChanged", followMount ? "true" : "false");
      return true;
    },

    /** 开关望远镜视场框叠加层（默认关闭）。 */
    setScopeVisible: function (enabled) {
      scopeEnabled = !!enabled;
      publishMountOverlay(true);
      return true;
    },

    /** 开关跟随星空的方位罗盘。 */
    setCompassVisible: function (enabled) {
      compassEnabled = !!enabled;
      publishCompass(true);
      return true;
    },

    /** 开关 DSS 深空影像（在线 HiPS 瓦片，首次开启才加载，默认关闭）。 */
    setDssVisible: function (enabled) {
      pendingDssVisible = !!enabled;
      applyDssVisibility();
      return true;
    },

    /** 搜索联想候选：中文前缀 / M 编号前缀 / 拉丁名前缀。 */
    suggest: function (query) {
      return suggestTargets(query);
    },

    /**
     * 网格与星座显隐开关：
     * equatorialGrid / azimuthalGrid / meridian / constellationLines / constellationLabels
     */
    setSkyAppearance: function (equatorialGrid, azimuthalGrid, meridian, constellationLines, constellationLabels) {
      pendingSkyAppearance = {
        equatorialGrid: !!equatorialGrid,
        azimuthalGrid: !!azimuthalGrid,
        meridian: !!meridian,
        constellationLines: !!constellationLines,
        constellationLabels: constellationLabels === undefined ? true : !!constellationLabels
      };
      applySkyAppearance();
      return true;
    },

    setLandscapeVisible: function (enabled) {
      pendingLandscapeVisible = !!enabled;
      applyLandscapeVisibility();
      return true;
    },

    /** 按名称搜索目标，返回 JSON 数组 [{\"name\",\"raHours\",\"decDegrees\"}]。 */
    /**
     * 解析名称到引擎对象。
     * 关键：引擎只暴露 getObj()->core_search()，仅匹配已加载瓦片里的精确拉丁 designation；
     * 不存在 engine.search()。中文名必须先经 BeichenZH.toLatin 还原，再用多种写法重试。
     */
    resolveObj: function (query) {
      if (!engine || !query) return null;
      var q = String(query).trim();
      // 联想候选形如「仙女座星系（M31）」：优先取括号里的引擎 designation。
      var paren = /^[^\（(]*[（(]\s*([A-Za-z0-9\s]+)\s*[）)]$/.exec(q);
      if (paren && paren[1].trim()) q = paren[1].trim();
      var latin = (window.BeichenZH && BeichenZH.toLatin) ? BeichenZH.toLatin(q) : q;
      var base = [];
      function add(v) { if (v && base.indexOf(v) < 0) base.push(v); }
      add(q);
      add(latin);
      var m = window.BeichenZH && BeichenZH.messier(latin);
      if (m) { add(m.id); add(m.alias); }
      // 行星/亮星常用 "NAME Jupiter" 形式
      var all = base.slice();
      for (var b = 0; b < base.length; b++) all.push("NAME " + base[b]);
      for (var k = 0; k < all.length; k++) {
        try {
          var o = engine.getObj(all[k]);
          if (o) return o;
        } catch (e) { /* 尝试下一个写法 */ }
      }
      return null;
    },

    search: function (query) {
      if (!engine || !query) return "[]";
      var out = [];
      try {
        var hit = targetHit(query);
        if (hit) out.push(hit);
      } catch (e) {}
      return JSON.stringify(out);
    },

    /** 按名称选中并居中。 */
    selectByName: function (name, duration) {
      if (!engine || !name) return false;
      try {
        var obj = this.resolveObj(name);
        if (!obj) return false;
        // 写入引擎选中态供信息卡/高亮使用；但本引擎 pointAndLock() 会落到对踵点，
        // 真正的居中统一走 centerOnRaDec()（已按实测修正取向）。
        try { engine.core.selection = obj; } catch (e) {}
        var rd = objectRadDec(obj);
        if (finite(rd.raHours) && finite(rd.decDegrees)) {
          this.centerOnRaDec(rd.raHours, rd.decDegrees, duration === undefined ? 0.8 : Number(duration));
        }
        publishSelection(obj);
        return true;
      } catch (e) { return false; }
    },

    /** 夜视模式（红屏）。 */
    setNightVision: function (enabled) {
      try { document.documentElement.classList.toggle("night-vision", !!enabled); } catch (e) {}
      return true;
    },

    /** 大气层显隐（走引擎原生 module 属性，ready 前也可先记录）。 */
    setAtmosphereVisible: function (enabled) {
      pendingAtmosphereVisible = !!enabled;
      applyAtmosphereVisibility();
      return true;
    },

    /** 主动上报一次视图状态。 */
    requestView: function () { publishView(true); return true; },

    /** 短按拾取（Kotlin 容器点击 / JS sky-tap 均可调用）。引擎已自动选中时直接读，否则坐标兜底。 */
    pick: function (px, py) {
      if (selectedTarget()) publishSelectionFromEngine(true);
      else if (fallbackPickAt(px, py) && selectedTarget()) publishSelectionFromEngine(true);
      else notify("onSelectionCleared", "");
      return true;
    },

    /** 主动读回 framebuffer 像素诊断（Kotlin/真机排查用）。 */
    probe: function () { probePixels(); return true; },

    /** 上报未翻译的英文词条，便于补全中文词表。 */
    dumpUntranslated: function () {
      var list = window.BeichenZH && window.BeichenZH.untranslated
        ? window.BeichenZH.untranslated() : [];
      reportDiag({ untranslated: list.slice(0, 200), count: list.length });
      return JSON.stringify(list);
    },

    /**
     * 把 WebGL framebuffer 读回并编码成 PNG dataURL 回传 Kotlin 保存。
     * 这是绕过“合成层截图黑”限制的确定性验证：看到的就是引擎真实画出的画面。
     * scale 缩小比例（默认 0.5）避免 base64 过大。
     */
    snapshot: function (scale) {
      var gl = null;
      try { gl = canvas && (canvas.getContext("webgl") || canvas.getContext("experimental-webgl")); } catch (e) {}
      if (!gl || !ready) return false;
      scale = (typeof scale === "number" && scale > 0 && scale <= 1) ? scale : 0.5;
      try {
        var w = gl.drawingBufferWidth, h = gl.drawingBufferHeight;
        var buf = new Uint8Array(w * h * 4);
        gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, buf);
        var cw = Math.max(1, Math.round(w * scale)), ch = Math.max(1, Math.round(h * scale));
        var tmp = document.createElement("canvas");
        tmp.width = cw; tmp.height = ch;
        var ctx = tmp.getContext("2d");
        var img = ctx.createImageData(cw, ch);
        for (var y = 0; y < ch; y++) {
          var sy = h - 1 - Math.min(h - 1, Math.floor(y / scale)); // WebGL 原点在左下，翻转 Y
          for (var x = 0; x < cw; x++) {
            var sx = Math.min(w - 1, Math.floor(x / scale));
            var si = (sy * w + sx) * 4, di = (y * cw + x) * 4;
            img.data[di] = buf[si];
            img.data[di + 1] = buf[si + 1];
            img.data[di + 2] = buf[si + 2];
            img.data[di + 3] = 255;
          }
        }
        ctx.putImageData(img, 0, 0);
        notify("onSnapshot", tmp.toDataURL("image/png"));
        return true;
      } catch (e) {
        reportDiag({ stage: "snapshot-err", error: String(e) });
        return false;
      }
    }
  };
})();
