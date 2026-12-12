package id.fcas.qa.board;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

public final class BoardActivity extends Activity {
    private static final String START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR";
    private Board board;
    private final BroadcastReceiver commands = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            update(intent);
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        board = new Board();
        setContentView(board);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        registerReceiver(commands, new IntentFilter("id.fcas.qa.board.POSITION"), Context.RECEIVER_EXPORTED);
        update(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        update(intent);
    }

    @Override protected void onDestroy() {
        unregisterReceiver(commands);
        super.onDestroy();
    }

    private void update(Intent intent) {
        if (intent.getBooleanExtra("secure", false)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        String placement = intent.getStringExtra("placement");
        board.show(placement == null ? START : placement, intent.getStringExtra("marks"),
                intent.getBooleanExtra("black", false), intent.getIntExtra("animation", 0));
    }

    private static String decode(String placement) {
        StringBuilder pieces = new StringBuilder(64);
        String[] ranks = placement.split("/", -1);
        if (ranks.length != 8) throw new IllegalArgumentException("Expected eight ranks");
        for (String rank : ranks) {
            int start = pieces.length();
            for (char symbol : rank.toCharArray()) {
                if (symbol >= '1' && symbol <= '8') pieces.append(".".repeat(symbol - '0'));
                else if ("PNBRQKpnbrqk".indexOf(symbol) >= 0) pieces.append(symbol);
                else throw new IllegalArgumentException("Invalid piece");
            }
            if (pieces.length() - start != 8) throw new IllegalArgumentException("Expected eight files");
        }
        return pieces.toString();
    }

    private final class Board extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF pieceArea = new RectF();
        private final Map<Character, Bitmap> art = new HashMap<>();
        private String pieces = decode(START);
        private String marks = "";
        private boolean black;
        private int revision;

        Board() {
            super(BoardActivity.this);
            setContentDescription("FCAS QA board source");
            for (char symbol : "PNBRQKpnbrqk".toCharArray()) {
                String name = (Character.isUpperCase(symbol) ? "w" : "b") + Character.toUpperCase(symbol);
                try (var image = getAssets().open(name + ".png")) {
                    art.put(symbol, BitmapFactory.decodeStream(image));
                } catch (IOException error) {
                    throw new IllegalStateException(error);
                }
            }
        }

        void show(String placement, String marked, boolean black, int delay) {
            String next = decode(placement);
            int frame = ++revision;
            this.black = black;
            String highlights = marked == null ? "" : marked;
            if (delay > 0 && highlights.length() >= 2) {
                int from = (8 - (highlights.charAt(1) - '0')) * 8 + highlights.charAt(0) - 'a';
                if (from >= 0 && from < 64) {
                    pieces = pieces.substring(0, from) + "." + pieces.substring(from + 1);
                    invalidate();
                }
                postDelayed(() -> {
                    if (frame == revision) applyPosition(next, highlights);
                }, delay);
            } else applyPosition(next, highlights);
        }

        private void applyPosition(String next, String highlights) {
            pieces = next;
            marks = highlights;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawColor(0xff202620);
            paint.setColor(0xffdce6d7);
            paint.setTextSize(23 * getResources().getDisplayMetrics().scaledDensity);
            canvas.drawText("FCAS QA Board", 18, 45 * getResources().getDisplayMetrics().density, paint);

            int side = Math.min(getWidth() - 24, getHeight() * 3 / 5) / 8 * 8;
            float left = (getWidth() - side) / 2f;
            float top = getHeight() * .16f;
            float cell = side / 8f;
            for (int view = 0; view < 64; view++) {
                int row = view / 8;
                int file = view % 8;
                int square = black ? 63 - view : view;
                String name = "" + (char) ('a' + square % 8) + (8 - square / 8);
                boolean light = (row + file) % 2 == 0;
                boolean highlighted = marks.contains(name);
                int bright = highlighted ? 0xfff6f792 : 0xffecebd5;
                int dark = highlighted ? 0xffbbc85b : 0xff7b945a;
                float x = left + file * cell;
                float y = top + row * cell;
                paint.setColor(light ? bright : dark);
                canvas.drawRect(x, y, x + cell, y + cell, paint);
                Bitmap piece = art.get(pieces.charAt(square));
                if (piece != null) {
                    pieceArea.set(x + cell * .06f, y + cell * .06f, x + cell * .94f, y + cell * .94f);
                    canvas.drawBitmap(piece, null, pieceArea, paint);
                }
            }
        }
    }
}
