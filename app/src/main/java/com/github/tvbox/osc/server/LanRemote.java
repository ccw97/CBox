package com.github.tvbox.osc.server;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.Window;
import android.view.View;
import android.widget.EditText;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Enumeration;

import com.github.tvbox.osc.util.LocalIPAddress;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.receiver.PushReceiver;

/** One explicitly opened LAN session. Session and window state live on the UI thread. */
public final class LanRemote {
    private static final long PAIR_MS = 120_000;
    private static final long IDLE_MS = 600_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final LanRemote INSTANCE = new LanRemote();
    public static LanRemote get() { return INSTANCE; }

    interface PairingView {
        void waiting(String code);
        void expired();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final RemoteWindow input = new RemoteWindow(main);
    private final Runnable expiry = this::checkExpiry;
    private LanRemoteServer server;
    private PairingView pairing;
    private Window pairingWindow;
    private Window draftWindow;
    private EditText editor;
    private EditText inputField;
    private String inputSnapshot = "";
    private long inputVersion;
    private String draftSnapshot = "";
    private String draftReceipt = "";
    private long draftVersion;
    private String ticket;
    private String proof;
    private String comparison;
    private String token;
    private long deadline;
    private long lastSequence;
    private long lastMove;
    private boolean approved;
    private boolean rejected;

    private LanRemote() {}

    String start(Activity activity, Window window, PairingView view) throws IOException {
        stop();
        String address = lanAddress(activity);
        server = new LanRemoteServer(address, activity.getAssets(), this);
        try {
            server.start(2000, true);
        } catch (IOException error) {
            stop();
            throw error;
        }
        pairing = view;
        pairingWindow = window;
        ticket = random();
        rejected = approved = false;
        arm(PAIR_MS);
        return server.origin() + "/#" + ticket;
    }

    boolean approve(PairingView view) {
        if (pairing != view || proof == null || expired()
                || !pairingWindow.getDecorView().hasWindowFocus()) return false;
        approved = true;
        pairing = null;
        pairingWindow = null;
        ticket = null;
        token = random();
        arm(IDLE_MS);
        return true;
    }

    void closePairing(PairingView view) {
        if (pairing != view) return;
        pairing = null;
        pairingWindow = null;
        ticket = null;
        if (proof == null) {
            stop();
        } else {
            rejected = true;
            arm(3500);
        }
    }

    public boolean isActive() {
        return approved && !expired();
    }

    public void stop() {
        main.removeCallbacks(expiry);
        input.releaseInput();
        inputField = null;
        inputSnapshot = "";
        inputVersion++;
        token = ticket = proof = comparison = null;
        approved = rejected = false;
        lastSequence = lastMove = 0;
        draftReceipt = "";
        PairingView oldPairing = pairing;
        pairing = null;
        pairingWindow = null;
        if (server != null) {
            LanRemoteServer closing = server;
            server = null;
            new Thread(closing::stop, "CBox LAN remote shutdown").start();
        }
        if (oldPairing != null) oldPairing.expired();
    }

    public void focus(Window window, boolean focused) {
        if (window == pairingWindow) return;
        input.focus(window, focused);
        updateInputField(input.active());
    }

    public void registerDraft(Window window, EditText field) {
        draftWindow = window;
        editor = field;
        draftVersion++;
        draftSnapshot = field.getText().toString();
        draftReceipt = "";
    }

    public void closeDraft(Window window, boolean saved) {
        if (window != draftWindow) return;
        if ("received".equals(draftReceipt)) draftReceipt = saved ? "saved" : "discarded";
        draftWindow = null;
        editor = null;
        draftSnapshot = "";
        draftVersion++;
    }

