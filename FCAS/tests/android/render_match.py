"""Make a repeatable bot game and render its positions as separate screen images."""

from argparse import ArgumentParser
from contextlib import ExitStack
from pathlib import Path
from random import Random

import chess
import chess.engine
import chess.pgn
from PIL import Image, ImageDraw

from run import OPENING


def play(engine, opponent_elo):
    board = chess.Board()
    for move in OPENING.split():
        board.push_uci(move)
    bot = Random(2091)
    with ExitStack() as engines:
        host = engines.enter_context(chess.engine.SimpleEngine.popen_uci(str(engine.resolve())))
        opponent = None
        if opponent_elo:
            opponent = engines.enter_context(chess.engine.SimpleEngine.popen_uci(str(engine.resolve())))
            opponent.configure({"UCI_LimitStrength": True, "UCI_Elo": opponent_elo})
        for _ in range(200):
            if board.is_game_over(claim_draw=True):
                break
            if board.turn:
                move = host.play(board, chess.engine.Limit(depth=12 if opponent else 10)).move
            elif opponent:
                move = opponent.play(board, chess.engine.Limit(depth=6)).move
            else:
                move = bot.choice(sorted(board.legal_moves, key=lambda move: move.uci()))
            board.push(move)
    if not board.is_game_over(claim_draw=True):
        raise RuntimeError("Bot game did not finish")
    game = chess.pgn.Game.from_board(board)
    game.headers.update(Event="FCAS host pixel replay", White="Stockfish 19",
                        Black=f"Stockfish 19 (UCI Elo {opponent_elo})" if opponent_elo else "Local seeded bot")
    return game


def render(game, pieces, output, white_below):
    cell = 56 if white_below else 64
    left = (540 - cell * 8) // 2
    top = 270 if white_below else 160
    margin = round(cell * .06)
    sprites = {}
    for symbol in "PNBRQKpnbrqk":
        filename = ("w" if symbol.isupper() else "b") + symbol.upper() + ".png"
        with Image.open(pieces / filename) as image:
            sprites[symbol] = image.convert("RGBA").resize((cell - 2 * margin, cell - 2 * margin),
                                                          Image.Resampling.LANCZOS)
    output.mkdir(parents=True, exist_ok=True)
    board = game.board()
    with (output / "positions.tsv").open("w", encoding="utf-8") as log:
        for ply, move in enumerate(game.mainline_moves(), start=1):
            board.push(move)
            image = Image.new("RGB", (540, 1000), (32, 38, 32))
            canvas = ImageDraw.Draw(image)
            for row in range(8):
                for col in range(8):
                    square = chess.square(col, 7 - row) if white_below else chess.square(7 - col, row)
                    x, y = left + col * cell, top + row * cell
                    light = (row + col) % 2 == 0
                    if square in (move.from_square, move.to_square):
                        color = (246, 247, 146) if light else (187, 200, 91)
                    else:
                        color = (236, 235, 213) if light else (123, 148, 90)
                    canvas.rectangle((x, y, x + cell - 1, y + cell - 1), fill=color)
                    piece = board.piece_at(square)
                    if piece:
                        sprite = sprites[piece.symbol()]
                        image.paste(sprite, (x + margin, y + margin), sprite)
            name = f"{ply:03}.png"
            image.save(output / name)
            log.write(f"{name}\t{board.fen(en_passant='fen')}\t{move.uci()}\n")
    (output / "bot-game.pgn").write_text(str(game) + "\n", encoding="utf-8")


def main():
    parser = ArgumentParser(description=__doc__)
    game = parser.add_mutually_exclusive_group(required=True)
    game.add_argument("--pgn", type=Path)
    game.add_argument("--stockfish", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--white-below", action="store_true")
    parser.add_argument("--opponent-elo", type=int, help="Use a second Stockfish process with a UCI Elo limit")
    parser.add_argument("--pieces", type=Path, default=Path(__file__).resolve().parents[2] /
                        "app/src/main/assets/pieces/cburnett")
    args = parser.parse_args()
    if args.pgn:
        with args.pgn.open(encoding="utf-8") as source:
            match = chess.pgn.read_game(source)
        if not match or match.errors:
            raise ValueError("The PGN must contain a valid game")
    else:
        match = play(args.stockfish, args.opponent_elo)
    render(match, args.pieces, args.out, args.white_below)


if __name__ == "__main__":
    main()
