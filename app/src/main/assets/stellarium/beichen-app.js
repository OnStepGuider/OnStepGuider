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

  function bridge() { return window.AndroidSky; }
  function notify(method, value) {
    var b = bridge();
    if (!b || typeof b[method] !== "function") return;
    try { b[method](value); } catch (e) { /* 忽略桥接异常 */ }
  }
  function absUrl(rel) { return new URL(rel, window.location.href).href; }
  function finite(n) { return typeof n === "number" && isFinite(n); }

  /** 同步 canvas 的 CSS 尺寸到视口——引擎据此计算 WebGL viewport，必须显式设置。 */
  function syncCanvasSize() {
    if (!canvas) return;
    var w = Math.max(window.innerWidth || 0, document.documentElement.clientWidth || 0, 1);
    var h = Math.max(window.innerHeight || 0, document.documentElement.clientHeight || 0, 1);
    canvas.style.width = w + "px";
    canvas.style.height = h + "px";
    // WebView 里引擎不会自动同步 drawing buffer，必须显式设置，否则停留在默认 300×150 导致黑屏/拉伸。
    var dpr = Math.min(window.devicePixelRatio || 1, 2);
    var pw = Math.round(w * dpr), ph = Math.round(h * dpr);
    if (canvas.width !== pw || canvas.height !== ph) {
      canvas.width = pw;
      canvas.height = ph;
    }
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

  function publishSelection(obj) {
    if (!obj) { notify("onSelectionCleared", ""); return; }
    try {
      var names = [];
      if (typeof obj.getDesignations === "function") {
        names = obj.getDesignations() || [];
      }
      var rd = objectRadDec(obj);
      notify("onTargetSelected", JSON.stringify({
        name: (names[0] || "").replace(/^NAME\s+/, ""),
        designations: names,
        raHours: rd.raHours,
        decDegrees: rd.decDegrees,
        frame: "JNOW"
      }));
    } catch (e) { /* 忽略 */ }
  }

  function publishMountOverlay() {
    if (!engine || !mountVec) return;
    try {
      // 在画布角落显示赤道仪当前指向文本（由 Kotlin 侧 HUD 负责，这里仅占位防止多余 DOM）
    } catch (e) { /* 忽略 */ }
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
      setStatus("正在加载 Stellarium Web Engine…", false);
      try {
        window.StelWebEngine({
          wasmFile: wasmFile,
          canvas: canvas,
          translateFn: function (_domain, text) { return text; },
          onReady: function (stel) {
            engine = stel;
            syncCanvasSize();
            try { addDataSources(stel); } catch (e) {}
            applyObserver();
            applyTime();
            applyFov();
            try {
              stel.on("click", function (ev) {
                // 点击事件：由 Kotlin 决定是否需要选星；这里仅上报画布坐标
                notify("onSkyClick", JSON.stringify({
                  x: ev && ev.point ? ev.point.x : 0,
                  y: ev && ev.point ? ev.point.y : 0
                }));
              });
            } catch (e) {}
            try {
              stel.change(function () {
                publishView(false);
                publishMountOverlay();
              });
            } catch (e) {}
            ready = true;
            setStatus("", false);
            notify("onReady", "");
          }
        });
      } catch (e) {
        setStatus("Stellarium 引擎初始化失败：" + String(e), true);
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
      mountVec = jnowToView(Number(raHours), Number(decDeg));
      if (followMount && mountVec && engine) {
        try { engine.lookAt(mountVec.slice(0, 3), 0); } catch (e) {}
      }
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

    /** 按名称搜索目标，返回 JSON 数组 [{\"name\",\"raHours\",\"decDegrees\"}]。 */
    search: function (query) {
      if (!engine || !query) return "[]";
      var out = [];
      try {
        var obj = engine.search(String(query));
        if (obj) {
          var names = [];
          if (typeof obj.getDesignations === "function") names = obj.getDesignations() || [];
          var rd = objectRadDec(obj);
          out.push({
            name: (names[0] || String(query)).replace(/^NAME\s+/, ""),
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
        var obj = engine.search(String(name));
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
    requestView: function () { publishView(true); return true; }
  };
})();
