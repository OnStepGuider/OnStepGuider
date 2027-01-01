// Local WebView only. Leave overlays, resize and input frames on the native clock.
// The bundled Stellarium engine schedules its WebGL loop as requestAnimationFrame(render).
(function (win) {
    'use strict';
    const raf = win.requestAnimationFrame.bind(win);
    const cancel = win.cancelAnimationFrame.bind(win);
    const pending = new Map();
    let last = -Infinity;
    let gap = 0;

    win.beichenSkyFps = function (fps) {
        gap = Number.isFinite(fps) && fps > 0 ? 1000 / fps : 0;
    };
    win.requestAnimationFrame = function (callback) {
        if (!gap || !callback || callback.name !== 'render') return raf(callback);
        const id = raf(function step(time) {
            if (gap && time - last < gap - 0.5) {
                pending.set(id, raf(step));
                return;
            }
            pending.delete(id);
            last = time;
            callback.call(win, time);
        });
        return id;
    };
    win.cancelAnimationFrame = function (id) {
        cancel(pending.has(id) ? pending.get(id) : id);
        pending.delete(id);
    };
})(window);
