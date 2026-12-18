/*
 * 地平线上 · Stellarium Web 精简适配层
 * ------------------------------------------------------------------
 * 只调用原版 Stellarium Web Engine 的公开 API（window.StelWebEngine），
 * 不含IndigoObservatory MercStelMap 胶水层。Kotlin 侧通过 window.BeichenSky 调用，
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
  var mountVec = null;            // OBSERVED 方向，供 lookAt/跟随赤道仪使用
  var mountRaHours = NaN;         // 最近一次 :GR 读到的赤经（小时），供屏幕投影重新算 VIEW 向量
  var mountDecDeg = NaN;          // 最近一次 :GD 读到的赤纬（度）
  var followMount = false;
  // 【赤道仪跟随流畅度核心】串口只能 ~6Hz 读到赤道仪位置，若 lookAt(vec, 0) 瞬间跳变，
  // 星图就会"跳一格停一下"形成顿挫。引擎 lookAt(v, duration) 带 duration 时会逐帧
  // 平滑插值（IndigoObservatory centerOnRaDec 用 0.6s 即此原理），把离散采样变成连续运动。
  // duration 略大于读取周期，保证相邻动画首尾相接、无"到位后静止等待"的卡顿。
  var MOUNT_FOLLOW_LOOK_S = 0.26;   // 跟随中每次位置更新的插值时长（秒）
  var MOUNT_FOLLOW_LOCK_S = 0.45;   // 刚开启跟随时首次对准的插值时长（秒）
  // 手机姿态跟随（AR 观星）：Android 推送设备指向的方位角/高度角，引擎 lookAt 到该 OBSERVED 方向。
  var followPhone = false;
  var pendingPhoneOrientation = null;  // {azimuthDeg, altitudeDeg, utcMs}
  var userPointerActive = false;       // 用户正在拖星图时暂停姿态跟随
  var PHONE_FIX_MAX_AGE_MS = 3000;     // 超过该时长没收到新姿态才自动停止跟随（给传感器/WebView 调度留余量）
  var PHONE_LOOK_MIN_INTERVAL_MS = 66; // 跟随视角更新间隔，可由刷新率档位动态调整（默认 ~15Hz）
  var PHONE_MIN_MOVE_DEG = 0.25;       // 小于该角度变化不重绘（消除静止时的无谓刷新）
  var PHONE_POLL_INTERVAL_MS = 50;     // JS 拉取姿态的定时器间隔，可由刷新率档位动态调整
  var phonePollTimerId = 0;            // setInterval 句柄，改档时重建定时器
  var lastPhoneLookMs = 0;
  var lastPhoneUtcMs = -1;
  var lastAppliedAz = NaN;
  var lastAppliedAlt = NaN;
  var lastViewPushMs = 0;
  var lastCompassPushMs = 0;
  var lastSelectionKey = "";   // 选中去重，避免 change 回调刷屏
  var compassEnabled = true;
  // Compose panels (0..7) and the compass (8) use normalized screen bounds.
  var panelBounds = [];
  var selectionRequest = 0;
  function reserveLabelArea(slot, left, top, right, bottom) {
    if (engine && engine._labels_set_blocker)
      engine._labels_set_blocker(slot, left, top, right, bottom);
    if (slot < 8) {
      panelBounds[slot] = right > left ? [left, top, right, bottom] : null;
      if (ready) publishCompass(true);
    }
  }
  var pendingAtmosphereVisible = false;
  var pendingLandscapeVisible = false;
  var pendingDssVisible = false;   // 深空影像默认关闭；开启后才按需下载 HiPS 瓦片
  var dssSourceAdded = false;
  var overlayPending = false;      // 合并引擎 change 回调，一帧最多刷新一次叠加层
  // IndigoObservatory同款网格/星座开关；在引擎 ready 后统一应用。
  var pendingSkyAppearance = {
    equatorialGrid: true,
    azimuthalGrid: true,
    meridian: true,
    constellationLines: false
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
      dpr: window.devicePixelRatio,
      stage: ready ? "ready" : "loading"
    };
    if (extra) { for (var k in extra) info[k] = extra[k]; }
    notify("onDiag", JSON.stringify(info));
  }

  /**
   * 网格采样读回引擎绘制的像素，统计亮点数（仅供主动诊断，不在主循环里跑）。
   * IndigoObservatory路径下引擎拥有 WebGL context；这里从 canvas 现场取同一个 context。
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
   * 移植自IndigoObservatory：修复引擎触摸状态机残留“手指”的问题。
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
   * IndigoObservatory同款：只同步 CSS 尺寸，drawing buffer 交给引擎自己管理。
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

  /** IndigoObservatory同款：按 id 设置引擎 lines 子网格显隐。 */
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
      try { cs.labels_visible = true; } catch (e) {}
      try { cs.lines_visible = Boolean(pendingSkyAppearance.constellationLines); } catch (e) {}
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
      // observer 必须与引擎当前 render loop 用的一致，否则站点/时间变化后投影错位。
      var obs = (engine.core && engine.core.observer) || engine.observer;
      var view = engine.convertFrame(obs, "JNOW", "VIEW", [jnow[0], jnow[1], jnow[2], 1]);
      return [view[0], view[1], view[2]];
    } catch (e) { return null; }
  }

  /**
   * JNOW 赤道坐标 -> OBSERVED 方向，供引擎 lookAt() 使用。
   * 与IndigoObservatory app.js 的 centerOnRaDec 完全一致：core_lookat() 消费 OBSERVED 方向，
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

  /** 本引擎 VIEW 光轴实际指向 -Z（IndigoObservatory按 observer yaw/pitch 动态判断，写法保持一致）。
   *  【性能】这是坐标系固有属性（VIEW 光轴落在 +Z 还是 -Z），与 yaw/pitch 无关，
   *  实测恒为 -1。之前每次 viewToScreen/northAngle/publishView 都重算一次跨 WASM 的
   *  s2c+convertFrame（拖动星图时高频），现在只算一次并缓存，引擎 reload 时重置。 */
  var cachedViewForwardSign = null;
  function viewForwardSign() {
    if (cachedViewForwardSign !== null) return cachedViewForwardSign;
    if (!engine) return -1;
    try {
      var o = (engine.core && engine.core.observer) || engine.observer;
      var look = engine.s2c(o.yaw, o.pitch);
      var v = engine.convertFrame(o, "OBSERVED", "VIEW", look);
      cachedViewForwardSign = (v && v[2] >= 0) ? 1 : -1;
      return cachedViewForwardSign;
    } catch (e) { return -1; }
  }

  /**
   * 手机姿态跟随：把设备指向的方位角/高度角（OBSERVED 系）喂给引擎光轴。
   * 性能关键：Kotlin 只把最新姿态存在一个字段里，JS 用自己的定时器来拉，
   * 不再每 20Hz 调一次 evaluateJavascript；同一姿态只应用一次，微小抖动不重绘。
   */
  function applyPhoneOrientation() {
    var v = pendingPhoneOrientation;
    if (!followPhone || !v || !engine || userPointerActive) return false;
    if (!isFinite(v.azimuthDeg) || !isFinite(v.altitudeDeg)) return false;
    var now = Date.now();
    var age = now - v.utcMs;
    // 时钟/调度抖动时先忽略这一帧，等下一帧新数据；不要因为单帧延迟就把跟随整个关掉。
    if (age < -5000 || age > PHONE_FIX_MAX_AGE_MS) return false;
    if (now - lastPhoneLookMs < PHONE_LOOK_MIN_INTERVAL_MS) return false;
    // 手机静止时传感器仍有噪声，变化太小就不重绘。
    if (isFinite(lastAppliedAz) &&
        Math.abs(v.azimuthDeg - lastAppliedAz) < PHONE_MIN_MOVE_DEG &&
        Math.abs(v.altitudeDeg - lastAppliedAlt) < PHONE_MIN_MOVE_DEG) return false;
    try {
      // OBSERVED 系方向 = s2c(方位角, 高度角)；IndigoObservatory实测此路径不取负即为设备指向。
      var look = engine.s2c(v.azimuthDeg * engine.D2R, v.altitudeDeg * engine.D2R);
      engine.lookAt(look, 0);
      lastPhoneLookMs = now;
      lastAppliedAz = v.azimuthDeg;
      lastAppliedAlt = v.altitudeDeg;
      // 【手机跟随图标跟手修复】视角刚被 lookAt 改变，赤道仪指向在屏幕上的投影位置
      // 也随之改变，必须立刻同步望远镜图标。此前图标只靠 Kotlin setMount 的 1.2s
      // 轮询驱动，表现为"星图流畅但图标 1 秒跳一次"。publishMountOverlay 内部已有
      // 16ms 节流 + DOM 写入去重（位置没变就不碰 DOM），每帧调用开销可忽略。
      publishMountOverlay(false);
      return true;
    } catch (e) { return false; }
  }

  /** 建立/重建姿态拉取定时器；刷新率改档时按新间隔重建。 */
  function installPhonePollTimer() {
    if (phonePollTimerId) {
      try { window.clearInterval(phonePollTimerId); } catch (e) {}
      phonePollTimerId = 0;
    }
    if (typeof window.setInterval !== "function") return;
    phonePollTimerId = window.setInterval(function () {
      pollPhoneAttitude();
      if (followPhone && pendingPhoneOrientation &&
          Date.now() - pendingPhoneOrientation.utcMs > PHONE_FIX_MAX_AGE_MS) {
        stopPhoneFollow();
      }
    }, PHONE_POLL_INTERVAL_MS);
  }

  /** JS 定时器主动拉取最新姿态；没有新样本或跟随已关闭时立即返回，几乎零开销。 */
  function pollPhoneAttitude() {
    if (!followPhone || !engine || userPointerActive) return;
    if (typeof AndroidSky === "undefined" || typeof AndroidSky.getPhoneAttitude !== "function") return;
    var raw = "";
    try { raw = AndroidSky.getPhoneAttitude(); } catch (e) { return; }
    if (!raw) return;
    var p = raw.split(",");
    if (p.length < 3) return;
    var az = Number(p[0]), alt = Number(p[1]), ts = Number(p[2]);
    if (!isFinite(az) || !isFinite(alt) || !isFinite(ts) || ts === lastPhoneUtcMs) return;
    lastPhoneUtcMs = ts;
    pendingPhoneOrientation = {azimuthDeg: az, altitudeDeg: alt, utcMs: ts};
    applyPhoneOrientation();
  }

  function stopPhoneFollow() {
    if (!followPhone) return;
    followPhone = false;
    pendingPhoneOrientation = null;
    lastPhoneLookMs = 0;
    lastPhoneUtcMs = -1;
    lastAppliedAz = NaN;
    lastAppliedAlt = NaN;
    notify("onPhoneFollowChanged", "false");
  }

  /** 用户拖动星图时暂停跟随，避免手指与传感器抢视角。 */
  function installFollowPauseOnPan() {
    if (!canvas) return;
    var startX = 0, startY = 0, moved = false, pinch = false;
    var thresholdPx = 16;
    function down(x, y) { selectionRequest++; userPointerActive = true; moved = false; startX = x; startY = y; }
    function move(x, y) {
      if (!userPointerActive || moved) return;
      var dx = x - startX, dy = y - startY;
      if (dx * dx + dy * dy < thresholdPx * thresholdPx) return;
      moved = true;
      // 拖动后停止手机姿态跟随（与IndigoObservatory一致：用户主动接管视角）
      if (followPhone) stopPhoneFollow();
      if (followMount) {
        followMount = false;
        notify("onFollowMountChanged", "false");
      }
    }
    function up(e) {
      userPointerActive = !!(e && e.touches && e.touches.length);
      if (!userPointerActive) pinch = false;
    }
    canvas.addEventListener("touchstart", function (e) {
      if (e.touches.length > 1) { pinch = true; userPointerActive = true; return; }
      if (e.touches.length === 1) down(e.touches[0].clientX, e.touches[0].clientY);
    }, {passive: true});
    canvas.addEventListener("touchmove", function (e) {
      if (pinch || e.touches.length !== 1) return;
      move(e.touches[0].clientX, e.touches[0].clientY);
    }, {passive: true});
    canvas.addEventListener("touchend", up, {passive: true});
    canvas.addEventListener("touchcancel", up, {passive: true});
    canvas.addEventListener("pointerdown", function (e) {
      if (e.pointerType === "touch") return;
      down(e.clientX, e.clientY);
    });
    canvas.addEventListener("pointermove", function (e) {
      if (e.pointerType === "touch" || (e.buttons & 1) === 0) return;
      move(e.clientX, e.clientY);
    });
    canvas.addEventListener("pointerup", function (e) { if (e.pointerType !== "touch") up(); });
    canvas.addEventListener("pointercancel", function (e) { if (e.pointerType !== "touch") up(); });
  }

  function publishView(force) {
    if (!engine || !ready) return;
    var now = Date.now();
    // 手机/赤道仪跟随时中心读数没必要 5Hz 刷新，降到 2Hz，减少跨桥通知与 Compose 重组。
    // 用户手指拖动星图时（userPointerActive）中心读数同样看不清，降到 400ms 省一次 WASM + 重组。
    var minGap = (followPhone || followMount) ? 500 : (userPointerActive ? 400 : 200);
    if (!force && now - lastViewPushMs < minGap) return;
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
   * 取天体别名列表。IndigoObservatory/引擎的正确 API 是 designations()；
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
   * IndigoObservatory同款：从引擎原生选中对象读取 JNOW 坐标和名称。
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
   * IndigoObservatory主路径靠引擎 click 自动选中，这个函数只在引擎不触发时兜底。
   */
  function fallbackPickAt(px, py) {
    if (!engine || !engine.core || !canvas) return false;
    try {
      var w = canvas.clientWidth || canvas.width || 1;
      var h = canvas.clientHeight || canvas.height || 1;
      // 与引擎 PROJ_STEREOGRAPHIC / viewToScreen 匹配的逆投影：
      // u=(ndcX)*t4*aspect, v=(ndcY)*t4；单位球解 x=2u/(1+u²+v²), y=2v/(...), z=(u²+v²-1)/(...)
      var aspect = w / h;
      var t4 = Math.tan(viewFovyRad(w, h) / 4);
      var u = (2 * px / w - 1) * t4 * aspect;
      var v = (1 - 2 * py / h) * t4;
      var q = 1 + u * u + v * v;
      var vx = 2 * u / q, vy = 2 * v / q, vz = (u * u + v * v - 1) / q;
      var target = engine.convertFrame(engine.observer, "VIEW", "JNOW",
        [vx, vy, vz, 0]);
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
      // 按屏幕像素约束兜底半径，避免平板上的空白点被远处的亮星吸附。
      var maxAngle = viewFovyRad(w, h) * Math.min(0.04, 12 / h);
      if (!best || Math.acos(Math.max(-1, Math.min(1, bestDot))) > maxAngle) return false;
      engine.core.selection = best;
      return true;
    } catch (e) { return false; }
  }

  /**
   * 短按回调：先做梅西耶圈的屏幕坐标命中，再读引擎选中。
   * 圈标纯显示、不接管 pointer-events，因此拖动永远不会被圈吞掉。
   */
  function onCanvasTap(px, py) {
    if (finite(px) && finite(py) && messierEnabled && messierHitAt(px, py)) return;
    // 引擎有时在点空白后仍保留上一次选中。仅在落点附近复用这个目标。
    var target = selectedTarget();
    var point = target && viewToScreen(jnowToView(target.raHours, target.decDegrees));
    if (target && (!point || Math.hypot(point.x - px, point.y - py) <= 28)) {
      publishSelectionFromEngine(true);
    } else if (fallbackPickAt(px, py) && selectedTarget()) {
      publishSelectionFromEngine(true);
    } else {
      window.BeichenSky.clearSelection();
      notify("onSelectionCleared", "tap");
    }
  }

  // ---- 望远镜指向标记默认开启（用户要求星图内显示望远镜位置）；梅西耶圈默认关闭；方位罗盘默认开启 ----
  var scopeEnabled = true;
  var scopeName = "望远镜";         // 用户自定义的望远镜名称，显示在图标下方
  var lastScopeDrawMs = 0;
  var lastScopeSX = NaN, lastScopeSY = NaN, lastScopeAng = NaN; // DOM 写入去重：拖动时每帧都调，位置没变就不碰 DOM
  var messierEnabled = false;
  var lastMessierDrawMs = 0;
  var messierNodes = [];      // {item, node, j:[x,y,z], sx, sy, visible}
  var messierMatrix = null;   // 每帧只算 3 次 convertFrame，替代 110 次逐天体变换

  /** 引擎垂直视场角（弧度）。引擎 compute_fovs：横屏 aspect>=1 时 fovy=fov；
   *  竖屏 fovy=4*atan(tan(fov/4)/aspect)。与 proj_stereographic_compute_fov 一致。 */
  function viewFovyRad(w, h) {
    var fov = finite(engine.core.fov) ? engine.core.fov : (45 * engine.D2R);
    var aspect = w / h;
    if (aspect < 1) return 4 * Math.atan(Math.tan(fov / 4) / aspect);
    return fov;
  }

  /**
   * 把 VIEW 向量投影到画布 CSS 像素坐标。与引擎默认 PROJ_STEREOGRAPHIC 完全一致。
   * 【边缘对齐关键修复】之前误用 gnomonic 针孔公式 x/depth/tan(fov/2)，
   * 而引擎实为立体投影 ndc = (x,y)/((1-z)*tan(fovy/4)*[aspect,1])。
   * 两者中心附近几乎相同、越靠边缘偏差越大 → 边缘处望远镜图标与目标天体不重合。
   * 光轴 VIEW -Z（中心 z=-1），对踵点 z=+1 发散。
   */
  function viewToScreen(v) {
    if (!engine || !v) return null;
    var w = canvas ? (canvas.clientWidth || window.innerWidth || 1) : (window.innerWidth || 1);
    var h = canvas ? (canvas.clientHeight || window.innerHeight || 1) : (window.innerHeight || 1);
    if (!finite(v[0]) || !finite(v[1]) || !finite(v[2])) return null;
    try {
      var len = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
      if (len < 1e-9) return null;
      var x = v[0] / len, y = v[1] / len, z = v[2] / len;
      if (z >= 1) return null; // 立体投影发散点（视线正后方）
      var aspect = w / h;
      var t4 = Math.tan(viewFovyRad(w, h) / 4);
      var d = 1 - z;
      var ndcX = x / (d * t4 * aspect);
      var ndcY = y / (d * t4);
      return { x: (ndcX + 1) * 0.5 * w, y: (1 - ndcY) * 0.5 * h };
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

  // 旋转角带 250ms 缓存：它内部要做 2 次跨 WASM convertFrame，而图标朝向变化很慢，
  // 拖动/跟随时没必要每帧重算。force 用于主动改位置/名称时立即刷新。
  var lastNorthAngleMs = -1;
  var cachedNorthAngle = 0;
  function northAngleDegCached(force) {
    var now = Date.now();
    if (!force && lastNorthAngleMs >= 0 && now - lastNorthAngleMs < 250) return cachedNorthAngle;
    lastNorthAngleMs = now;
    var a = northAngleDeg();
    if (finite(a)) cachedNorthAngle = a;
    return cachedNorthAngle;
  }

  function publishMountOverlay(force) {
    var g = document.getElementById("scope-model");
    var nameEl = document.getElementById("scope-name");
    if (!g) return;
    var now = Date.now();
    // viewForwardSign 已缓存（省一次 WASM），单次现仅 1 次 convertFrame；节流放宽到 16ms（~60fps），
    // 拖动时图标逐帧跟手，配合下方 DOM 写入去重，实际负载反而更低。
    if (!force && now - lastScopeDrawMs < 16) return;
    lastScopeDrawMs = now;
    // 未连接赤道仪（mountVec 为 null）时隐藏望远镜标记——没有真实指向可显示。
    if (!scopeEnabled || !engine || !ready || !mountVec) {
      if (finite(lastScopeSX)) {
        reserveLabelArea(9, 0, 0, 0, 0);
        lastScopeSX = NaN;
      }
      g.style.display = "none";
      if (nameEl) nameEl.style.display = "none";
      return;
    }
    try {
      var vw = canvas ? (canvas.clientWidth || window.innerWidth || 1) : (window.innerWidth || 1);
      var vh = canvas ? (canvas.clientHeight || window.innerHeight || 1) : (window.innerHeight || 1);
      var p, offScreen = false;
      if (followMount) {
        // 跟随赤道仪时，setMount 的 lookAt(mountVec) 已把望远镜指向设为视场光轴中心，
        // 图标必然在屏幕正中——无需任何跨 WASM 的 convertFrame 投影，直接画中心。
        // 用户手动拖动会触发 installFollowPauseOnPan 关掉 followMount，届时走下面的正常投影。
        p = { x: vw / 2, y: vh / 2 };
      } else {
        // 【边缘对齐修复】必须用与引擎渲染星点、搜索居中完全相同的投影路径：
        // jnowToView(ra,dec) = JNOW→VIEW，球面点 w=1。之前绕道 OBSERVED→VIEW(w=0)，
        // 在视场中心附近差异小、越靠边缘偏差越大，导致边缘处图标与目标天体不重合。
        var viewVec = jnowToView(mountRaHours, mountDecDeg);
        p = viewToScreen(viewVec);
        if (!p) {
          g.style.display = "none";
          reserveLabelArea(9, 0, 0, 0, 0);
          lastScopeSX = NaN;
          return;
        }
      }
      // 旋转角走 250ms 缓存：省掉每次 2 次跨 WASM convertFrame。
      var ang = northAngleDegCached(force);
      // 望远镜指向可能在当前视场外：贴边显示，避免用户误以为图标没画出来。
      var sx, sy;
      if (followMount) {
        sx = p.x; sy = p.y;
      } else {
        sx = Math.max(26, Math.min(vw - 26, p.x));
        sy = Math.max(30, Math.min(vh - 52, p.y));
        offScreen = Math.abs(sx - p.x) > 0.5 || Math.abs(sy - p.y) > 0.5;
      }
      // 【DOM 去重】拖动时每帧都进到这里，但望远镜指向不动时屏幕位置/角度几乎不变，
      // 反复 setAttribute 会触发浏览器样式重排，是"图标卡顿"的隐藏来源。变化小于阈值就跳过。
      var moved = !finite(lastScopeSX) || Math.abs(sx - lastScopeSX) > 0.6 ||
        Math.abs(sy - lastScopeSY) > 0.6 || Math.abs(ang - lastScopeAng) > 0.25;
      if (moved || force) {
        g.style.display = "";
        g.setAttribute("opacity", offScreen ? "0.75" : "1");
        // translate 到指向像素，rotate 到北向角；viewBox 用像素坐标，框大小随视场缩放。
        g.setAttribute("transform",
          "translate(" + sx.toFixed(1) + "," + sy.toFixed(1) + ") rotate(" + ang.toFixed(1) + ")");
        // 名称是图标组的子元素，跟随同一锚点；反向旋转抵消图标旋转，文字始终水平可读。
        if (nameEl) {
          var name = scopeName || "望远镜";
          if (nameEl.textContent !== name) nameEl.textContent = name;
          var half = Math.min(vw / 2 - 8, Array.from(name).length * 6.5 + 4);
          var nx = Math.max(half + 4, Math.min(vw - half - 4, sx));
          nameEl.setAttribute("x", (nx - sx).toFixed(1));
          reserveLabelArea(9, (nx - half) / vw, (sy + 24) / vh,
                           (nx + half) / vw, (sy + 44) / vh);
          nameEl.setAttribute("transform", "rotate(" + (-ang).toFixed(1) + ")");
          nameEl.style.display = "";
        }
        lastScopeSX = sx; lastScopeSY = sy; lastScopeAng = ang;
      }
    } catch (e) { g.style.display = "none"; if (nameEl) nameEl.style.display = "none"; }
  }

  /**
   * 罗盘：固定在屏幕底部中央的小十字，四个字按“当前视线方位”绕中心排布。
   * 视线朝北时 北在上/东在右/南在下/西在左；朝南时自动翻转，和真实星空一致。
   * 实测引擎 OBSERVED→VIEW：yaw=0 视线朝北，yaw=90 朝东，yaw=180 朝南，yaw=270 朝西。
   */
  function publishCompass(force) {
    var g = document.getElementById("compass-model");
    if (!g) return;
    if (!compassEnabled) {
      g.style.display = "none";
      reserveLabelArea(8, 0, 0, 0, 0);
      return;
    }
    // 罗盘 10Hz 足够，跟随时不必每个 change 都改 DOM。
    var nowMs = Date.now();
    if (!force && nowMs - lastCompassPushMs < 100) return;
    lastCompassPushMs = nowMs;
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
    var cy = h - 52;
    var cx = [w / 2, w - 52, 52].find(function (x) {
      return !panelBounds.some(function (b) {
        return b && x + 35 > b[0] * w && x - 35 < b[2] * w &&
          cy + 35 > b[1] * h && cy - 35 < b[3] * h;
      });
    });
    if (cx === undefined) {
      g.style.display = "none";
      reserveLabelArea(8, 0, 0, 0, 0);
      return;
    }
    reserveLabelArea(8, (cx - 35) / w, (cy - 35) / h, (cx + 35) / w, (cy + 35) / h);
    g.setAttribute("transform", "translate(" + cx + "," + cy + ")");
    g.style.display = "";
  }

  /**
   * 创建梅西耶/著名深空天体圈。
   * 关键性能修复：圈标不接管 pointer-events（CSS 统一 none），命中改为短按后用
   * 屏幕坐标反查；同时预计算每个天体的 JNOW 单位向量，避免拖动时每帧 110 次
   * WASM convertFrame 调用——那是之前圈一开就卡死的主因。
   */
  function initMessierOverlay() {
    var root = document.getElementById("messier-overlay");
    if (!root || messierNodes.length || !window.BeichenMessier || !engine) return;
    window.BeichenMessier.list.forEach(function (item) {
      var g = document.createElementNS("http://www.w3.org/2000/svg", "g");
      g.setAttribute("class", "messier-item");
      g.setAttribute("data-id", item.id);
      g.setAttribute("pointer-events", "none");
      g.style.display = "none";
      var ellipse = document.createElementNS("http://www.w3.org/2000/svg", "ellipse");
      ellipse.setAttribute("rx", "17");
      ellipse.setAttribute("ry", "11");
      ellipse.setAttribute("fill", "none");
      ellipse.setAttribute("stroke", "#4dd0e1");
      ellipse.setAttribute("stroke-width", "1.6");
      ellipse.setAttribute("stroke-opacity", "0.9");
      var label = document.createElementNS("http://www.w3.org/2000/svg", "text");
      label.setAttribute("x", "0");
      label.setAttribute("y", "-17");
      label.setAttribute("text-anchor", "middle");
      label.textContent = item.name;
      g.appendChild(ellipse);
      g.appendChild(label);
      root.appendChild(g);
      var j = engine.s2c(item.raHours * Math.PI / 12, item.decDegrees * engine.D2R);
      messierNodes.push({
        item: item, node: g,
        j: [j[0], j[1], j[2]],
        sx: NaN, sy: NaN, visible: false
      });
    });
  }

  /** 屏幕坐标命中梅西耶圈（半径 22px），由短按回调调用，不影响拖动。 */
  function messierHitAt(px, py) {
    var best = null, bestD = 22 * 22;
    for (var i = 0; i < messierNodes.length; i++) {
      var e = messierNodes[i];
      if (!e.visible) continue;
      var dx = px - e.sx, dy = py - e.sy;
      var d = dx * dx + dy * dy;
      if (d < bestD) { bestD = d; best = e; }
    }
    return best ? selectMessier(best.item.id) : false;
  }

  function selectMessier(id) {
    var item = window.BeichenMessier && window.BeichenMessier.byId(id);
    if (!item || !engine) return false;
    try {
      var obj = null;
      try { obj = BeichenSky.resolveObj(id); } catch (e) {}
      if (obj) { try { engine.core.selection = obj; } catch (e2) {} }
      var hit = targetHit(id);
      if (!hit) return false;
      BeichenSky.centerOnRaDec(hit.raHours, hit.decDegrees, 0.6);
      notify("onTargetSelected", JSON.stringify(hit));
      return true;
    } catch (e) { return false; }
  }

  /**
   * 按当前视图刷新天体圈位置。
   * 性能：每帧只做 4 次 convertFrame（构造 ICRF→VIEW 旋转矩阵 + 中心方向），
   * 110 个天体全部走纯 JS 矩阵乘法；再用点积剔除视场外目标、位置变化小于
   * 0.7px 不写 DOM。实测拖动时不再有明显的叠加层掉帧。
   */
  function publishMessier(force) {
    var now = Date.now();
    if (!force && now - lastMessierDrawMs < 80) return;
    lastMessierDrawMs = now;
    if (!messierNodes.length) return;
    var root = document.getElementById("messier-overlay");
    if (!root) return;
    if (!messierEnabled || !engine || !ready) {
      if (root.style.display !== "none") {
        root.style.display = "none";
        for (var k = 0; k < messierNodes.length; k++) messierNodes[k].visible = false;
      }
      return;
    }
    root.style.display = "";
    var w = canvas ? (canvas.clientWidth || window.innerWidth || 1) : (window.innerWidth || 1);
    var h = canvas ? (canvas.clientHeight || window.innerHeight || 1) : (window.innerHeight || 1);
    var obs = (engine.core && engine.core.observer) || engine.observer;
    var sign = viewForwardSign();
    var fov = finite(engine.core.fov) ? engine.core.fov : (45 * engine.D2R);
    try {
      // ICRF 三个基向量在 VIEW 中的像；ICRF→VIEW 是纯旋转，故对任意向量线性。
      var ex = engine.convertFrame(obs, "ICRF", "VIEW", [1, 0, 0, 0]);
      var ey = engine.convertFrame(obs, "ICRF", "VIEW", [0, 1, 0, 0]);
      var ez = engine.convertFrame(obs, "ICRF", "VIEW", [0, 0, 1, 0]);
      var cJ = engine.convertFrame(obs, "VIEW", "ICRF", [0, 0, sign, 0]);
      if (!ex || !ey || !ez || !cJ) return;
      messierMatrix = [ex, ey, ez];
      var cosLimit = Math.cos(Math.min(1.4, fov * 0.8));
      for (var i = 0; i < messierNodes.length; i++) {
        var e = messierNodes[i];
        var jx = e.j[0], jy = e.j[1], jz = e.j[2];
        // 视场外快速剔除（ICRF 下直接点积，无需投影）
        if (jx * cJ[0] + jy * cJ[1] + jz * cJ[2] < cosLimit) {
          if (e.visible) { e.node.style.display = "none"; e.visible = false; e.sx = NaN; e.sy = NaN; }
          continue;
        }
        var vx = jx * ex[0] + jy * ey[0] + jz * ez[0];
        var vy = jx * ex[1] + jy * ey[1] + jz * ez[1];
        var vz = jx * ex[2] + jy * ey[2] + jz * ez[2];
        // 与引擎/望远镜图标统一用立体投影，边缘位置才与真实天体一致。
        var p = viewToScreen([vx, vy, vz]);
        var sx = p ? p.x : NaN, sy = p ? p.y : NaN;
        if (!finite(sx) || sx < -40 || sx > w + 40 || sy < -40 || sy > h + 40) {
          if (e.visible) { e.node.style.display = "none"; e.visible = false; e.sx = NaN; e.sy = NaN; }
          continue;
        }
        if (!e.visible) { e.node.style.display = ""; e.visible = true; }
        if (!finite(e.sx) || Math.abs(sx - e.sx) > 0.7 || Math.abs(sy - e.sy) > 0.7) {
          e.node.setAttribute("transform", "translate(" + sx.toFixed(1) + "," + sy.toFixed(1) + ")");
          e.sx = sx; e.sy = sy;
        }
      }
    } catch (err) { /* 单帧异常不影响星图本体 */ }
  }

  function targetHit(query, fallbackName) {
    if (!engine) return null;
    var record = BeichenZH.lookup(query);
    var m = BeichenZH.messier(query);
    var obj = window.BeichenSky.resolveObj(query);
    var rd = objectRadDec(obj);
    var names = obj ? objNames(obj) : [];
    if (record && record.icrf && (!finite(rd.raHours) || !finite(rd.decDegrees))) {
      rd = icrfToJnow(engine.s2c(record.icrf[0], record.icrf[1]));
    }
    if (m && (!finite(rd.raHours) || !finite(rd.decDegrees))) {
      rd = icrfToJnow(engine.s2c(m.raDeg * Math.PI / 180, m.decDeg * Math.PI / 180));
    }
    if (!finite(rd.raHours) || !finite(rd.decDegrees)) return null;
    return {
      name: record ? record.name : m ? m.name : displayName(names, fallbackName || query),
      designations: names.length ? names : [record ? record.id : m ? m.id : query],
      raHours: rd.raHours, decDegrees: rd.decDegrees
    };
  }

  function displayName(names, fallback) {
    // 引擎的第一个名称可能只是编号或英文俗名，先对照本地星表的全部标识。
    for (var j = 0; j < names.length; j++) {
      var record = BeichenZH.lookup(names[j]);
      if (record) return record.name;
    }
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
    var seen = Object.create(null);
    function push(name, latin) {
      if (!name || seen[name]) return;
      var hit = targetHit(latin, name);
      if (hit && !seen[hit.name]) {
        seen[hit.name] = 1;
        out.push(hit);
      }
    }
    var entries = BeichenZH.entries();
    for (var i = 0; i < entries.length && out.length < 12; i++) {
      var e = entries[i];
      if (e.zh.indexOf(q) === 0 || e.keys.some(function (key) {
        return key.indexOf(compact) === 0;
      })) push(e.zh, e.latin);
    }
    return JSON.stringify(out);
  }

  window.BeichenSky = {
    reserveLabelArea: reserveLabelArea,
    /** 初始化引擎。config: {wasmFile, skydataBase?, canvas} */
    init: function (config) {
      config = config || {};
      if (config.skydataBase) skydataBase = config.skydataBase;
      // 与原生画布共用同一份离线名称表。加载失败仍可使用内置词典。
      var namesReady = fetch(absUrl(skydataBase + "skycultures/western/index.json"))
        .then(function (response) { return response.json(); })
        .then(function (data) { BeichenZH.loadNames(data.common_names); })
        .catch(function (err) { reportDiag({ stage: "names-err", error: String(err) }); });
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
      // 手机跟随统一在 JS 定时拉取：Kotlin 不再每帧调 WebView，跨桥开销归零。
      // 顺带在每次拉取时做陈旧数据检查（传感器断开/切后台后自动停止）。
      // 定时器间隔随刷新率档位动态调整（省电/流畅/跟手）。
      installPhonePollTimer();
      reportDiag({ stage: "init" });
      if (!webglSupported()) {
        var noGl = "此设备 WebView 不支持 WebGL（请更新 Android System WebView/Chrome 或开启硬件加速）";
        setStatus(noGl, true);
        reportDiag({ stage: "no-webgl" });
        notify("onEngineError", noGl);
        return false;
      }
      // IndigoObservatory路径：WebGL context 完全交给引擎创建，只同步 CSS 尺寸。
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
            cachedViewForwardSign = null; // 引擎重建后坐标系符号需重新判定
            syncCanvasSize();
            setTimeout(syncCanvasSize, 50);
            // 融合另一位开发者的汉化包：注册开源思源黑体中文子集 TTF，
            // 让引擎 WebGL 原生渲染中文星名/星座名/深空天体名（保留内置 NotoSans 做拉丁回退）。
            if (typeof stel.setFont === "function") {
              try {
                Promise.all([
                  stel.setFont("regular", absUrl("./fonts/beichen-zh-regular.ttf")),
                  stel.setFont("bold", absUrl("./fonts/beichen-zh-bold.ttf"))
                ]).then(function () {
                  reportDiag({ stage: "font-ready" });
                }).catch(function (fe) {
                  reportDiag({ stage: "font-err", error: String(fe) });
                });
              } catch (fe) { reportDiag({ stage: "font-err", error: String(fe) }); }
            }
            reportDiag({ stage: "ready", gl: !!(canvas && (canvas.getContext("webgl") || canvas.getContext("experimental-webgl"))) });
            // 2 秒后上报渲染循环稳定后的真实 buffer：dpr 锁定生效时 buffer 应 == CSS 尺寸，
            // 且不再每帧膨胀；这是"最流畅"修复是否真正生效的直接证据。
            setTimeout(function () { reportDiag({ stage: "steady" }); }, 2000);
            try { addDataSources(stel); } catch (e) {}
            applyObserver();
            applyTime();
            applyFov();
            applySkyAppearance();
            applyAtmosphereVisibility();
            applyLandscapeVisibility();
            // IndigoObservatory①：修复引擎触摸状态机残留触点导致的拖动/缩放失效。
            try { installTouchRecovery(stel); } catch (e) {}
            // 用户拖动/缩放星图时暂停姿态跟随，避免手指与传感器抢视角。
            try { installFollowPauseOnPan(); } catch (e) {}
            // IndigoObservatory②：短按检测走 sky-tap.js；引擎在 touchend 时自己设置 core.selection，
            // 这里延后读取选中并上报，不再手动算角距。
            try {
              if (window.BeichenSkyTap) {
                window.BeichenSkyTap.install(canvas, function (x, y) { onCanvasTap(x, y); });
              }
            } catch (e) {}
            // IndigoObservatory③：引擎 change 回调里读 core.selection，点选/搜索/GOTO 全部走同一路径。
            // 用 rAF 合并：引擎拖动时一帧可能触发多次 change，只刷新一次叠加层。
            try {
              stel.change(function () {
                if (overlayPending) return;
                overlayPending = true;
                requestAnimationFrame(function () {
                  overlayPending = false;
                  publishView(false);
                  publishCompass(false);
                  // 跟随（手机/赤道仪）时视线连续转动：选中框与梅西耶圈此时既看不清、
                  // 又要在每帧做多次跨 WASM 变换，跳过它们，把性能留给星图本身。
                  if (!followPhone && !followMount) {
                    publishSelectionFromEngine(false);
                    publishMessier(false);
                  }
                  // 望远镜图标必须始终跟随（含手机姿态跟随），否则用户看不到赤道仪指向
                  // 落在哪、或图标退化成只靠 1.2s 轮询驱动而"1 秒跳一次"。
                  // 函数内部 16ms 节流 + DOM 去重，跟随时每帧调用也不会拖慢星图。
                  publishMountOverlay(false);
                });
              });
            } catch (e) {}
            applyDssVisibility();
            ready = true;
            initMessierOverlay();
            publishCompass(true);
            publishMessier(true);
            setStatus("", false);
            namesReady.then(function () { notify("onReady", ""); });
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
      mountRaHours = ra;
      mountDecDeg = dec;
      mountVec = (isFinite(ra) && isFinite(dec)) ? jnowToLook(ra, dec) : null;
      if (followMount && mountVec && engine) {
        // lookAt 会触发 change 回调刷新叠加层，这里不再 force 重算，避免每轮重复变换。
        // 【流畅度关键】给一个平滑插值时长，让引擎在两次串口采样之间逐帧过渡，
        // 而不是每次把视角"瞬移"到新位置（后者就是 4Hz 顿挫感的根源）。
        try { engine.lookAt(mountVec.slice(0, 3), MOUNT_FOLLOW_LOOK_S); } catch (e) {}
      } else {
        // 非跟随：星图静止，没有 change 回调，需要主动 force 刷新望远镜图标位置。
        publishMountOverlay(true);
      }
      return true;
    },

    setFollowMount: function (enabled) {
      followMount = !!enabled;
      if (followMount && mountVec && engine) {
        // 开启跟随时用较长的平滑过渡，避免视角"啪"一下跳到赤道仪位置。
        try { engine.lookAt(mountVec.slice(0, 3), MOUNT_FOLLOW_LOCK_S); } catch (e) {}
      }
      notify("onFollowMountChanged", followMount ? "true" : "false");
      return true;
    },

    /** 开关手机姿态跟随（AR 观星）。开启后由 JS 定时器从 AndroidSky 拉取最新姿态。 */
    setPhoneFollow: function (enabled) {
      var on = !!enabled;
      lastPhoneLookMs = 0;
      lastPhoneUtcMs = -1;
      lastAppliedAz = NaN;
      lastAppliedAlt = NaN;
      if (!on) {
        followPhone = false;
        pendingPhoneOrientation = null;
        notify("onPhoneFollowChanged", "false");
        return true;
      }
      // 之前拖动星图可能留下 userPointerActive=true，导致开启跟随被静默拒绝。
      // 用户明确点开跟随时，以本次操作为准，强制清掉这个残留状态。
      userPointerActive = false;
      followPhone = true;
      // 不主动拉第一帧：定时器会取到 Kotlin 侧的最新姿态。
      return true;
    },

    /**
     * 动态调整手机跟随刷新率，即时生效（跟随进行中也可用）。
     * @param lookMinMs 两次 lookAt 的最小间隔 ms（越小越跟手、越耗性能）
     * @param minMoveDeg 静止死区°，小于该变化不重绘
     */
    setPhoneFollowRate: function (lookMinMs, minMoveDeg) {
      var ms = Number(lookMinMs), deg = Number(minMoveDeg);
      if (isFinite(ms)) PHONE_LOOK_MIN_INTERVAL_MS = Math.max(16, Math.min(500, ms));
      if (isFinite(deg)) PHONE_MIN_MOVE_DEG = Math.max(0, Math.min(5, deg));
      // 拉取间隔对齐传感器实际采样率（约 45Hz = 22ms）：传感器本来就 22ms 才出一个新样本，
      // 16ms 拉取有约 30% 是重复数据（会被时间戳过滤），纯浪费跨桥调用。
      // 22ms 拉取既不漏掉任何新样本、跟手度不变，又能减少约三成的 WebView→Kotlin 跨桥开销。
      // lookAt 间隔仍保持传入的 16ms，保证拿到新数据当帧就转。
      PHONE_POLL_INTERVAL_MS = 22;
      // 重置去重时间戳，避免切档后第一帧因间隔判断被吞掉。
      lastPhoneLookMs = 0;
      installPhonePollTimer();
      return true;
    },

    /**
     * 兼容旧调用：Android 直接推送一帧姿态。正常路径已改为 JS 拉取，
     * 这里仍保留给外部脚本/诊断使用。
     */
    setPhoneOrientation: function (azimuthDeg, altitudeDeg, utcMs) {
      var az = Number(azimuthDeg), alt = Number(altitudeDeg), ts = Number(utcMs);
      if (!isFinite(az) || !isFinite(alt) || alt < -90 || alt > 90 || !isFinite(ts)) return false;
      lastPhoneUtcMs = ts;
      pendingPhoneOrientation = {azimuthDeg: az, altitudeDeg: alt, utcMs: ts};
      return applyPhoneOrientation();
    },

    /** 开关望远镜视场框叠加层（默认开启）。 */
    setScopeVisible: function (enabled) {
      scopeEnabled = !!enabled;
      publishMountOverlay(true);
      return true;
    },

    /** 自定义望远镜名称，显示在图标下方（与图标同锚点，文字保持水平）。 */
    setScopeName: function (name) {
      scopeName = (name == null) ? "" : String(name).slice(0, 24);
      publishMountOverlay(true);
      return true;
    },

    /** 开关跟随星空的方位罗盘。 */
    setCompassVisible: function (enabled) {
      compassEnabled = !!enabled;
      publishCompass(true);
      return true;
    },

    /** 开关梅西耶天体圈（默认关闭）。 */
    setMessierVisible: function (enabled) {
      messierEnabled = !!enabled;
      publishMessier(true);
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
     * IndigoObservatory同款网格开关：
     * equatorialGrid / azimuthalGrid / meridian / constellationLines
     */
    setSkyAppearance: function (equatorialGrid, azimuthalGrid, meridian, constellationLines) {
      pendingSkyAppearance = {
        equatorialGrid: !!equatorialGrid,
        azimuthalGrid: !!azimuthalGrid,
        meridian: !!meridian,
        constellationLines: !!constellationLines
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
      var record = BeichenZH.lookup(q);
      if (record) {
        add(record.id);
        record.aliases.forEach(function (alias) {
          if (!/[一-鿿]/.test(alias) && BeichenZH.lookup(alias) === record) add(alias);
        });
      }
      if (record === null) return null; // 多义别名由联想列表消歧
      if (!record) { add(q); add(latin); }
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
      var request = ++selectionRequest;
      try {
        var obj = this.resolveObj(name);
        if (!obj) {
          // 星表坐标可用而瓦片尚未载入时，清除旧选中，交由 Android 用查询结果居中。
          engine.core.selection = 0;
          lastSelectionKey = "";
          var hit = targetHit(name);
          if (!hit) return false;
          notify("onTargetSelected", JSON.stringify(hit));
          // 居中后瓦片才可能载入。只补选中标签，不改变视角，不覆盖后续触摸。
          var attempts = 0;
          var retry = function () {
            if (request !== selectionRequest || !engine || engine.core.selection) return;
            var loaded = window.BeichenSky.resolveObj(name);
            if (loaded) publishSelection(loaded);
            else if (++attempts < 5) setTimeout(retry, 350);
          };
          setTimeout(retry, 350);
          return false;
        }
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

    clearSelection: function () {
      selectionRequest++;
      lastSelectionKey = "";
      if (engine && engine.core) engine.core.selection = 0;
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
      onCanvasTap(px, py);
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
