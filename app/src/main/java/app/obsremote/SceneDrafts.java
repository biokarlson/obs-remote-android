package app.obsremote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

final class SceneDrafts {
    record Key(String command, String name, long itemId) {}
    private record Edit(Object value, JSONObject args) {}

    private final Map<String, LinkedHashMap<Key, Edit>> scenes = new HashMap<>();

    Object value(String scene, Key key, Object committedValue) {
        Map<Key, Edit> edits = scenes.get(scene);
        Edit edit = edits == null ? null : edits.get(key);
        return edit == null ? committedValue : edit.value();
    }

    void put(String scene, Key key, Object original, Object next, JSONObject args) {
        if (Objects.equals(original, next)) {
            Map<Key, Edit> edits = scenes.get(scene);
            if (edits != null) {
                edits.remove(key);
                if (edits.isEmpty()) {
                    scenes.remove(scene);
                }
            }
        } else {
            scenes.computeIfAbsent(scene, ignored -> new LinkedHashMap<>())
                    .put(key, new Edit(next, args));
        }
    }

    void appendCommands(String scene, JSONArray requests) {
        Map<Key, Edit> edits = scenes.get(scene);
        if (edits != null) {
            edits.forEach((key, edit) -> requests.put(ObsConnection.command(key.command(), edit.args())));
        }
    }

    boolean hasEdits(String scene) {
        return scenes.containsKey(scene);
    }

    void clear(String scene) {
        scenes.remove(scene);
    }

    void clear() {
        scenes.clear();
    }
}
