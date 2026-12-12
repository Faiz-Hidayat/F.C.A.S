from argparse import ArgumentParser
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from queue import Empty, SimpleQueue
from shlex import split
from subprocess import PIPE, Popen, TimeoutExpired
from threading import Thread
from time import monotonic

from playwright.sync_api import sync_playwright

parser = ArgumentParser()
parser.add_argument("chromium", type=Path)
parser.add_argument("--native-stockfish", type=Path)
parser.add_argument("--native-maia", help="Command that runs MaiaNativeHost with its model path")
parser.add_argument("--replay", type=Path, help="UCI positions emitted by LiveBoardSmoke (before, after, restricted move)")
args = parser.parse_args()
if bool(args.native_maia) != bool(args.native_stockfish):
    parser.error("Provide both native engine commands to test the Android host path.")

assets = Path(__file__).resolve().parents[1] / "app/src/main/assets/acas-engines"
if args.replay:
    before, position, restricted_move = args.replay.read_text().splitlines()
else:
    before = "position startpos"
    position = "position fen r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 2 3"
    restricted_move = "d2d4"


class Assets(SimpleHTTPRequestHandler):
    extensions_map = {**SimpleHTTPRequestHandler.extensions_map, ".js": "text/javascript", ".wasm": "application/wasm"}
    def log_message(self, *_):
        pass


class Pipe:
    def __init__(self, args):
        self.process = Popen(args, stdin=PIPE, stdout=PIPE, text=True)
        self.output = SimpleQueue()
        Thread(target=self.read, daemon=True).start()

    def read(self):
        for line in self.process.stdout:
            self.output.put(line.rstrip("\n"))

    def write(self, line):
        self.process.stdin.write(line + "\n")
        self.process.stdin.flush()

    def drain(self):
        lines = []
        while True:
            try:
                lines.append(self.output.get_nowait())
            except Empty:
                return lines

    def close(self):
        self.process.stdin.close()
        try:
            self.process.wait(timeout=3)
        except TimeoutExpired:
            self.process.kill()