    JSONObject process(LanRemoteServer source, String path, String auth, JSONObject body) throws JSONException {
        if (source != server || expired()) return result("expired");
        if ("/remote/pair".equals(path)) {
            if (!matches(ticket, body.optString("ticket")) || rejected) return result("unauthorized");
            String requestedProof = body.optString("proof");
            if (!requestedProof.matches("[0-9a-f]{32}")) return result("invalid");
            if (proof != null && !matches(proof, requestedProof)) return result("busy");
            if (proof == null) {
                proof = requestedProof;
                comparison = String.format(java.util.Locale.US, "%06d", RANDOM.nextInt(1_000_000));
                pairing.waiting(comparison);
            }
            return result("pending").put("code", comparison);
        }
        if ("/remote/approval".equals(path)) {
            if (!matches(proof, auth)) return result("unauthorized");
            if (rejected) return result("rejected");
            if (!approved) return result("pending").put("code", comparison);
            return result("connected").put("token", token);
        }
        if (!matches(token, auth)) return result("unauthorized");
        proof = null;
        if ("/remote/state".equals(path)) return state();
        if ("/remote/disconnect".equals(path)) {
            token = null;
            input.releaseInput();
            main.postDelayed(() -> { if (server == source) stop(); }, 250);
            return result("disconnected");
        }
        Window target = input.active();
        if (target == null || body.optLong("target", -1) != input.generation()) return result("target_changed");
        long sequence = body.optLong("seq", -1);
        if (sequence <= lastSequence) return result("stale");
        lastSequence = sequence;
        String outcome;
        switch (path) {
            case "/remote/draft":
                if (editor == null || target != draftWindow) return result("target_changed");
                checkDraft();
                if (body.optLong("version", -1) != draftVersion) return result("draft_changed");
                String draft = body.optString("text");
                if (draft.trim().isEmpty() || draft.length() > 12000 || draft.split("\\r?\\n", -1).length > 100) {
                    return result("invalid");
                }
                String[] lines = draft.split("\\r?\\n", -1);
                for (int i = 0; i < lines.length; i++) {
                    String line = lines[i].trim();
                    String directory = com.github.tvbox.osc.finder.SeedImportLogic.directoryAddress(line);
                    if (!line.isEmpty() && okhttp3.HttpUrl.parse(directory == null ? line : directory) == null) {
                        return result("bad_url").put("line", i + 1);
                    }
                }
                editor.setText(draft);
                checkDraft();
                draftReceipt = "received";
                outcome = "received";
                break;
            case "/remote/key":
                String key = body.optString("key");
                if ("ok".equals(key) || "up".equals(key) || "down".equals(key)
                        || "left".equals(key) || "right".equals(key)) input.prepareKeyFocus();
                outcome = input.key(body) ? "ok" : ("media".equals(key) ? "no_player" : "invalid");
                break;
            case "/remote/pointer":
                String action = body.optString("action");
                long now = SystemClock.elapsedRealtime();
                if ("move".equals(action) || "scroll".equals(action)) {
                    if (now - lastMove < 12) return result("rate");
                    lastMove = now;
                }
                outcome = input.pointer(body) ? "ok" : "invalid";
                break;
            case "/remote/text":
                updateInputField(target);
                if (inputField == null || body.optLong("version", -1) != inputVersion) {
                    return result("input_changed");
                }
                if (!(body.opt("text") instanceof String)) return result("invalid");
                String text = body.getString("text");
                if (text.length() > 12000) return result("invalid");
                EditText field = inputField;
                if (field.getMaxLines() == 1 && (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0)) {
                    return result("single_line");
                }
                field.setText(text);
                field.setSelection(field.length());
                outcome = "text_received";
                break;
            case "/remote/push":
                String url = body.optString("url").trim();
                if (url.isEmpty() || url.length() > 4096 || url.indexOf('\n') >= 0 || url.indexOf('\r') >= 0) {
                    return result("invalid_push");
                }
                if (ApiConfig.get().getSource("push_agent") == null) return result("push_unavailable");
                PushReceiver.send(target.getContext(), url);
                outcome = "pushed";
                break;
            default: return result("invalid");
        }
        arm(IDLE_MS);
        return result(outcome);
    }

