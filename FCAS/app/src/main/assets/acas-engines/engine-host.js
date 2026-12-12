let worker;
let controller;
let sendCommand;
let pending = [];
let run = 0;
let nextMaiaPort = 0;
let stockfish;
const maiaPorts = new Map();

function encode(buffer) {
    const bytes = new Uint8Array(buffer);
    if (typeof bytes.toBase64 === "function") return bytes.toBase64();
    let binary = "";
    for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode(...bytes.subarray(i, i + 8192));
    return btoa(binary);
}

function decode(value) {
    if (typeof Uint8Array.fromBase64 === "function") return Uint8Array.fromBase64(value).buffer;
    return Uint8Array.from(atob(value), char => char.charCodeAt(0)).buffer;
}

function makeMaiaPort() {
    const portId = ++nextMaiaPort;
    const port = {
        postMessage(message) {
            if (message.type === "init" || message.type === "download") {
                FcasUci.maiaStart(portId);
            } else if (message.type === "inference") {
                const { id, batchSize, tokens, eloSelfs, eloOppos } = message;
                FcasUci.maiaInfer(portId, id, batchSize, encode(tokens), encode(eloSelfs), encode(eloOppos));
            }
        },
        cancelInference() { FcasUci.maiaCancel?.(portId); },
        terminate() {
            this.cancelInference();
            maiaPorts.delete(portId);
        }
    };
    maiaPorts.set(portId, port);
    return port;
}

function makeStockfishPort() {
    stockfish = {
        postMessage: command => FcasUci.stockfish(command),
        terminate() {
            stockfish = null;
            FcasUci.stockfish("quit");
        }
    };
    return stockfish;
}

function deliverMaia(port, data) {
    maiaPorts.get(port)?.onmessage?.({ data });
}

function connect(handler) {
    sendCommand = handler;
    const queued = pending;
    pending = [];
    queued.forEach(sendCommand);
}

function report(error) {
    FcasUci.error(error?.message || String(error));
}

async function startNative(engine, generation) {
    if (engine === "maia") {
        const { default: MaiaEngine } = await import("./app/assets/engines/Maia3/maiaEngine.js");
        if (generation !== run) return;
        controller = new MaiaEngine({ createPort: makeMaiaPort, onMessage: line => FcasUci.line(line), onError: report });
        const active = controller;
        connect(command => Promise.resolve(active.uci(command)).catch(report));
    } else {
        const { default: FusionEngine } = await import("./app/assets/engines/Fusion/fusionEngine.js");
        if (generation !== run) return;
        controller = new FusionEngine(line => FcasUci.line(line), report, 0, {
            stockfish: makeStockfishPort,
            maia: makeMaiaPort
        });
        const active = controller;
        connect(command => active.command(command));
    }
}

function startBrowserWorker(engine) {
    const path = engine === "maia"
        ? "./app/assets/engines/Maia3/acasWorker.js?provider=wasm"
        : "./app/assets/engines/Fusion/fusionWorker.js";
    const active = new Worker(new URL(path, import.meta.url), { type: "module" });
    worker = active;
    active.onmessage = ({ data }) => {
        if (active !== worker) return;
        if (data === true) connect(command => active.postMessage(engine === "maia" ? { method: "uci", args: [command] } : command));
        else if (typeof data === "string") FcasUci.line(data);
        else if (data?.type === "error") report(data.message);
    };
    active.onerror = event => report(event.message || "Engine worker gagal.");
    active.onmessageerror = () => report("Pesan engine gagal dibaca.");
}

window.fcasEngine = {
    start(engine, native = false) {
        const generation = ++run;
        worker?.terminate();
        worker = null;
        controller?.dispose();
        controller = null;
        sendCommand = null;
        pending = [];
        if (engine !== "maia" && engine !== "fusion") {
            report("Engine tidak dikenal.");
            return;
        }
        if (native) startNative(engine, generation).catch(error => { if (run === generation) report(error); });
        else startBrowserWorker(engine);
    },
    send(command) {
        if (sendCommand) sendCommand(command);
        else pending.push(command);
    },
    stockfishLine(line) {
        stockfish?.onmessage?.({ data: line });
    },
    maiaReady(port, channels) {
        deliverMaia(port, { type: "status", status: "ready", tokenChannels: channels });
    },
    maiaResult(port, id, moves, values) {
        deliverMaia(port, { type: "inference-result", id, logitsMove: decode(moves), logitsValue: decode(values) });
    },
    maiaError(port, id, message) {
        deliverMaia(port, id < 0 ? { type: "error", message } : { type: "error", id, message });
    }
};
FcasUci.ready();
