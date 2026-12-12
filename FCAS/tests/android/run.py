"""Test FCAS with actual Android screen sharing and an independent chess oracle."""

from argparse import ArgumentParser
from pathlib import Path
from queue import Empty, Queue
from random import Random
import json
import re
import shlex
import subprocess
import threading
import time
import uuid

import chess
import chess.engine
import chess.pgn


FIXTURE = "id.fcas.qa.board"
ORACLE = "id.fcas.qa.oracle"
OPENING = "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 d2d3 f8c5 e1g1 e8g8"
DEMO_FEN = "r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 2 3"


class Device:
    def __init__(self, options):
        self.options = options
        self.cmd = [str(options.adb), "-s", options.serial]
        self.log = self.instrumentation = None
        self.events = Queue()
        self.state = {}
        self.replies = {}
        self.label_pages = {}
        self.trace = []
        self.results = []
        self.outputs = []

    def adb(self, *command, timeout=45, binary=False):
        result = subprocess.run([*self.cmd, *map(str, command)], timeout=timeout,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=not binary)
        if result.returncode:
            raise RuntimeError(f"ADB {command[0]} failed: {result.stdout}")
        return result.stdout

    def shell(self, *command, timeout=45):
        return self.adb("shell", shlex.join(map(str, command)), timeout=timeout)

    def launch(self, target):
        return self.shell("am", "start", "-W", "-n", target, timeout=75)

    def broadcast(self, app, action, *extras):
        self.shell("am", "broadcast", "--receiver-registered-only", "-a", action, "-p", app, *extras)

    def start(self):
        if not self.options.serial.startswith("emulator-"):
            raise ValueError("Use a disposable Android emulator")
        if self.shell("getprop", "sys.boot_completed").strip() != "1":
            raise RuntimeError("Android has not finished booting")
        print("Android ABIs", self.shell("getprop", "ro.product.cpu.abilist").strip(), flush=True)
        apks = []
        if not self.options.reuse_companions:
            apks.append((self.options.companions / "fixture.apk", 90))
        if self.options.target_installed:
            if "package:" not in self.shell("pm", "path", self.options.package):
                raise RuntimeError(f"{self.options.package} is missing from the emulator")
        else:
            apks.append((self.options.apk, 360))
        if not self.options.reuse_companions:
            apks.append((self.options.companions / "oracle.apk", 90))
        for apk, timeout in apks:
            print(self.adb("install", "--no-streaming", "-r", str(apk), timeout=timeout).strip(), apk.name, flush=True)
        self.shell("am", "force-stop", self.options.package)
        self.shell("pm", "clear", self.options.package)
        self.shell("pm", "grant", self.options.package, "android.permission.POST_NOTIFICATIONS")
        self.shell("appops", "set", self.options.package, "SYSTEM_ALERT_WINDOW", "allow")
        self.shell("input", "keyevent", "KEYCODE_WAKEUP")
        self.shell("wm", "dismiss-keyguard")

        self.log = subprocess.Popen([*self.cmd, "logcat", "-T", "1", "-v", "brief",
                                     "-s", "FcasQa:I", "AndroidRuntime:E"],
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
        threading.Thread(target=self.read, daemon=True).start()
        target = (self.options.out / "instrumentation.log").open("w")
        self.outputs.append(target)
        self.instrumentation = subprocess.Popen([*self.cmd, "shell", "am", "instrument", "-w", "-r",
                                                 f"{ORACLE}/.Oracle"], stdout=target, stderr=subprocess.STDOUT)
        self.wait("instrumentation", lambda: "active" in self.state)

    def read(self):
        with (self.options.out / "device.log").open("w", buffering=1) as raw, \
                (self.options.out / "events.jsonl").open("w", buffering=1) as trace:
            for line in self.log.stdout:
                raw.write(line)
                if "FCAS_QA|" not in line:
                    continue
                kind, data = line.split("FCAS_QA|", 1)[1].split("|", 1)
                try:
                    event = json.loads(data)
                except json.JSONDecodeError:
                    continue
                event["hostMono"] = time.monotonic()
                trace.write(json.dumps({"kind": kind, **event}, ensure_ascii=False) + "\n")
                self.events.put((kind, event))

    def wait(self, label, predicate, *, timeout=None):
        until = time.monotonic() + (timeout or self.options.timeout)
        while time.monotonic() < until:
            if predicate():
                return
            try:
                kind, data = self.events.get(timeout=.2)
            except Empty:
                if self.instrumentation and self.instrumentation.poll() is not None:
                    raise RuntimeError("Oracle process exited. See instrumentation.log and device.log")
                continue
            if kind == "state":
                self.state = data
                self.trace.append(data)
            elif kind == "reply":
                self.replies[data["request"]] = data
            elif kind == "labels":
                self.label_pages.setdefault(data["request"], []).extend(data["labels"])
        raise TimeoutError(f"{label} timed out. Last state: {self.state}")

    def command(self, op, *extras):
        request = uuid.uuid4().hex
        self.broadcast(self.options.package, f"{ORACLE}.COMMAND", "--es", "op", op,
                       "--es", "request", request, *extras)
        self.wait(f"accessibility {op}", lambda: request in self.replies, timeout=45)
        reply = self.replies.pop(request)
        if op == "labels":
            reply["labels"] = self.label_pages.pop(request, [])
        if "error" in reply:
            raise AssertionError(reply["error"])
        return reply

    def labels(self):
        return self.command("labels")["labels"]

    def tap(self, pattern, *, app=None, optional=False, scroll=False):
        extras = ["--es", "match", pattern]
        if app:
            extras.extend(("--es", "app", app))
        for _ in range(1 if optional else 7):
            if self.command("tap", *extras).get("clicked"):
                time.sleep(.35)
                return True
            if not optional:
                if scroll:
                    self.command("scroll", "--es", "app", app or self.options.package)
                time.sleep(.8)
        if optional:
            return False
        raise AssertionError(f"Cannot tap {pattern!r}. Labels: {self.labels()}")

    def picture(self, name, *, timeout=45):
        screen = self.adb("exec-out", "screencap", "-p", timeout=timeout, binary=True)
        if not screen.startswith(b"\x89PNG\r\n\x1a\n"):
            raise RuntimeError("Android screencap did not return a PNG")
        (self.options.out / f"{name}.png").write_bytes(screen)

    def preview(self, name):
        if self.command("preview").get("saved"):
            capture = self.adb("exec-out", "run-as", self.options.package, "cat", "cache/fcas-qa-preview.png",
                               timeout=45, binary=True)
            if capture.startswith(b"\x89PNG\r\n\x1a\n"):
                (self.options.out / f"{name}.png").write_bytes(capture)

    def case(self, name, **facts):
        self.results.append({"case": name, **facts})
        print(f"PASS {name} {json.dumps(facts, ensure_ascii=False)}", flush=True)

    def finish(self):
        try:
            if self.instrumentation and self.instrumentation.poll() is None:
                self.broadcast(self.options.package, f"{ORACLE}.COMMAND", "--es", "op", "finish")
                self.instrumentation.wait(timeout=10)
        except (OSError, RuntimeError, subprocess.SubprocessError):
            if self.instrumentation:
                self.instrumentation.terminate()
        if self.log:
            self.log.terminate()
        for output in self.outputs:
            output.close()


def set_position(device, board, *, black=False, secure=False, animation=0):
    last = board.peek().uci()[:4] if board.move_stack else ""
    device.broadcast(FIXTURE, f"{FIXTURE}.POSITION", "--es", "placement", board.board_fen(),
                     "--es", "marks", last, "--ez", "black", str(black).lower(),
                     "--ez", "secure", str(secure).lower(), "--ei", "animation", animation)


def exact_position(device, board, *, black, label, engine=None, record=None):
    fen = board.fen(en_passant="fen")
    start = time.monotonic()

    def matches():
        view = device.state
        return (view.get("following") and view.get("stable") and view.get("fen") == fen
                and view.get("blackBelow") == black and not view.get("turnChoice")
                and not view.get("sourceReview") and not view.get("review"))

    device.wait(label, matches)
    if record is not None and device.state["moves"] != record:
        raise AssertionError(f"{label}: move record {device.state['moves']} != {record}")
    if engine:
        legal = {move.uci() for move in board.legal_moves}
        device.wait(f"{label}: {engine}", lambda: matches() and device.state.get("engine") == engine
                    and device.state.get("hasSearch") and not device.state.get("searching")
                    and ((device.state.get("bestMove") in legal) if legal else not device.state.get("bestMove"))
                    and not device.state.get("error"))
    return int((time.monotonic() - start) * 1000)


def open_capture(device):
    system = "com.android.systemui"
    device.tap("Bagikan layar", app=device.options.package)
    if device.tap(r"Entire screen|Share entire screen|Seluruh layar", app=system, optional=True):
        device.tap(r"A single app|Share one app|Share a single app|Satu aplikasi", app=system)
    device.tap(r"Start now|Start|Share|Continue|Mulai sekarang|Mulai|Bagikan", app=system)
    for _ in range(10):
        if device.tap(r".*FCAS QA Board.*", optional=True):
            device.wait("single-app MediaProjection", lambda: device.state.get("active"), timeout=40)
            return "single-app"
        if device.state.get("active"):
            device.launch(f"{FIXTURE}/.BoardActivity")
            return "entire-screen"
        time.sleep(.7)
    raise AssertionError(f"MediaProjection did not start. Labels: {device.labels()}")


def import_book(device):
    book = device.options.out / "qa-book.epd"
    start = chess.Board()
    start.push_uci("e2e4")
    book.write_text(f"{' '.join(start.fen().split()[:4])} bm e7e5;\n", encoding="utf-8")
    device.adb("push", book, "/sdcard/Download/qa-book.epd")
    device.tap("Impor buku", app=device.options.package)
    filename = r"qa-book\.epd(?:[ ,].*)?"
    if not any(re.fullmatch(filename, label["text"]) for label in device.labels()):
        device.tap(r"Show roots|Show navigation|Open navigation drawer|Tampilkan root", optional=True)
        device.tap(r"Downloads|Download|Unduhan", optional=True)
    device.tap(r"List view|Tampilan daftar", optional=True)
    picker = next((label["app"] for label in device.labels() if re.fullmatch(filename, label["text"])), None)
    clicked = picker and device.command("activate", "--es", "app", picker, "--es", "match", filename).get("clicked")
    if not clicked:
        device.tap(filename)
    try:
        device.wait("file picker returned to FCAS", lambda: device.state.get("book") == "qa-book.epd"
                    or device.state.get("bookMessage"), timeout=10)
    except TimeoutError:
        device.tap(r"Open|Buka|Select|Pilih", optional=True)
    device.wait("EPD imported", lambda: device.state.get("book") == "qa-book.epd" or device.state.get("bookMessage"))
    if device.state.get("book") != "qa-book.epd":
        raise AssertionError(device.state["bookMessage"])


def set_engine(device, label):
    device.tap(r".*Pilih engine\.", app=device.options.package)
    device.tap(f"Pilih {re.escape(label)}", app=device.options.package)


def verify_live_engines(device, board):
    failures = []
    legal = {move.uci() for move in board.legal_moves}
    for label, kind in (("Maia 3", "MAIA"), ("Fusion", "FUSION"), ("Stockfish 19", "STOCKFISH")):
        start = len(device.trace)
        try:
            set_engine(device, label)
            exact_position(device, board, black=True, label=f"live {label}", record=moves(board))
            device.wait(f"{label} completed new analysis", lambda: (
                device.state.get("engine") == kind and not device.state.get("searching")
                and (device.state.get("hasSearch") or device.state.get("error"))
                and any(frame.get("engine") == kind and frame.get("searching")
                        for frame in device.trace[start:])))
            if device.state.get("bestMove") not in legal or device.state.get("error"):
                raise AssertionError(device.state.get("error") or device.state.get("searchDiagnostic")
                                     or "No legal best move")
            device.case(f"{label} from MediaProjection", move=device.state["bestMove"],
                        elapsedMs=device.state["analysisTimeMs"])
        except (AssertionError, TimeoutError) as failure:
            failures.append(f"{label}: {failure}")
            print(f"FAIL {failures[-1]}", flush=True)
    return failures


def stop_capture(device):
    device.tap("Setelan floating panel", app=device.options.package)
    device.tap("Akhiri sesi|Akhiri tangkapan layar", app=device.options.package, scroll=True)
    device.wait("stop", lambda: not device.state.get("active"))
    device.case("stop capture and dismiss overlay")


def overlay_bounds(device, pattern):
    for item in device.labels():
        if item["app"] == device.options.package and re.fullmatch(pattern, item["desc"]):
            return tuple(map(int, item["bounds"].split()))
    raise AssertionError(f"Overlay control not found: {pattern}")


def moves(board):
    return [move.uci() for move in board.move_stack]


def test_demo_engines(device, args):
    device.start()
    device.launch(f"{args.package}/id.fcas.android.MainActivity")
    failures = []
    if not args.without_book:
        try:
            import_book(device)
            device.case("EPD imported through Android's file picker", name=device.state["book"])
        except (AssertionError, TimeoutError) as failure:
            failures.append(f"EPD import: {failure}")
            print(f"FAIL {failures[-1]}", flush=True)
            labels = device.labels()
            (args.out / "book-ui.json").write_text(json.dumps(labels, indent=2, ensure_ascii=False))
            if any(item["app"].endswith(".documentsui") for item in labels):
                device.shell("input", "keyevent", "KEYCODE_BACK")
            device.launch(f"{args.package}/id.fcas.android.MainActivity")
    first_search = len(device.trace)
    device.tap("Coba demo", app=args.package)
    legal = {move.uci() for move in chess.Board(DEMO_FEN).legal_moves}
    device.wait("bundled demo FEN", lambda: device.state.get("fen") == DEMO_FEN)
    for label, kind in (("Stockfish 19", "STOCKFISH"), ("Maia 3", "MAIA"), ("Fusion", "FUSION")):
        started = first_search
        if kind != "STOCKFISH":
            started = len(device.trace)
            device.tap(re.escape(label), app=args.package)
        try:
            device.wait(f"{label} demo result", lambda: (
                device.state.get("engine") == kind and not device.state.get("searching")
                and (device.state.get("hasSearch") or device.state.get("error")
                     and any(frame.get("engine") == kind and frame.get("searching")
                             for frame in device.trace[started:]))))
            if device.state.get("bestMove") not in legal or device.state.get("error"):
                raise AssertionError(device.state.get("error") or "No legal best move")
            device.case(f"{label} in the Android demo", fen=DEMO_FEN,
                        move=device.state["bestMove"], elapsedMs=device.state["analysisTimeMs"])
        except (AssertionError, TimeoutError) as failure:
            failures.append(f"{label}: {failure}")
            print(f"FAIL {failures[-1]}", flush=True)
    if failures:
        raise AssertionError("; ".join(failures))


def test_game(device, args):
    device.start()
    stockfish = None if args.vision_only else "STOCKFISH"
    device.launch(f"{FIXTURE}/.BoardActivity")
    first = chess.Board()
    first.push_uci("e2e4")
    set_position(device, first, black=True)
    device.launch(f"{args.package}/id.fcas.android.MainActivity")
    if not args.without_book:
        import_book(device)
    device.tap("Panel melayang", app=args.package)
    capture_mode = open_capture(device)
    if args.capture_probe:
        device.wait("MediaProjection preview arrived", lambda: device.state.get("previewId") is not None)
        device.preview("capture-preview-first")
        device.picture("screen-first")
        device.wait("confirmation of a settled vision result",
                    lambda: device.state.get("stable") or "belum terdeteksi" in (device.state.get("status") or ""))
        device.preview("capture-preview-settled")
        device.picture("screen-settled")
    exact_position(device, first, black=True, label="live attach after 1.e4", record=moves(first))
    device.case("correct FEN, orientation and history after 1.e4",
                fen=device.state["fen"], history=device.state["moves"], captureMode=capture_mode)
    set_position(device, first, black=True, secure=True)
    protected_screenshot = False
    try:
        device.wait("secure-window capture diagnostic", lambda: device.state.get("dark"))
        try:
            device.picture("protected-capture", timeout=15)
            protected_screenshot = True
        except (RuntimeError, subprocess.SubprocessError):
            pass
    finally:
        set_position(device, first, black=True)
    device.wait("capture is visible again", lambda: not device.state.get("dark"))
    exact_position(device, first, black=True, label="capture recovery", record=moves(first))
    device.case("FLAG_SECURE on an owned test window and automatic recovery",
                screenshot=protected_screenshot)
    if stockfish and not args.engine_capture:
        exact_position(device, first, black=True, label="opening analysis after recovery", engine=stockfish)
    if not args.without_book:
        device.wait("imported book matched canonical Black FEN", lambda: device.state.get("bookMove") == "e7e5")
    if stockfish and device.state.get("score") is not None:
        assert abs(device.state["score"]) < 125, f"Unreasonable opening evaluation: {device.state['score']}"
    device.tap(r"Ringkas panel", app=args.package)
    device.tap(r"Tampilkan papan", app=args.package)
    device.picture("opening-black")
    device.case("late Black attach and real overlay",
                fen=device.state["fen"], bookMove=device.state["bookMove"], captureMode=capture_mode,
                scoreCp=device.state["score"])
    if args.engine_capture:
        engine_failures = verify_live_engines(device, first)
        catchup = first.copy()
        catchup.push_uci("e7e5")
        catchup.push_uci("g1f3")
        set_position(device, catchup, black=True)
        exact_position(device, catchup, black=True, label="frame skipped after switching engines",
                       record=moves(catchup))
        device.case("skipped frame recovered after engine switches", history=device.state["moves"])
        stop_capture(device)
        if engine_failures:
            raise AssertionError("; ".join(engine_failures))
        return

    board_pattern = r"Papan hasil analisis.*"
    before = overlay_bounds(device, board_pattern)
    corner = overlay_bounds(device, r"Seret sudut kanan bawah.*")
    x, y = (corner[0] + corner[2]) // 2, (corner[1] + corner[3]) // 2
    device.shell("input", "swipe", x, y, x - 45, y + 28, 480)
    after = overlay_bounds(device, board_pattern)
    assert after[2] - after[0] < before[2] - before[0], f"Board did not resize: {before} to {after}"
    device.picture("resized-overlay")
    device.tap("Setelan floating panel", app=args.package)
    device.tap("Ukuran awal|Pulihkan ukuran panel", app=args.package)
    device.tap("Kembali ke papan|Tampilkan papan", app=args.package, optional=True)
    device.tap("Ringkas panel", app=args.package)
    device.tap("Tampilkan papan", app=args.package)
    device.case("corner adjusts overlay board width", beforePx=before[2]-before[0], afterPx=after[2]-after[0])

    device.tap("Jeda membaca papan", app=args.package)
    device.wait("pause", lambda: device.state.get("paused"))
    board = first.copy()
    board.push_uci("e7e5")
    set_position(device, board, black=True)
    time.sleep(1)
    assert device.state["fen"] == first.fen(en_passant="fen"), "Position changed while paused"
    device.tap("Lanjut membaca papan", app=args.package)
    exact_position(device, board, black=True, label="resume catches up", engine=stockfish, record=moves(board))
    device.case("pause and resume")

    delays = []
    turn_checks = len(device.trace)
    for text in OPENING.split()[2:]:
        board.push_uci(text)
        set_position(device, board, black=True, animation=100)
        delays.append(exact_position(device, board, black=True, label=f"ply {board.ply()} {text}",
                                    engine=stockfish, record=moves(board)))
    assert not any(frame.get("turnChoice") for frame in device.trace[turn_checks:]), "Turn prompt during castling"
    device.picture("castled-black")
    device.case("both kingside castles with animations", plies=board.ply(), fen=device.state["fen"])

    prefix = board.copy()
    prefix.pop()
    device.tap("Setelan floating panel", app=args.package)
    device.tap("Cocokkan riwayat|Sinkronkan dari posisi terdahulu.*", app=args.package, scroll=True)
    device.wait("history resync started", lambda: device.state.get("syncingHistory"))
    set_position(device, prefix, black=True)
    exact_position(device, prefix, black=True, label="rewind before Black castles",
                   engine=stockfish, record=moves(prefix))
    set_position(device, board, black=True)
    exact_position(device, board, black=True, label="forward to Black castle",
                   engine=stockfish, record=moves(board))
    device.tap("Setelan floating panel", app=args.package)
    previous_preview = device.state["previewId"]
    game_id = device.state["gameId"]
    device.tap("Baca ulang|Baca ulang papan dan lanjutkan riwayat", app=args.package, scroll=True)
    device.wait("reread produces a fresh MediaProjection preview",
                lambda: device.state.get("previewId") not in (None, previous_preview))
    exact_position(device, board, black=True, label="reread retains exact FEN and PGN",
                   engine=stockfish, record=moves(board))
    assert device.state["gameId"] == game_id, "Reread started a new game"
    device.case("rewind, forward and reread without duplicate moves")

    if stockfish:
        verify_live_engines(device, board)

    generator = Random(2091)
    turn_checks = len(device.trace)
    with chess.engine.SimpleEngine.popen_uci(str(args.stockfish)) as host:
        try:
            for _ in range(args.max_bot_plies):
                if board.is_game_over(claim_draw=True):
                    break
                legal = sorted(board.legal_moves, key=lambda move: move.uci())
                move = host.play(board, chess.engine.Limit(depth=10)).move if board.turn else generator.choice(legal)
                board.push(move)
                set_position(device, board, black=True, animation=80)
                delays.append(exact_position(device, board, black=True, label=f"bot ply {board.ply()} {move}",
                                            engine=stockfish, record=moves(board)))
        finally:
            game = chess.pgn.Game.from_board(board)
            game.headers["Event"] = "FCAS emulator QA"
            game.headers["White"] = "Stockfish 19 host"
            game.headers["Black"] = "Local seeded legal-move bot"
            (args.out / "bot-game.pgn").write_text(str(game) + "\n", encoding="utf-8")
    assert board.is_game_over(claim_draw=True), "Bot game did not finish within the ply limit"
    assert not any(frame.get("turnChoice") for frame in device.trace[turn_checks:]), "Turn prompt during bot game"
    device.case("complete local bot game", plies=board.ply(), result=board.result(claim_draw=True),
                maxWaitMs=max(delays))

    start = chess.Board()
    game_id = device.state["gameId"]
    set_position(device, start)
    device.tap("Setelan floating panel", app=args.package)
    device.tap("Partai baru|Mulai riwayat.*", app=args.package, scroll=True)
    device.wait("new game started", lambda: device.state.get("gameId") != game_id)
    exact_position(device, start, black=False, label="new game White orientation", engine=stockfish, record=[])
    start.push_uci("d2d4")
    start.push_uci("d7d5")
    set_position(device, start)
    exact_position(device, start, black=False, label="catch up when the first ply is absent",
                   engine=stockfish, record=moves(start))
    device.case("skipped frame, both plies recovered", fen=device.state["fen"])
    for text in "b1c3 b8c6 c1f4 c8f5 d1d2 d8d7 e1c1 e8c8".split():
        start.push_uci(text)
        set_position(device, start, animation=80)
        exact_position(device, start, black=False, label=f"White orientation ply {start.ply()}",
                       engine=stockfish, record=moves(start))
    device.case("new game resets history, White orientation and both queenside castles", fen=device.state["fen"])

    stop_capture(device)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--package", default="id.fcas.android.preview.next")
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--target-installed", action="store_true", help="Reuse the APK already installed on the disposable emulator")
    parser.add_argument("--reuse-companions", action="store_true", help="Reuse the installed fixture and observation APKs")
    parser.add_argument("--without-book", action="store_true", help="Run the capture cases independently of the EPD import case")
    parser.add_argument("--capture-probe", action="store_true", help="Record the actual projection preview and the scene on the QA emulator")
    parser.add_argument("--vision-only", action="store_true", help="Run board and overlay assertions independently of the app engine")
    parser.add_argument("--engine-demo", action="store_true", help="Test the three app engines on the bundled demo independently of capture")
    parser.add_argument("--engine-capture", action="store_true", help="Test switching engines on the live position after 1.e4")
    parser.add_argument("--companions", type=Path, required=True)
    parser.add_argument("--stockfish", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--timeout", type=int, default=60, help="Maximum seconds per UI or position assertion")
    parser.add_argument("--max-bot-plies", type=int, default=96)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Use a disposable Android emulator")
    args.out.mkdir(parents=True, exist_ok=True)
    device = Device(args)
    failure = None
    try:
        if args.engine_demo:
            test_demo_engines(device, args)
        else:
            test_game(device, args)
    except Exception as error:
        failure = str(error)
        if device.instrumentation and device.instrumentation.poll() is None:
            try:
                (args.out / "failure-ui.json").write_text(json.dumps(device.labels(), indent=2, ensure_ascii=False))
            except Exception:
                pass
            if args.capture_probe and device.state.get("previewId") is not None:
                try:
                    device.preview("failure-preview")
                except (AssertionError, TimeoutError, RuntimeError, subprocess.SubprocessError):
                    pass
        try:
            device.picture("failure")
        except (RuntimeError, subprocess.SubprocessError):
            pass
        raise
    finally:
        (args.out / "result.json").write_text(json.dumps({
            "passed": failure is None, "failure": failure, "bookScenarioEnabled": not args.without_book,
            "engineScenarioEnabled": not args.vision_only,
            "engineDemoOnly": args.engine_demo,
            "engineCaptureOnly": args.engine_capture,
            "cases": device.results, "last": device.state,
        }, indent=2, ensure_ascii=False) + "\n")
        device.finish()


if __name__ == "__main__":
    main()