    private JSONObject state() throws JSONException {
        Window target = input.active();
        checkDraft();
        updateInputField(target);
        return result("connected")
                .put("target", target == null ? -1 : input.generation())
                .put("editor", target != null && target == draftWindow && editor != null)
                .put("version", draftVersion)
                .put("field", inputField != null)
                .put("inputVersion", inputVersion)
                .put("receipt", draftReceipt);
    }

    private void updateInputField(Window target) {
        View focus = target == null || target == draftWindow ? null : target.getCurrentFocus();
        EditText candidate = focus instanceof EditText ? (EditText) focus : null;
        if (candidate != null && (!candidate.isShown() || !candidate.isEnabled()
                || candidate.getKeyListener() == null || passwordField(candidate))) candidate = null;
        String value = candidate == null ? "" : candidate.getText().toString();
        if (inputField != candidate || !inputSnapshot.equals(value)) {
            inputField = candidate;
            inputSnapshot = value;
            inputVersion++;
        }
    }

    private static boolean passwordField(EditText field) {
        if (field.getTransformationMethod() instanceof PasswordTransformationMethod) return true;
        int type = field.getInputType();
        int variation = type & InputType.TYPE_MASK_VARIATION;
        int kind = type & InputType.TYPE_MASK_CLASS;
        return kind == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                || kind == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD);
    }

    private void checkDraft() {
        if (editor == null) return;
        String current = editor.getText().toString();
        if (!current.equals(draftSnapshot)) {
            draftSnapshot = current;
            draftVersion++;
            if ("received".equals(draftReceipt)) draftReceipt = "edited";
        }
    }

    private void arm(long length) {
        deadline = SystemClock.elapsedRealtime() + length;
        main.removeCallbacks(expiry);
        main.postDelayed(expiry, Math.min(length, 2500));
    }

    private boolean expired() {
        return SystemClock.elapsedRealtime() >= deadline;
    }

    private void checkExpiry() {
        if (server == null) return;
        try {
            NetworkInterface network = NetworkInterface.getByInetAddress(InetAddress.getByName(server.address));
            if (expired() || network == null || !network.isUp()) stop();
            else main.postDelayed(expiry, Math.min(2500, Math.max(1, deadline - SystemClock.elapsedRealtime())));
        } catch (IOException error) {
            stop();
        }
    }

    static JSONObject result(String status) throws JSONException {
        return new JSONObject().put("status", status);
    }

    private static boolean matches(String expected, String supplied) {
        return expected != null && supplied != null && MessageDigest.isEqual(
                expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                supplied.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    private static String random() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        StringBuilder value = new StringBuilder(32);
        for (byte b : bytes) {
            value.append(Character.forDigit((b >> 4) & 15, 16));
            value.append(Character.forDigit(b & 15, 16));
        }
        return value.toString();
    }

    private static String lanAddress(Activity activity) throws IOException {
        String address = LocalIPAddress.getIP(activity);
        if (LocalIPAddress.isIPv4Address(address)) {
            InetAddress wifi = InetAddress.getByName(address);
            if (wifi.isSiteLocalAddress() && NetworkInterface.getByInetAddress(wifi) != null) return address;
        }
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface network = interfaces.nextElement();
            String name = network.getName();
            if (!network.isUp() || !(name.startsWith("eth") || name.startsWith("wlan")
                    || name.startsWith("en") || name.startsWith("ap"))) continue;
            Enumeration<InetAddress> addresses = network.getInetAddresses();
            while (addresses.hasMoreElements()) {
                InetAddress candidate = addresses.nextElement();
                if (candidate instanceof Inet4Address && candidate.isSiteLocalAddress()) {
                    return candidate.getHostAddress();
                }
            }
        }
        throw new IOException("No private LAN IPv4 address");
    }
}
