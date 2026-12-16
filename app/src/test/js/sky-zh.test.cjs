// Run with node --test app/src/test/js/sky-zh.test.cjs
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { inflateSync } = require("node:zlib");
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

// EPHE v2 stores the bytes of each column together. The engine looks up stars
// by HIP, but deep-sky objects by the first designation, including "NAME ".
test("every named star and English DSO label in the shipped tiles has a native label", () => {
  const names = JSON.parse(source("skydata/skycultures/western/index.json")).common_names;
  for (const category of ["stars", "dso"]) {
    const stars = category === "stars";
    const root = path.join(dir, "skydata", category);
    let count = 0;
    for (const file of fs.readdirSync(root, { recursive: true }).filter(f => f.endsWith(".eph"))) {
      const bytes = fs.readFileSync(path.join(root, file));
      const offset = bytes.indexOf(stars ? "STAR" : "DSO ");
      assert.ok(offset >= 0, file);
      const cols = bytes.readUInt32LE(offset + 28);
      const rows = bytes.readUInt32LE(offset + 32);
      const start = offset + 36;
      const fields = {};
      for (let i = start; i < start + cols * 20; i += 20) {
        fields[bytes.toString("ascii", i, i + 4).replace(/\0/g, "")] = bytes.readUInt32LE(i + 12);
      }
      const raw = inflateSync(bytes.subarray(start + cols * 20 + 8));
      for (let i = 0; i < rows; i++) {
        const designation = [];
        for (let j = fields.ids * rows + i; raw[j] && raw[j] !== 124; j += rows) {
          designation.push(raw[j]);
        }
        let id = Buffer.from(designation).toString("utf8");
        if (!id || (!stars && !id.startsWith("NAME "))) continue;
        if (stars) {
          const j = fields.hip * rows + i;
          id = "HIP " + (raw[j] + raw[j + rows] * 256 + raw[j + 2 * rows] * 65536);
        }
        assert.match(names[id]?.[0].native || "", /[一-鿿]/, id);
        count++;
      }
    }
    assert.ok(count >= (stars ? 3528 : 301));
  }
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

test("native sky labels and search agree for every indexed position", () => {
  const names = JSON.parse(source("skydata/skycultures/western/index.json")).common_names;
  zh.loadNames(names);
  let stars = 0;
  for (const [id, [row]] of Object.entries(names)) {
    if (!row.icrf) continue;
    if (id.startsWith("HIP ")) stars++;
    assert.match(row.native, /[一-鿿]/, id);
    assert.equal(zh.lookup(row.native)?.id, id, row.native);
    assert.equal(zh.translate("", id), row.native, id);
    assert.ok(row.icrf.every(Number.isFinite) && Math.abs(row.icrf[1]) <= Math.PI / 2);
  }
  assert.ok(stars >= 3799);
  for (const id of ["M31", "NGC0224", "NAME Andromeda Nebula", "仙女座星系"]) {
    assert.equal(zh.lookup(id).name, "仙女座星系 M31");
  }
  for (const id of ["Vega", "HIP91262", "织女一", "天琴座 α", "α Lyr", "Alpha Lyrae"]) {
    assert.equal(zh.lookup(id).name, "织女星");
  }
  assert.equal(zh.lookup("河鼓二").id, "HIP 97649");
  assert.equal(zh.lookup("Alshain").id, "HIP 98036");
  assert.notEqual(zh.lookup("船尾座 X").id, zh.lookup("船尾座 x").id);
  assert.equal(zh.lookup("C 53").name, "纺锤星系 C53");
  assert.equal(zh.lookup("M102").name, "纺锤星系 M102");
});

test("localized search works before tiles load and preserves solar names", () => {
  const names = JSON.parse(source("skydata/skycultures/western/index.json")).common_names;
  const local = { mockEngine: {
    getObj: id => id === "NAME Sun"
      ? { getInfo: () => [1, 0.3], designations: () => ["NAME Sun"] } : null,
    s2c: (ra, dec) => [ra, dec], c2s: v => v,
    convertFrame: (_, from, to, v) => v,
    anp: a => a < 0 ? a + Math.PI * 2 : a, anpm: a => a
  }};
  local.window = local;
  vm.runInNewContext(source("beichen-zh.js"), local);
  local.BeichenZH.loadNames(names);
  vm.runInNewContext(source("beichen-app.js").replace("var engine = null;", "var engine = window.mockEngine;"), local);
  const search = q => JSON.parse(local.BeichenSky.search(q))[0];
  assert.equal(search("太阳").name, "太阳");
  assert.equal(search("天狼星").name, "天狼星");
  assert.ok(Math.abs(search("天狼星").raHours - 6.7525) < 0.001);
  assert.equal(search("NGC7000").name, "北美洲星云");
  assert.equal(search("HIP 91262").name, "织女星");
  assert.equal(search("不存在的天体"), undefined);
  for (let n = 1; n <= 110; n++) {
    const m = zh.messier("M" + n);
    const row = search(m.name);
    assert.equal(row.name, m.name);
    if (m.alias) assert.deepEqual(search(m.alias), row);
  }
  assert.ok(JSON.parse(local.BeichenSky.suggest("织女")).some(r => r.name === "织女星"));
});
