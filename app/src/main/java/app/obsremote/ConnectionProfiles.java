package app.obsremote;

import android.content.SharedPreferences;
import android.net.Uri;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import okhttp3.HttpUrl;

final class ConnectionProfiles {
    private static final String KEY_ALIAS = "obs-remote-connections";
    private static final int IV_BYTES = 12;
    private final SharedPreferences prefs;

    record Profile(HttpUrl endpoint, String password) {
        String label() {
            String host = endpoint.host();
            return (host.contains(":") ? "[" + host + "]" : host) + ":" + endpoint.port()
                    + (endpoint.isHttps() ? " · TLS" : "");
        }
    }

    ConnectionProfiles(SharedPreferences prefs) {
        this.prefs = prefs;
    }

    static Profile fromQr(String raw) {
        URI uri = URI.create(raw.trim());
        String scheme = uri.getScheme();
        boolean secure = "obswss".equalsIgnoreCase(scheme);
        if ((!secure && !"obsws".equalsIgnoreCase(scheme)) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Некорректный QR OBS");
        }
        String path = uri.getRawPath();
        return new Profile(ObsConnection.endpoint(uri.getHost(),
                uri.getPort() == -1 ? 4455 : uri.getPort(), secure),
                path.isEmpty() ? "" : Uri.decode(path.substring(1)));
    }

    List<Profile> recent() {
        List<Profile> profiles = new ArrayList<>();
        JSONArray stored;
        try {
            stored = new JSONArray(prefs.getString("connections", "[]"));
        } catch (JSONException e) {
            return profiles;
        }
        for (int i = 0; i < Math.min(stored.length(), 3); i++) {
            JSONObject entry = stored.optJSONObject(i);
            if (entry == null) {
                continue;
            }
            HttpUrl endpoint = HttpUrl.parse(entry.optString("address"));
            if (endpoint != null) {
                profiles.add(new Profile(endpoint, decrypt(endpoint, entry.optString("secret"))));
            }
        }
        if (profiles.isEmpty()) {
            String oldHost = prefs.getString("host", "");
            if (!oldHost.isEmpty()) {
                try {
                    profiles.add(new Profile(ObsConnection.endpoint(oldHost,
                            Integer.parseInt(prefs.getString("port", "4455"))), null));
                } catch (IllegalArgumentException ignored) {
                    // An invalid legacy address is skipped.
                }
            }
        }
        return profiles;
    }

    void remember(Profile connected) {
        List<Profile> profiles = recent();
        profiles.removeIf(profile -> profile.endpoint().equals(connected.endpoint()));
        profiles.add(0, connected);
        JSONArray array = new JSONArray();
        for (Profile profile : profiles.subList(0, Math.min(profiles.size(), 3))) {
            array.put(ObsConnection.json("address", profile.endpoint().toString(),
                    "secret", encrypt(profile)));
        }
        prefs.edit().putString("connections", array.toString()).apply();
    }

    private String encrypt(Profile profile) {
        if (profile.password() == null) {
            return null;
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            cipher.updateAAD(profile.endpoint().toString().getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(profile.password().getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(IV_BYTES + encrypted.length)
                    .put(cipher.getIV()).put(encrypted).array());
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            return null;
        }
    }

    private String decrypt(HttpUrl endpoint, String secret) {
        if (secret.isEmpty()) {
            return null;
        }
        try {
            byte[] data = Base64.getDecoder().decode(secret);
            if (data.length <= IV_BYTES) {
                return null;
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, data, 0, IV_BYTES));
            cipher.updateAAD(endpoint.toString().getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(data, IV_BYTES, data.length - IV_BYTES),
                    StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            return null;
        }
    }

    private SecretKey key() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(KEY_ALIAS, null);
        if (existing != null) {
            return existing;
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,
                "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