def run(page, kind, server):
    native = args.native_maia is not None
    maia = Pipe(split(args.native_maia)) if native else None
    stockfish = Pipe([str(args.native_stockfish.resolve())]) if native and kind == "fusion" else None
    maia_ports = set()
    channels = None
    hold_maia = False
    release_maia_at = float("inf")
    stockfish_finishes = 0

    def wait(predicate, seconds=45):
        nonlocal channels, stockfish_finishes
        deadline = monotonic() + seconds
        while monotonic() < deadline:
            if stockfish:
                lines = stockfish.drain()
                if lines:
                    stockfish_finishes += sum(line.startswith("bestmove ") for line in lines)
                    page.evaluate("ls => ls.forEach(s => fcasEngine.stockfishLine(s))", lines)
            if maia and (not hold_maia or monotonic() >= release_maia_at):
                for line in maia.drain():
                    fields = line.split("\t")
                    if fields[0] == "ready":
                        channels = int(fields[1])
                    else:
                        _, port, job, moves, values = fields
                        page.evaluate("a => fcasEngine.maiaResult(...a)", [int(port), int(job), moves, values])
                if channels is not None:
                    while maia_ports:
                        page.evaluate("a => fcasEngine.maiaReady(...a)", [maia_ports.pop(), channels])
            errors = page.evaluate("Errors")
            assert not errors, errors
            if page.evaluate(predicate):
                return page.evaluate("lines")
            page.wait_for_timeout(20)
        raise TimeoutError(page.evaluate("lines"))

    try:
        if stockfish:
            page.expose_function("nativeCommand", stockfish.write)
        if maia:
            page.expose_function("nativeMaiaStart", lambda port: maia_ports.add(port))
            def maia_request(port, job, batch, tokens, self_elo, opponent_elo):
                maia.write(f"{port}\t{job}\t{batch}\t{tokens}\t{self_elo}\t{opponent_elo}")

            page.expose_function("nativeMaiaRun", maia_request)
        if native:
            page.add_init_script("window.Worker = function() { throw Error('Web Worker unavailable'); };")
        page.add_init_script("""window.lines = []; window.Errors = []; window.inferences = 0;
            window.FcasUci = {
                ready: () => lines.push('host ready'), line: s => lines.push(s), error: s => Errors.push(s),
                stockfish: x => nativeCommand(x), maiaStart: x => nativeMaiaStart(x),
                maiaInfer: (...a) => { window.inferences++; nativeMaiaRun(...a); }
            };""")
        page.goto(f"http://127.0.0.1:{server.server_port}/")
        wait("lines.includes('host ready')")
        page.evaluate("([kind,native]) => {fcasEngine.start(kind,native); fcasEngine.send('uci');}", [kind, native])
        wait("lines.includes('uciok')")
        page.evaluate("""() => {
            fcasEngine.send('setoption name MultiPV value 3');
            fcasEngine.send('setoption name UCI_Elo value 1800');
            fcasEngine.send('isready');
        }""")
        wait("lines.includes('readyok')")
        if native:
            hold_maia = True
            page.evaluate("command => {fcasEngine.send(command); fcasEngine.send('go movetime 3500');}", before)
            wait("inferences > 0")
            page.evaluate("fcasEngine.send('stop')")
            stopped = wait("lines.includes('bestmove (none)')", seconds=2)
            assert sum(line.startswith("bestmove ") for line in stopped) == 1, stopped
            hold_maia = False
        offset = page.evaluate("lines.length")
        page.evaluate("command => {fcasEngine.send(command); fcasEngine.send('go movetime 650');}", position)
        lines = wait(f"lines.slice({offset}).some(s => s.startsWith('bestmove '))")
        best = [line for line in lines[offset:] if line.startswith("bestmove ")]
        assert best and "(none)" not in best[0], lines
        assert any(" prob " in line and " pv " in line for line in lines[offset:]), lines
        if kind == "fusion":
            assert any("rootcp" in line for line in lines), lines
            if native:
                assert any("Stockfish 19 Native" in line for line in lines), lines
                assert any("Maia 3 inference backend: native" in line for line in lines), lines
        last = len(lines)
        page.evaluate("""([position, move]) => {
            fcasEngine.send(position);
            fcasEngine.send('go movetime 650 searchmoves ' + move);
        }""", [position, restricted_move])
        restricted = wait(f"lines.slice({last}).some(s => s.startsWith('bestmove '))")
        assert sum(line.startswith("bestmove ") for line in restricted[last:]) == 1, restricted
        assert any(line.startswith(f"bestmove {restricted_move}") for line in restricted[last:]), restricted
        print(kind, "native stop ok" if native else "browser", best[0], f"searchmoves {restricted_move} passed", flush=True)
        if native and kind == "fusion":
            last = page.evaluate("lines.length")
            started = monotonic()
            hold_maia = True
            release_maia_at = started + .45
            page.evaluate("""() => {
                fcasEngine.send('position startpos moves a2a3');
                fcasEngine.send('go movetime 250');
            }""")
            delayed = wait(f"lines.slice({last}).some(s => s.startsWith('bestmove '))", seconds=3)[last:]
            assert sum(line.startswith("bestmove ") for line in delayed) == 1, delayed
            assert all(line != "bestmove (none)" for line in delayed), delayed
            assert any(" prob " in line and " rootcp " in line for line in delayed), delayed
            print("Fusion 250ms Stockfish + Maia delayed 450ms:", delayed[-1], flush=True)

            last = page.evaluate("lines.length")
            previous_finishes = stockfish_finishes
            release_maia_at = float("inf")
            page.evaluate("""() => {
                fcasEngine.send('position startpos moves h2h3');
                fcasEngine.send('go movetime 250');
            }""")
            deadline = monotonic() + 2
            while stockfish_finishes == previous_finishes:
                assert monotonic() < deadline
                lines = stockfish.drain()
                stockfish_finishes += sum(line.startswith("bestmove ") for line in lines)
                page.evaluate("ls => ls.forEach(s => fcasEngine.stockfishLine(s))", lines)
                page.wait_for_timeout(10)
            page.evaluate("fcasEngine.send('stop')")
            stopped = wait(f"lines.slice({last}).includes('bestmove (none)')", seconds=2)[last:]
            assert not any("Maia wait limit reached" in line for line in stopped), stopped
            hold_maia = False

            last = page.evaluate("lines.length")
            hold_maia = True
            page.evaluate("""() => {
                fcasEngine.send('position startpos moves b2b3');
                fcasEngine.send('go movetime 250');
            }""")
            expired = wait(f"lines.slice({last}).includes('bestmove (none)')", seconds=3)[last:]
            assert any("Maia wait limit reached" in line for line in expired), expired
            hold_maia = False

            last = page.evaluate("lines.length")
            page.evaluate("""() => {
                fcasEngine.send('position startpos moves g2g3');
                fcasEngine.send('go movetime 650');
            }""")
            latest = wait(f"lines.slice({last}).some(s => s.startsWith('bestmove '))")[last:]
            assert sum(line.startswith("bestmove ") for line in latest) == 1 and latest[-1] != "bestmove (none)", latest
            print("Fusion grace: cancellation, deadline, and subsequent result in the same session passed.", flush=True)
    finally:
        page.close()
        if stockfish:
            stockfish.close()
        if maia:
            maia.close()


with ThreadingHTTPServer(("127.0.0.1", 0), partial(Assets, directory=str(assets))) as server:
    Thread(target=server.serve_forever, daemon=True).start()
    with sync_playwright() as playback:
        browser = playback.chromium.launch(executable_path=str(args.chromium.resolve()), args=["--no-sandbox", "--disable-gpu"])
        for kind in ("maia", "fusion"):
            run(browser.new_page(), kind, server)
        browser.close()
    server.shutdown()
