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
    add(core && core.dso, "dso");
    add(core && core.milkyway, "surveys/milkyway");
    add(core && core.skycultures, "skycultures/western", "western");
    add(core && core.landscapes, "landscapes/guereins", "guereins");
    add(core && core.planets, "surveys/sso/moon", "moon");
    add(core && core.planets, "surveys/sso/sun", "sun");
    add(core && core.comets, "CometEls.txt", "mpc_comets");
    add(core && core.minor_planets, "mpcorb.dat", "mpc_asteroids");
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

  // JNOW 赤道坐标 -> VIEW 向量（供 lookAt/居中）
  function jnowToView(raHours, decDeg) {
    if (!engine) return null;
    try {
      var ra = raHours * 15 * engine.D2R;
      var dec = decDeg * engine.D2R;
      var jnow = engine.s2c(ra, dec);
      var view = engine.convertFrame(engine.observer, "JNOW", "VIEW", [jnow[0], jnow[1], jnow[2], 0]);
      return [view[0], view[1], view[2]];
    } catch (e) { return null; }
  }

  function publishView(force) {
    if (!engine || !ready) return;
    var now = Date.now();
    if (!force && now - lastViewPushMs < 200) return;
    lastViewPushMs = now;
    try {
      var fovDeg = finite(engine.core.fov) ? engine.core.fov * engine.R2D : 0;
      // VIEW 中心 -> JNOW，取 RA/Dec
      var center = engine.c2s([0, 0, 1]);
      var jnow = engine.convertFrame(engine.observer, "VIEW", "JNOW",
        [Math.cos(center[1]) * Math.cos(center[0]), Math.cos(center[1]) * Math.sin(center[0]), Math.sin(center[1]), 0]);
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
      var icrf = obj.getInfo("radec");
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
        name: zhName(rawName),
        rawName: rawName,
        designations: names,
        raHours: rd.raHours,
        decDegrees: rd.decDegrees,
        frame: "JNOW"
      };
    } catch (e) { return null; }
  }

  /** 读取引擎选中并上报，带去重；explicit=true 时强制上报（用户主动点选）。 */
  function publishSelectionFromEngine(explicit) {
    var t = selectedTarget();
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
        name: zhName(rawName),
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

  /** 短按回调：优先读引擎已设置的选中；否则用坐标兜底。 */
  function onCanvasTap(px, py) {
    if (selectedTarget()) {
      publishSelectionFromEngine(true);
    } else if (fallbackPickAt(px, py) && selectedTarget()) {
      publishSelectionFromEngine(true);
    } else {
      notify("onSelectionCleared", "");
    }
  }

  // ---- 望远镜视场框：随赤道仪实时指向移动 + 随北天极方向旋转 ----
  var scopeEnabled = true;
  var lastScopeDrawMs = 0;

  /** 把 VIEW 单位向量投影到画布 CSS 像素坐标。VIEW: +Z 光轴, +X 右, +Y 上。 */
  function viewToScreen(v) {
    if (!engine || !v) return null;
    var w = canvas ? (canvas.clientWidth || window.innerWidth || 1) : (window.innerWidth || 1);
    var h = canvas ? (canvas.clientHeight || window.innerHeight || 1) : (window.innerHeight || 1);
    if (!finite(v[0]) || !finite(v[1]) || !finite(v[2]) || !(v[2] > 0)) return null; // NaN 或目标在视场背后
    try {
      var fov = finite(engine.core.fov) ? engine.core.fov : (45 * engine.D2R);
      var halfY = Math.tan(fov / 2);
      var halfX = halfY * (w / h);
      var nx = v[0] / v[2] / halfX; // -1..1 映射到 0..w
      var ny = v[1] / v[2] / halfY;
      return { x: (nx + 1) * 0.5 * w, y: (1 - ny) * 0.5 * h };
    } catch (e) { return null; }
  }

  /** 视场框旋转角：视图中心处“天球北”(赤纬增大方向)在屏幕内的投影角，全天区稳定。 */
  function northAngleDeg() {
    if (!engine) return 0;
    try {
      // 视图中心 VIEW [0,0,1] -> JNOW，写法与 publishView 一致
      var center = engine.c2s([0, 0, 1]);
      var cDir = [Math.cos(center[1]) * Math.cos(center[0]),
                  Math.cos(center[1]) * Math.sin(center[0]),
                  Math.sin(center[1]), 0];
      var cJ = engine.convertFrame(engine.observer, "VIEW", "JNOW", cDir);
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
            reportDiag({ stage: "ready", gl: !!(canvas && (canvas.getContext("webgl") || canvas.getContext("experimental-webgl"))) });
            try { addDataSources(stel); } catch (e) {}
            applyObserver();
            applyTime();
            applyFov();
            // 靛空台①：修复引擎触摸状态机残留触点导致的拖动/缩放失效。
            try { installTouchRecovery(stel); } catch (e) {}
            // 靛空台②：短按检测走 sky-tap.js；引擎在 touchend 时自己设置 core.selection，
            // 这里延后读取选中并上报，不再手动算角距。
            try {
              if (window.BeichenSkyTap) {
                window.BeichenSkyTap.install(canvas, function () { onCanvasTap(0, 0); });
              }
            } catch (e) {}
            // 靛空台③：引擎 change 回调里读 core.selection，点选/搜索/GOTO 全部走同一路径。
            try {
              stel.change(function () {
                publishView(false);
                publishSelectionFromEngine(false);
                publishMountOverlay(false);
              });
            } catch (e) {}
            ready = true;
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
      var v = jnowToView(Number(raHours), Number(decDeg));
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
      mountVec = (isFinite(ra) && isFinite(dec)) ? jnowToView(ra, dec) : null;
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

    /** 开关望远镜视场框叠加层。 */
    setScopeVisible: function (enabled) {
      scopeEnabled = !!enabled;
      publishMountOverlay(true);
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
      var latin = (window.BeichenZH && BeichenZH.toLatin) ? BeichenZH.toLatin(q) : q;
      var base = [];
      function add(v) { if (v && base.indexOf(v) < 0) base.push(v); }
      add(q);
      add(latin);
      // 编号规范：M31 -> "M 31"，NGC224 -> "NGC 224"
      var num = /^([MNGCIC])\s*0*(\d+)$/i.exec(latin);
      if (num) add(num[1].toUpperCase() + " " + num[2]);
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
        var obj = this.resolveObj(query);
        if (obj) {
          var names = objNames(obj);
          var rd = objectRadDec(obj);
          out.push({
            name: zhName((names[0] || String(query)).replace(/^NAME\s+/, "")),
            designations: names,
            raHours: rd.raHours,
            decDegrees: rd.decDegrees
          });
        }
      } catch (e) {}
      return JSON.stringify(out);
    },

    /** 按名称选中并居中。 */
    selectByName: function (name, duration) {
      if (!engine || !name) return false;
      try {
        var obj = this.resolveObj(name);
        if (!obj) return false;
        engine.pointAndLock(obj, duration === undefined ? 0.8 : Number(duration));
        publishSelection(obj);
        return true;
      } catch (e) { return false; }
    },

    /** 夜视模式（红屏）。 */
    setNightVision: function (enabled) {
      try { document.documentElement.classList.toggle("night-vision", !!enabled); } catch (e) {}
      return true;
    },

    /** 大气层/地景/网格显隐（走引擎原生 module 属性）。 */
    setAtmosphereVisible: function (enabled) {
      if (!engine || !engine.core || !engine.core.atmosphere) return false;
      try { engine.core.atmosphere.setAttr("visible", !!enabled); } catch (e) {}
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
