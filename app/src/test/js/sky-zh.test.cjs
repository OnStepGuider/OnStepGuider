// Run with node --test app/src/test/js/sky-zh.test.cjs
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const dir = path.resolve(__dirname, "../../main/assets/stellarium");
const ctx = {};
ctx.window = ctx;
const source = file => fs.readFileSync(path.join(dir, file), "utf8");
vm.runInNewContext(source("beichen-zh.js"), ctx);
const zh = ctx.BeichenZH;

test("110 Chinese Messier labels and their catalog aliases round-trip", () => {
  const aliases = new Set();
  const names = JSON.parse(source("skydata/skycultures/western/index.json")).common_names;
  for (let n = 1; n <= 110; n++) {
    const m = zh.messier("M" + n);
    assert.match(m.name, /[一-鿿]/);
    assert.ok(m.name.endsWith(" M" + n));
    assert.equal(zh.toLatin(m.name), "M " + n);
    assert.equal(names[m.id][0].native, m.name);
    if (m.alias) assert.equal(names[m.alias][0].native, m.name);
    if (m.alias) aliases.add(m.alias);
    for (const key of ["M " + n, "m0" + n, "Messier " + n, m.alias].filter(Boolean)) {
      assert.equal(zh.translate("", key), m.name);
      assert.equal(zh.messier(key).id, m.id);
    }
  }
  assert.equal(aliases.size, 108);
  assert.equal(zh.translate("", "NAME ngc0224"), "仙女座星系 M31");
  assert.equal(zh.translate("", "IC4725"), "人马座疏散星团 M25");
  assert.equal(zh.translate("", "NGC 99999"), "NGC 99999");
  assert.equal(zh.toLatin("天狼星"), "Sirius");
  assert.equal(zh.translate("", "α Ori"), "猎户座 α");
});

test("88 distinct Chinese constellation names", () => {
  const data = JSON.parse(source("skydata/skycultures/western/index.json"));
  const names = data.constellations.map(c => c.common_name.native);
  assert.equal(new Set(names).size, 88);
  names.forEach(name => assert.match(name, /[一-鿿]/));
});

test("missing tiles use catalog coordinates and never create unresolved zero hits", () => {
  // Identity frame conversion isolates lookup from the WASM ephemeris.
  ctx.mockEngine = {
    getObj: () => null, s2c: (a, b) => [a, b], c2s: v => v,
    convertFrame: (_, from, to, v) => {
      assert.equal(from, "ICRF");
      assert.equal(to, "JNOW");
      return v;
    },
    anp: a => a < 0 ? a + 2 * Math.PI : a, anpm: a => a
  };
  vm.runInNewContext(source("beichen-app.js").replace("var engine = null;", "var engine = window.mockEngine;"), ctx);
  const sky = ctx.BeichenSky;
  for (let i = 1; i <= 110; i++) {
    const [hit] = JSON.parse(sky.search("M" + i));
    assert.ok(hit.raHours >= 0 && hit.raHours < 24 && Math.abs(hit.decDegrees) <= 90);
    assert.deepEqual(JSON.parse(sky.search(hit.name))[0].name, hit.name);
  }
  const [m31] = JSON.parse(sky.search("仙女座星系"));
  assert.ok(Math.abs(m31.raHours - 0.712) < 0.01 && Math.abs(m31.decDegrees - 41.27) < 0.01);
  assert.equal(JSON.parse(sky.search("NGC224"))[0].name, m31.name);
  assert.ok(JSON.parse(sky.suggest("NGC22")).some(hit => hit.name === m31.name));
  assert.equal(sky.suggest("天狼星"), "[]");
});
