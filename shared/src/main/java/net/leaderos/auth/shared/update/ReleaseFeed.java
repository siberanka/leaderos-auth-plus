package net.leaderos.auth.shared.update;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * Reads the newest final release from a GitLab or GitHub release list.
 *
 * <p>Only {@code tag_name} is used, and only when it parses as a {@link ReleaseVersion}. Entries that are
 * not final releases (GitLab {@code upcoming_release}; GitHub {@code draft} or {@code prerelease}) are
 * skipped, as are entries with a malformed flag. Every other field (names, notes, asset links) is
 * ignored: the plugin never shows or follows anything else from the response.</p>
 */
final class ReleaseFeed {

    /** At most this many entries are looked at, whatever the server sends. */
    static final int MAX_ENTRIES = 50;

    /** Deepest nesting accepted before the body is handed to the JSON parser. */
    static final int MAX_DEPTH = 16;

    private static final String[] GITLAB_FLAGS = {"upcoming_release"};
    private static final String[] GITHUB_FLAGS = {"draft", "prerelease"};

    private static final Gson GSON = new Gson();

    private ReleaseFeed() {
    }

    static ReleaseVersion newestGitLab(String json) throws UpdateCheckException {
        return newest(json, GITLAB_FLAGS);
    }

    static ReleaseVersion newestGitHub(String json) throws UpdateCheckException {
        return newest(json, GITHUB_FLAGS);
    }

    private static ReleaseVersion newest(String json, String[] nonFinalFlags) throws UpdateCheckException {
        if (json == null || nestingDepth(json) > MAX_DEPTH) {
            throw new UpdateCheckException("unexpected response");
        }
        JsonElement root;
        try {
            root = GSON.fromJson(json, JsonElement.class);
        } catch (RuntimeException e) {
            throw new UpdateCheckException("invalid JSON");
        }
        if (root == null || !root.isJsonArray()) {
            throw new UpdateCheckException("unexpected response");
        }
        JsonArray releases = root.getAsJsonArray();
        ReleaseVersion newest = null;
        int limit = Math.min(releases.size(), MAX_ENTRIES);
        for (int i = 0; i < limit; i++) {
            JsonElement entry = releases.get(i);
            if (!entry.isJsonObject()) {
                continue;
            }
            JsonObject release = entry.getAsJsonObject();
            if (!isFinal(release, nonFinalFlags)) {
                continue;
            }
            ReleaseVersion version = ReleaseVersion.parse(string(release, "tag_name"));
            if (version != null && (newest == null || version.isNewerThan(newest))) {
                newest = version;
            }
        }
        if (newest == null) {
            throw new UpdateCheckException("no release found");
        }
        return newest;
    }

    /**
     * Deepest array/object nesting outside strings. The release lists are about five levels deep; checking
     * this first keeps a hostile, deeply nested body from overflowing the stack of a recursive JSON parser
     * (older servers ship older Gson builds).
     */
    static int nestingDepth(String json) {
        int depth = 0;
        int max = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '[' || c == '{') {
                if (++depth > max) {
                    max = depth;
                    if (max > MAX_DEPTH) {
                        return max;
                    }
                }
            } else if (c == ']' || c == '}') {
                depth--;
            }
        }
        return max;
    }

    private static boolean isFinal(JsonObject release, String[] nonFinalFlags) {
        for (String flag : nonFinalFlags) {
            JsonElement value = release.get(flag);
            if (value == null || value.isJsonNull()) {
                continue;
            }
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean() || value.getAsBoolean()) {
                return false;
            }
        }
        return true;
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        return primitive.isString() ? primitive.getAsString() : null;
    }
}
