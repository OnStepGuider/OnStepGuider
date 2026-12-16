const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const source = name => fs.readFileSync(path.join(__dirname, "../../main/assets/stellarium", name), "utf8");

function skyFixture(width, height) {
  const blocks = [], hits = [], timers = [], clears = [];
  const compass = { style: {}, setAttribute(key, value) { this[key] = value; } };
  const engine = {
    core: {}, _labels_set_blocker: (slot, ...rect) => { blocks[slot] = rect; },
    getObj: () => null, s2c: (ra, dec) => [ra, dec], c2s: v => v,
    convertFrame: (_, from, to, v) => v, anp: a => a, anpm: a => a
  };
  const context = {
    innerWidth: width, innerHeight: height, mockEngine: engine,
    document: { getElementById: id => id === "compass-model" ? compass : null },
    AndroidSky: { onTargetSelected: json => hits.push(JSON.parse(json).name),
      onSelectionCleared: reason => clears.push(reason) },
    setTimeout: fn => timers.push(fn)
  };
  context.window = context;
  vm.runInNewContext(source("beichen-zh.js"), context);
  vm.runInNewContext(source("beichen-app.js")
    .replace("var engine = null;", "var engine = window.mockEngine;")
    .replace("var ready = false;", "var ready = true;"), context);
  return { sky: context.BeichenSky, blocks, compass, hits, timers, engine, clears };
}

test("a blank tap clears a sticky engine selection and cancels delayed selection", () => {
  const { sky, engine, clears, hits, timers } = skyFixture(800, 360);
  sky.selectByName("M31");
  engine.D2R = Math.PI / 180;
  engine.s2c = () => [0, 0, -1];
  engine.core.selection = { getInfo: () => [0, 0, -1], designations: () => ["Vega"] };
  sky.pick(400, 180);
  assert.equal(hits.length, 2);
  sky.pick(100, 50);
  assert.deepEqual(clears, ["tap"]);
  assert.ok(!engine.core.selection);
  sky.resolveObj = id => ({ id });
  timers.shift()();
  assert.ok(!engine.core.selection);
  assert.equal(hits.length, 2);
});

test("only short stationary single touches can toggle the sky controls", () => {
  const listeners = {}, taps = [];
  const { install } = require("../../main/assets/stellarium/sky-tap.js");
  let time = 0;
  install({ addEventListener: (name, fn) => { listeners[name] = fn; } },
    (x, y) => taps.push([x, y]), () => time, callback => callback());
  const p = { clientX: 60, clientY: 30 };
  const start = () => listeners.touchstart({ touches: [p] });
  const end = () => listeners.touchend({ touches: [], changedTouches: [p] });
  start(); listeners.touchmove({ touches: [{ clientX: 90, clientY: 30 }] }); end();
  start(); listeners.touchstart({ touches: [p, p] }); end();
  start(); listeners.touchcancel(); end();
  start(); time = 600; end();
  assert.deepEqual(taps, []);
  start(); end();
  assert.deepEqual(taps, [[60, 30]]);
});

test("site sync uses signed degrees and the device instant, including after a second sync", () => {
  const { sky, engine } = skyFixture(800, 480);
  engine.observer = {};
  engine.D2R = Math.PI / 180;
  engine.date2MJD = d => d.getTime() / 86400000 + 40587;
  for (const [lat, lon, time] of [[22.5431, 114.0579, 1797428775795], [-12.0464, -77.0428, 1797428895795]]) {
    assert.equal(sky.setObserver(lat, lon, time), true);
    assert.equal(engine.observer.latitude, lat * engine.D2R);
    assert.equal(engine.observer.longitude, lon * engine.D2R);
    assert.equal(engine.observer.utc, engine.date2MJD(new Date(time)));
  }
});

test("compass moves, hides and releases its label area when panels change", () => {
  for (const [w, h] of [[533, 320], [914, 411], [1280, 800]]) {
    const { sky, blocks, compass } = skyFixture(w, h);
    sky.reserveLabelArea(4, 0, 0.5, 0.6, 1);
    assert.deepEqual(blocks[4], [0, 0.5, 0.6, 1]);
    assert.equal(compass.transform, `translate(${w - 52},${h - 52})`);
    assert.ok(blocks[8][0] > 0.6);
    sky.reserveLabelArea(7, 0.6, 0.5, 1, 1);
    assert.equal(compass.style.display, "none");
    assert.deepEqual(blocks[8], [0, 0, 0, 0]);
    sky.reserveLabelArea(4, 0, 0, 0, 0);
    assert.equal(compass.style.display, "");
    assert.equal(compass.transform, `translate(${w / 2},${h - 52})`);
  }
});

test("a late tile cannot restore a previous or dismissed selection", () => {
  const { sky, hits, timers, engine } = skyFixture(533, 320);
  engine.core.selection = { id: "old" };
  assert.equal(sky.selectByName("M31"), false);
  assert.ok(!engine.core.selection);
  assert.equal(sky.selectByName("M42"), false);
  assert.deepEqual(hits, ["仙女座星系 M31", "猎户座大星云 M42"]);
  sky.resolveObj = id => ({ id });
  timers.shift()();
  assert.ok(!engine.core.selection);
  sky.clearSelection();
  timers.shift()();
  assert.ok(!engine.core.selection);
  assert.equal(hits.length, 2);
});
