package app.obsremote;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

final class ObsConnection {
    interface Listener {
        void onConnected();
        void onDisconnected(String reason, boolean retryable);
        void onEvent(String type, JSONObject data);
    }

    interface Result {
        void accept(JSONObject data, String error);
    }

    // All connection state and callbacks are serialized on the main thread.
    private static final int CONFIG_EVENTS = 1 << 1;
    private static final int SCENE_EVENTS = 1 << 2;
    private static final int INPUT_EVENTS = 1 << 3;
    private static final int OUTPUT_EVENTS = 1 << 6;
    private static final int ITEM_EVENTS = 1 << 7;
    private static final int UI_EVENTS = 1 << 10;
    private static final int METER_EVENTS = 1 << 16;
    private static final int EVENTS = CONFIG_EVENTS | SCENE_EVENTS | INPUT_EVENTS
            | OUTPUT_EVENTS | ITEM_EVENTS | UI_EVENTS;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient client = new OkHttpClient.Builder()
            .pingInterval(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .build();
    private final Map<String, PendingRequest> pending = new HashMap<>();
    private final Listener listener;
    private WebSocket socket;
    private boolean identified;
    private boolean metersEnabled;
    private long requestNumber;

    private record PendingRequest(Result result, Runnable timeout) {}

    ObsConnection(Listener listener) {
        this.listener = listener;
    }

    static HttpUrl endpoint(String host, int port) {
        return endpoint(host, port, false);
    }

    static HttpUrl endpoint(String host, int port, boolean secure) {
        return new HttpUrl.Builder().scheme(secure ? "https" : "http").host(host).port(port).build();
    }

    void connect(HttpUrl endpoint, String password) {
        disconnect();
        Request request = new Request.Builder().url(endpoint)
                .header("Sec-WebSocket-Protocol", "obswebsocket.json")
                .build();
        WebSocket attempt = client.newWebSocket(request, new WebSocketListener() {
            private String secret = password;

            @Override
            public void onMessage(WebSocket source, String message) {
                main.post(() -> {
                    if (socket != source) {
                        return;
                    }
                    try {
                        JSONObject packet = new JSONObject(message);
                        JSONObject data = packet.getJSONObject("d");
                        switch (packet.getInt("op")) {
                            case 0:
                                identify(data, secret);
                                secret = null;
                                break;
                            case 2:
                                if (!identified) {
                                    identified = true;
                                    listener.onConnected();
                                }
                                break;
                            case 5:
                                JSONObject event = data.optJSONObject("eventData");
                                listener.onEvent(data.getString("eventType"),
                                        event == null ? new JSONObject() : event);
                                break;
                            case 7:
                                complete(data);
                                break;
                            case 9:
                                completeBatch(data);
                                break;
                            default:
                                break;
                        }
                    } catch (JSONException e) {
                        fail(source, "OBS прислал неожиданный ответ", false);
                    }
                });
            }

            @Override
            public void onClosing(WebSocket source, int code, String reason) {
                main.post(() -> {
                    if (socket != source) {
                        return;
                    }
                    source.close(1000, null);
                    clear();
                    boolean retryable = code == 1000 || code == 1001 || code == 1011
                            || code == 1012 || code == 1013;
                    listener.onDisconnected(code == 4009
                            ? "Проверьте пароль WebSocket в OBS"
                            : "Соединение закрыто OBS (код " + code + ")", retryable);
                });
            }

            @Override
            public void onFailure(WebSocket source, Throwable error, Response response) {
                boolean retryable = response == null
                        && !(error instanceof SSLHandshakeException)
                        && !(error instanceof SSLPeerUnverifiedException);
                main.post(() -> fail(source, "Связь с OBS недоступна. Проверьте адрес, порт и Wi‑Fi.",
                        retryable));
            }
        });
        socket = attempt;
        main.postDelayed(() -> {
            if (socket == attempt && !identified) {
                fail(attempt, "OBS не ответил вовремя. Проверьте порт и настройки WebSocket.", true);
            }
        }, 10000);
    }

    private void identify(JSONObject hello, String password) throws JSONException {
        JSONObject data = json("rpcVersion", 1, "eventSubscriptions", EVENTS);
        JSONObject authentication = hello.optJSONObject("authentication");
        if (authentication != null) {
            String secret = sha256(password + authentication.getString("salt"));
            data.put("authentication", sha256(secret + authentication.getString("challenge")));
        }
        if (!socket.send(json("op", 1, "d", data).toString())) {
            fail(socket, "Не удалось отправить пароль в OBS", true);
        }
    }

    void setMetersEnabled(boolean enabled) {
        if (identified && enabled != metersEnabled) {
            metersEnabled = enabled;
            JSONObject data = json("eventSubscriptions", EVENTS | (enabled ? METER_EVENTS : 0));
            if (!socket.send(json("op", 3, "d", data).toString())) {
                fail(socket, "Связь с OBS прервана", true);
            }
        }
    }

    private static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    void request(String type, JSONObject arguments, Result result) {
        sendRequest(6, command(type, arguments), result);
    }

    static JSONObject command(String type, JSONObject arguments) {
        return json("requestType", type, "requestData", arguments);
    }

    void requestBatch(JSONArray requests, Result result) {
        int expected = requests.length();
        sendRequest(8, json("haltOnFailure", true, "requests", requests), (data, error) -> {
            if (error == null && data.optJSONArray("results").length() != expected) {
                result.accept(data, "OBS прислал неполный ответ на пакет команд");
            } else {
                result.accept(data, error);
            }
        });
    }

    private void sendRequest(int opcode, JSONObject data, Result result) {
        WebSocket active = socket;
        if (active == null || !identified) {
            result.accept(null, "Нет подключения к OBS");
            return;
        }
        String id = Long.toString(++requestNumber);
        try {
            data.put("requestId", id);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        if (!active.send(json("op", opcode, "d", data).toString())) {
            fail(active, "Не удалось отправить команду в OBS", true);
            return;
        }
        Runnable timeout = () -> {
            PendingRequest timedOut = pending.remove(id);
            if (timedOut != null) {
                timedOut.result().accept(null, "OBS не ответил на команду");
            }
        };
        pending.put(id, new PendingRequest(result, timeout));
        main.postDelayed(timeout, 8000);
    }

    private Result takeResult(JSONObject data) throws JSONException {
        PendingRequest request = pending.remove(data.getString("requestId"));
        if (request == null) {
            return null;
        }
        main.removeCallbacks(request.timeout());
        return request.result();
    }

    private void completeBatch(JSONObject data) throws JSONException {
        JSONArray results = data.getJSONArray("results");
        Result result = takeResult(data);
        if (result == null) {
            return;
        }
        for (int i = 0; i < results.length(); i++) {
            JSONObject command = results.getJSONObject(i);
            JSONObject status = command.getJSONObject("requestStatus");
            if (!status.getBoolean("result")) {
                result.accept(data, "OBS: " + status.optString("comment",
                        "Ошибка " + status.getInt("code")));
                return;
            }
        }
        result.accept(data, null);
    }

    private void complete(JSONObject data) throws JSONException {
        JSONObject status = data.getJSONObject("requestStatus");
        Result result = takeResult(data);
        if (result == null) {
            return;
        }
        if (status.getBoolean("result")) {
            JSONObject response = data.optJSONObject("responseData");
            result.accept(response == null ? new JSONObject() : response, null);
        } else {
            String error = status.optString("comment", "Ошибка " + status.getInt("code"));
            result.accept(null, "OBS: " + error);
        }
    }

    private void fail(WebSocket source, String reason, boolean retryable) {
        if (socket == source) {
            disconnect();
            listener.onDisconnected(reason, retryable);
        }
    }

    void disconnect() {
        WebSocket old = socket;
        clear();
        if (old != null) {
            old.cancel();
        }
    }

    private void clear() {
        socket = null;
        identified = false;
        metersEnabled = false;
        pending.clear();
        main.removeCallbacksAndMessages(null);
    }

    void dispose() {
        disconnect();
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
    }

    static JSONObject json(Object... fields) {
        JSONObject object = new JSONObject();
        try {
            for (int i = 0; i < fields.length; i += 2) {
                object.put((String) fields[i], fields[i + 1]);
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException(e);
        }
        return object;
    }
}
