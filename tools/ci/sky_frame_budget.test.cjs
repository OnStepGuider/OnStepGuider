// Run with node --test tools/ci/sky_frame_budget.test.cjs. No WebGL, network or npm dependencies.
const test = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { runInNewContext } = require('node:vm');

const asset = name => readFileSync(join(__dirname, '../../app/src/main/assets/stellarium', name), 'utf8');
function renderer() {
    let seq = 0;
    const frames = new Map();
    const window = {
        requestAnimationFrame(fn) { frames.set(++seq, fn); return seq; },
        cancelAnimationFrame(id) { frames.delete(id); },
    };
    runInNewContext(asset('sky-frame-budget.js'), { window });
    let now = 0;
    function tick(count) {
        for (let i = 0; i < count; ++i) {
            const callbacks = [...frames.values()];
            frames.clear();
            for (const callback of callbacks) callback(now);
            now += 1000 / 60;
        }
    }
    return {window, tick, frames};
}

test('the bundled engine still uses the targeted render loop and loads after the budget', () => {
    const html = asset('beichen-index.html');
    assert.match(html, /sky-frame-budget\.js[\s\S]+stellarium-web-engine\.js/);
    const engine = asset('stellarium-web-engine.js');
    assert.match(engine, /var render=function\(/);
    assert.match(engine, /window\.requestAnimationFrame\(render\)/);
});

test('heat reduces only WebGL rendering and resets on the next display tick', () => {
    for (const fps of [0, 30, 15, 8, 4]) {
        const {window, tick} = renderer();
        let scenes = 0;
        let overlays = 0;
        function render() { ++scenes; window.requestAnimationFrame(render); }
        function input() { ++overlays; window.requestAnimationFrame(input); }
        window.beichenSkyFps(fps);
        window.requestAnimationFrame(render);
        window.requestAnimationFrame(input);
        tick(60);
        assert.equal(scenes, fps || 60);
        assert.equal(overlays, 60);
        window.beichenSkyFps(0);
        tick(60);
        assert.equal(scenes, (fps || 60) + 60);
    }
});

test('a skipped frame can still be cancelled with the original animation handle', () => {
    const {window, tick, frames} = renderer();
    window.beichenSkyFps(4);
    let count = 0;
    function render() { ++count; }
    window.requestAnimationFrame(render);
    tick(1);
    const handle = window.requestAnimationFrame(render);
    tick(3);
    window.cancelAnimationFrame(handle);
    tick(60);
    assert.equal(count, 1);
    assert.equal(frames.size, 0);
});
