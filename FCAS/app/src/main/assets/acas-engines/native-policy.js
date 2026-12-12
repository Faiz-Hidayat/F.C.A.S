// Host services used by the bundled Maia and Fusion modules.
(() => {
    const call = (operation, ...args) => fcasNative(operation, JSON.stringify(args));
    const timers = new Map();
    let nextTimer = 0;

    globalThis.window = globalThis;
    globalThis.performance = { now: () => Number(call("clock")) };
    globalThis.crypto = {
        getRandomValues(values) {
            for (let i = 0; i < values.length; i++) values[i] = Number(call("random"));
            return values;
        }
    };
    globalThis.console = { log() {}, warn() {}, error() {} };
    globalThis.setTimeout = (callback, delay) => {
        const id = ++nextTimer;
        timers.set(id, callback);
        call("schedule", id, delay);
        return id;
    };
    globalThis.clearTimeout = id => {
        if (timers.delete(id)) call("cancel", id);
    };
    globalThis.fcasRunTimer = id => {
        const callback = timers.get(id);
        if (!callback) return;
        timers.delete(id);
        callback();
    };
    globalThis.URL = class {
        constructor(path, base) {
            const parts = base.slice("file:///".length).split("/").slice(0, -1);
            for (const part of path.split("/")) {
                if (part === "..") parts.pop();
                else if (part !== "." && part) parts.push(part);
            }
            this.href = "file:///" + parts.join("/");
        }
    };
    globalThis.fetch = async ({ href }) => {
        const asset = call("asset", href.slice("file:///".length));
        if (asset === undefined) throw new Error("Policy data is missing: " + href);
        return { json: async () => JSON.parse(asset) };
    };
    globalThis.FcasUci = {
        ready: () => call("ready"),
        line: value => call("line", value),
        error: value => call("error", value),
        stockfish: command => call("stockfish", command),
        maiaStart: port => call("maiaStart", port),
        maiaInfer: (...args) => call("maiaInfer", ...args),
        maiaCancel: port => call("maiaCancel", port)
    };
    import("./engine-host.js").catch(error => FcasUci.error(error.message));
})();
