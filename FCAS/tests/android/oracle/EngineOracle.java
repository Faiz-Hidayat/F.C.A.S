package id.fcas.qa.oracle;

import android.app.Activity;
import android.app.Instrumentation;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.json.JSONObject;

/** Exercises the APK's production engine and book components on a disposable Android device. */
public final class EngineOracle extends Instrumentation {
    private static final String AFTER_E4 = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1";
    private static final String CASTLED = "r1bq1rk1/pppp1ppp/2n2n2/2b1p3/2B1P3/3P1N2/PPP2PPP/RNBQ1RK1 w - - 3 6";

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        boolean passed = true;
        for (String name : List.of("BOOK", "STOCKFISH", "MAIA", "FUSION")) {
            try {
                if ("BOOK".equals(name)) verifyBook();
                else verifyEngine(name);
            } catch (Throwable failure) {
                passed = false;
                Throwable cause = failure instanceof InvocationTargetException && failure.getCause() != null
                        ? failure.getCause() : failure;
                report(name, "failure", cause.toString(), null);
            }
        }
        Bundle result = new Bundle();
        result.putString("engine_component_suite", passed ? "PASS" : "FAIL");
        finish(passed ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    private Class<?> appClass(String name) throws ClassNotFoundException {
        return Class.forName(name, true, getTargetContext().getClassLoader());
    }

    private void verifyBook() throws Exception {
        Class<?> choice = appClass("id.fcas.android.EngineChoice");
        Object fusion = namedChoice(choice, "FUSION");
        Class<?> type = appClass("id.fcas.android.OpeningBooks");
        var constructor = type.getConstructor(android.content.Context.class);
        Object books = constructor.newInstance(getTargetContext());
        File book = File.createTempFile("qa-book-", ".epd", getTargetContext().getCacheDir());
        try {
            String line = AFTER_E4.substring(0, AFTER_E4.lastIndexOf(" 0 1")) + " bm e7e5;\n";
            Files.write(book.toPath(), line.getBytes(StandardCharsets.UTF_8));
            type.getMethod("import", Uri.class, choice).invoke(books, Uri.fromFile(book), fusion);
            Object reopened = constructor.newInstance(getTargetContext());
            Object position = type.getMethod("lookup", String.class, choice, int.class)
                    .invoke(reopened, AFTER_E4, fusion, 3);
            List<?> moves = (List<?>) position.getClass().getMethod("getMoves").invoke(position);
            if (moves.size() != 1 ||
                    !"e7e5".equals(moves.get(0).getClass().getMethod("getUci").invoke(moves.get(0)))) {
                throw new AssertionError("Imported file did not return e7e5 on the exact Black FEN");
            }
            report("BOOK", "import and reopen from local file", "e7e5", null);
        } finally {
            type.getMethod("remove", choice).invoke(books, fusion);
            Files.deleteIfExists(book.toPath());
        }
    }

    private static Object namedChoice(Class<?> choice, String name) {
        for (Object member : choice.getEnumConstants()) {
            if (((Enum<?>) member).name().equals(name)) return member;
        }
        throw new IllegalArgumentException(name);
    }

    private void verifyEngine(String name) throws Exception {
        Class<?> record = appClass("id.fcas.core.ChessGame$Record");
        Class<?> function = appClass("kotlin.jvm.functions.Function0");
        Object superseded = Proxy.newProxyInstance(function.getClassLoader(), new Class<?>[]{function},
                (proxy, method, args) -> false);
        Class<?> stockOptionsType = appClass("id.fcas.core.StockfishEngine$Options");
        // The component test uses a five-second search budget on software emulation.
        Object stockOptions = stockOptionsType.getConstructor(int.class, int.class, int.class,
                int.class, Integer.class, int.class, Integer.class).newInstance(5000, 1, 1, 16, null, 20, null);
        AutoCloseable engine;
        Object options;
        if ("STOCKFISH".equals(name)) {
            Class<?> type = appClass("id.fcas.core.StockfishEngine");
            File executable = new File(getTargetContext().getApplicationInfo().nativeLibraryDir, "libfcas_stockfish.so");
            engine = (AutoCloseable) type.getConstructor(File.class).newInstance(executable);
            options = stockOptions;
        } else {
            Class<?> type = appClass("id.fcas.android.AcasEngine");
            Class<?> choice = appClass("id.fcas.android.EngineChoice");
            Class<?> settingsType = appClass("id.fcas.android.AnalysisSettings");
            Object settings = settingsType.getConstructor().newInstance();
            Object defaults = settingsType.getMethod("neural").invoke(settings);
            Object style = defaults.getClass().getMethod("getPersonality").invoke(defaults);
            Object weight = defaults.getClass().getMethod("getStockfishWeight").invoke(defaults);
            options = defaults.getClass().getConstructor(stockOptionsType, int.class, int.class,
                    String.class, int.class, boolean.class).newInstance(stockOptions, 1500, 1500, style, weight, false);
            engine = (AutoCloseable) type.getConstructor(android.content.Context.class, choice)
                    .newInstance(getTargetContext(), namedChoice(choice, name));
        }
        try (engine) {
            var analyze = engine.getClass().getMethod("analyze", String.class, options.getClass(), record, List.class, function);
            long began = SystemClock.elapsedRealtime();
            Object opening = analyze.invoke(engine, AFTER_E4, options, null, List.of("e7e5"), superseded);
            String best = (String) opening.getClass().getMethod("getBestMove").invoke(opening);
            if (!"e7e5".equals(best)) {
                Object diagnostic = opening.getClass().getMethod("getDiagnostic").invoke(opening);
                throw new AssertionError("Expected e7e5, got " + best + " (" + diagnostic + ")");
            }
            report(name, "Black after e4", best, SystemClock.elapsedRealtime() - began);

            began = SystemClock.elapsedRealtime();
            Object midgame = analyze.invoke(engine, CASTLED, options, null, List.of(), superseded);
            String castledBest = (String) midgame.getClass().getMethod("getBestMove").invoke(midgame);
            Class<?> boardType = appClass("com.github.bhlangonijr.chesslib.Board");
            Object board = boardType.getConstructor().newInstance();
            boardType.getMethod("loadFromFen", String.class).invoke(board, CASTLED);
            List<?> legal = (List<?>) boardType.getMethod("legalMoves").invoke(board);
            if (legal.stream().noneMatch(move -> move.toString().equals(castledBest))) {
                Object diagnostic = midgame.getClass().getMethod("getDiagnostic").invoke(midgame);
                throw new AssertionError("No legal move after both castles: " + castledBest + " (" + diagnostic + ")");
            }
            report(name, "after both castles", castledBest, SystemClock.elapsedRealtime() - began);
        }
    }

    private void report(String engine, String test, String result, Long elapsedMs) {
        try {
            var event = new JSONObject().put("engine", engine).put("case", test).put("result", result)
                    .put("elapsedMs", elapsedMs);
            Bundle output = new Bundle();
            output.putString("engine_component", event.toString());
            sendStatus(0, output);
        } catch (org.json.JSONException error) {
            throw new AssertionError(error);
        }
    }
}
