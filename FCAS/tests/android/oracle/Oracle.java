package id.fcas.qa.oracle;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Runs only from the separately installed, same-signature instrumentation APK. */
public final class Oracle extends Instrumentation {
    private record Label(String text, String description, String app, Rect bounds) {}

    private final BlockingQueue<Intent> commands = new LinkedBlockingQueue<>();
    private final Map<String, Method> getters = new HashMap<>();
    private UiAutomation ui;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            commands.add(intent);
        }
    };

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Context target = getTargetContext();
        Bundle result = new Bundle();
        target.registerReceiver(receiver, new IntentFilter("id.fcas.qa.oracle.COMMAND"), Context.RECEIVER_EXPORTED);
        try {
            Object session = get(target.getApplicationContext(), "getSession");
            Object stateFlow = get(session, "getState");
            Object captureFlow = get(session, "getCapture");
            Object lastState = null;
            Object lastCapture = null;
            while (true) {
                Object state = get(stateFlow, "getValue");
                Object capture = get(captureFlow, "getValue");
                if (state != lastState || capture != lastCapture) {
                    send("state", snapshot(state, capture));
                    lastState = state;
                    lastCapture = capture;
                }
                Intent command = commands.poll(140, TimeUnit.MILLISECONDS);
                if (command == null) continue;
                String op = command.getStringExtra("op");
                if ("finish".equals(op)) break;
                handle(command, op);
            }
            finish(Activity.RESULT_OK, result);
        } catch (Exception failure) {
            Log.e("FcasQa", "Oracle failed", failure);
            result.putString("error", failure.toString());
            finish(Activity.RESULT_CANCELED, result);
        } finally {
            target.unregisterReceiver(receiver);
        }
    }

    private JSONObject snapshot(Object state, Object capture) throws Exception {
        Object search = get(state, "getSearch");
        Object score = get(search, "getPositionScore");
        Object position = get(state, "getBook");
        Object region = get(capture, "getLiveRegion");
        Object preview = get(capture, "getPreview");
        return new JSONObject()
                .put("deviceMs", SystemClock.elapsedRealtime())
                .put("gameId", value(get(capture, "getGameId")))
                .put("previewId", preview == null ? JSONObject.NULL : System.identityHashCode(preview))
                .put("fen", value(get(state, "getFen")))
                .put("blackBelow", Boolean.FALSE.equals(get(state, "getWhiteAtBottom")))
                .put("displayFlipped", value(get(state, "getBoardFlipped")))
                .put("review", value(get(state, "getReview")))
                .put("sourceReview", value(get(capture, "getReview")))
                .put("turnChoice", value(get(capture, "getTurnCandidate")))
                .put("status", value(get(state, "getStatus")))
                .put("error", value(get(state, "getError")))
                .put("captureStatus", value(get(capture, "getTracking")))
                .put("message", value(get(capture, "getMessage")))
                .put("following", value(get(capture, "getFollowing")))
                .put("active", value(get(capture, "getActive")))
                .put("stable", value(get(capture, "getStable")))
                .put("visible", value(get(capture, "getVisible")))
                .put("paused", value(get(capture, "getPaused")))
                .put("syncingHistory", value(get(capture, "getSyncingHistory")))
                .put("dark", value(get(capture, "getDarkCapture")))
                .put("moves", value(get(get(capture, "getRecord"), "getMoves")))
                .put("engine", value(get(get(state, "getSettings"), "getEngineChoice")))
                .put("searching", value(get(state, "getSearching")))
                .put("hasSearch", search != null)
                .put("bestMove", value(get(search, "getBestMove")))
                .put("searchDiagnostic", value(get(search, "getDiagnostic")))
                .put("analysisTimeMs", value(get(search, "getSearchMs")))
                .put("score", value(get(score, "getAmount")))
                .put("mateScore", value(get(score, "getMate")))
                .put("bookMessage", value(get(state, "getBookMessage")))
                .put("book", value(get(position, "getFileName")))
                .put("bookMove", value(firstMove(position)))
                .put("region", region == null ? JSONObject.NULL : new JSONArray(List.of(
                        get(region, "getLeft"), get(region, "getTop"), get(region, "getSize"))));
    }

    private Object firstMove(Object book) throws Exception {
        List<?> moves = (List<?>) get(book, "getMoves");
        return moves == null || moves.isEmpty() ? null : get(moves.get(0), "getUci");
    }

    private static Object value(Object value) {
        if (value == null) return JSONObject.NULL;
        if (value instanceof Enum<?> entry) return entry.name();
        if (value instanceof java.util.Collection<?> entries) return new JSONArray(entries);
        return value;
    }

    private Object get(Object target, String name) throws Exception {
        if (target == null) return null;
        Class<?> type = target.getClass();
        String key = type.getName() + "#" + name;
        Method method = getters.get(key);
        if (method == null) {
            for (Method candidate : type.getMethods()) {
                if (candidate.getParameterCount() != 0) continue;
                if (candidate.getName().equals(name) || candidate.getName().startsWith(name + "$")) {
                    method = candidate;
                    break;
                }
            }
            if (method == null) throw new NoSuchMethodException(key);
            method.setAccessible(true);
            getters.put(key, method);
        }
        return method.invoke(target);
    }

    private void handle(Intent command, String op) throws Exception {
        String request = command.getStringExtra("request");
        JSONObject reply = new JSONObject().put("request", request).put("op", op);
        try {
            if ("labels".equals(op)) {
                reportLabels(request, readLabels());
            } else if ("preview".equals(op)) {
                Context target = getTargetContext();
                Object session = get(target.getApplicationContext(), "getSession");
                Object capture = get(get(session, "getCapture"), "getValue");
                Bitmap image = (Bitmap) get(get(capture, "getPreview"), "getBitmap");
                reply.put("saved", image != null);
                if (image != null) {
                    try (var output = new FileOutputStream(new File(target.getCacheDir(), "fcas-qa-preview.png"))) {
                        if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                            throw new IllegalStateException("Could not write the preview");
                        }
                    }
                }
            } else if ("scroll".equals(op)) {
                ensureAutomation();
                String app = command.getStringExtra("app");
                boolean scrolled = false;
                for (AccessibilityWindowInfo window : ui.getWindows()) {
                    if (scroll(window.getRoot(), app)) {
                        scrolled = true;
                        break;
                    }
                }
                reply.put("scrolled", scrolled);
            } else if ("activate".equals(op)) {
                ensureAutomation();
                Pattern pattern = Pattern.compile(command.getStringExtra("match"), Pattern.CASE_INSENSITIVE);
                String app = command.getStringExtra("app");
                boolean clicked = false;
                for (AccessibilityWindowInfo window : ui.getWindows()) {
                    if (activate(window.getRoot(), app, pattern)) {
                        clicked = true;
                        break;
                    }
                }
                reply.put("clicked", clicked);
            } else if ("tap".equals(op)) {
                Pattern pattern = Pattern.compile(command.getStringExtra("match"), Pattern.CASE_INSENSITIVE);
                String app = command.getStringExtra("app");
                Label hit = readLabels().stream().filter(label ->
                        (app == null || app.equals(label.app())) &&
                        (pattern.matcher(label.text()).matches() || pattern.matcher(label.description()).matches()))
                        .findFirst().orElse(null);
                if (hit == null) reply.put("clicked", false);
                else {
                    tap(hit.bounds().centerX(), hit.bounds().centerY());
                    reply.put("clicked", true).put("bounds", hit.bounds().flattenToString());
                }
            }
        } catch (Exception error) {
            reply.put("error", error.toString());
        }
        send("reply", reply);
    }

    private static void reportLabels(String request, List<Label> labels) throws Exception {
        JSONArray page = new JSONArray();
        int bytes = 0;
        for (Label label : labels) {
            JSONObject item = new JSONObject().put("text", label.text()).put("desc", label.description())
                    .put("app", label.app()).put("bounds", label.bounds().flattenToString());
            int size = item.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;
            if (bytes + size > 3400 && page.length() != 0) {
                send("labels", new JSONObject().put("request", request).put("labels", page));
                page = new JSONArray();
                bytes = 0;
            }
            page.put(item);
            bytes += size;
        }
        if (page.length() != 0) send("labels", new JSONObject().put("request", request).put("labels", page));
    }

    private void ensureAutomation() {
        if (ui == null) {
            ui = getUiAutomation();
            AccessibilityServiceInfo info = ui.getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            ui.setServiceInfo(info);
        }
    }

    private List<Label> readLabels() {
        ensureAutomation();
        List<Label> labels = new ArrayList<>();
        for (AccessibilityWindowInfo window : ui.getWindows()) collect(window.getRoot(), labels);
        if (labels.isEmpty()) collect(ui.getRootInActiveWindow(), labels);
        return labels;
    }

    private static boolean scroll(AccessibilityNodeInfo item, String app) {
        if (item == null || !app.contentEquals(item.getPackageName())) return false;
        if (item.isVisibleToUser() && item.isScrollable() &&
                item.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true;
        for (int child = 0; child < item.getChildCount(); child++) {
            if (scroll(item.getChild(child), app)) return true;
        }
        return false;
    }

    private static void collect(AccessibilityNodeInfo item, List<Label> labels) {
        if (item == null || labels.size() >= 140) return;
        if (item.isVisibleToUser()) {
            String text = item.getText() == null ? "" : item.getText().toString();
            String description = item.getContentDescription() == null ? "" : item.getContentDescription().toString();
            Rect bounds = new Rect();
            item.getBoundsInScreen(bounds);
            if ((!text.isEmpty() || !description.isEmpty()) && !bounds.isEmpty()) {
                labels.add(new Label(text, description, String.valueOf(item.getPackageName()), bounds));
            }
        }
        for (int i = 0; i < item.getChildCount(); i++) collect(item.getChild(i), labels);
    }

    private static boolean activate(AccessibilityNodeInfo node, String app, Pattern pattern) {
        if (node == null) return false;
        if (node.isVisibleToUser() && app.equals(String.valueOf(node.getPackageName())) && node.getText() != null &&
                pattern.matcher(node.getText()).matches()) {
            for (AccessibilityNodeInfo candidate = node; candidate != null; candidate = candidate.getParent()) {
                if (candidate.isEnabled() && candidate.isClickable() &&
                        candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (activate(node.getChild(i), app, pattern)) return true;
        }
        return false;
    }

    private void tap(int x, int y) {
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            ui.injectInputEvent(event, true);
            event.recycle();
        }
    }

    private static void send(String kind, JSONObject data) {
        Log.i("FcasQa", "FCAS_QA|" + kind + "|" + data);
    }
}
