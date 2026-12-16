package net.leaderos.auth.bukkit.dialog;

import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public class DialogGuard {
    private static final int LIMIT = 10000;
    private static final long AUTH_TTL = 30000L;
    private final SecureRandom random = new SecureRandom();
    private final Map<UUID, Claim> claims = new LinkedHashMap<>();
    private final Map<UUID, Claim> authenticated = new LinkedHashMap<>();
    private final Map<UUID, Nonce> nonces = new LinkedHashMap<>();

    private static final class Claim {
        private final Object connection;
        private final long expires;
        private Claim(Object connection, long expires) {
            this.connection = connection;
            this.expires = expires;
        }
    }

    private static final class Nonce {
        private final String value;
        private final Object connection;
        private final long expires;
        private Nonce(String value, Object connection, long expires) {
            this.value = value;
            this.connection = connection;
            this.expires = expires;
        }
    }

    private static long expiry(long now, long ttl) {
        return ttl > 0 && now > Long.MAX_VALUE - ttl ? Long.MAX_VALUE : now + Math.max(0, ttl);
    }

    private void purge(long now) {
        claims.entrySet().removeIf(entry -> entry.getValue().expires <= now);
        authenticated.entrySet().removeIf(entry -> entry.getValue().expires <= now);
        nonces.entrySet().removeIf(entry -> entry.getValue().expires <= now);
    }

    private static <K, V> void bound(Map<K, V> map) {
        while (map.size() > LIMIT) {
            Iterator<K> it = map.keySet().iterator();
            it.next();
            it.remove();
        }
    }

    public synchronized boolean claim(UUID uuid, Object connection, long nowMillis, long ttlMillis) {
        purge(nowMillis);
        if (uuid == null || connection == null || ttlMillis <= 0 || claims.containsKey(uuid)
                || authenticated.containsKey(uuid)) return false;
        claims.put(uuid, new Claim(connection, expiry(nowMillis, ttlMillis)));
        bound(claims);
        return true;
    }

    public synchronized void release(UUID uuid, Object connection) {
        purge(System.currentTimeMillis());
        Claim claim = claims.get(uuid);
        if (claim != null && claim.connection == connection) {
            claims.remove(uuid);
            Nonce nonce = nonces.get(uuid);
            if (nonce != null && nonce.connection == connection) nonces.remove(uuid);
        }
    }

    public synchronized String newNonce(UUID uuid, Object connection) {
        purge(System.currentTimeMillis());
        Claim claim = claims.get(uuid);
        if (claim == null || claim.connection != connection) return null;
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        char[] hex = "0123456789abcdef".toCharArray();
        StringBuilder value = new StringBuilder(32);
        for (byte b : bytes) {
            value.append(hex[(b & 255) >>> 4]).append(hex[b & 15]);
        }
        nonces.remove(uuid);
        nonces.put(uuid, new Nonce(value.toString(), connection, claim.expires));
        bound(nonces);
        return value.toString();
    }

    public synchronized boolean consumeNonce(String nonce, Object connection) {
        purge(System.currentTimeMillis());
        if (nonce == null || connection == null) return false;
        Iterator<Map.Entry<UUID, Nonce>> it = nonces.entrySet().iterator();
        while (it.hasNext()) {
            Nonce entry = it.next().getValue();
            if (entry.connection == connection && entry.value.equals(nonce)) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    public synchronized void markAuthenticated(UUID uuid, Object connection, long nowMillis) {
        purge(nowMillis);
        if (uuid == null) return;
        authenticated.remove(uuid);
        authenticated.put(uuid, new Claim(connection, expiry(nowMillis, AUTH_TTL)));
        bound(authenticated);
    }

    public synchronized boolean isAuthenticatedByOther(UUID uuid, Object connection, long nowMillis) {
        purge(nowMillis);
        Claim owner = authenticated.get(uuid);
        return owner != null && owner.connection != connection;
    }

    public synchronized boolean consumeAuthenticated(UUID uuid, long nowMillis) {
        purge(nowMillis);
        return authenticated.remove(uuid) != null;
    }

    public synchronized boolean isBusy(UUID uuid, long nowMillis) {
        purge(nowMillis);
        return claims.containsKey(uuid) || authenticated.containsKey(uuid);
    }

    public synchronized void clear(UUID uuid) {
        purge(System.currentTimeMillis());
        claims.remove(uuid);
        authenticated.remove(uuid);
        nonces.remove(uuid);
    }

    public static boolean isValidPassword(String s) {
        if (s == null || s.length() < 1 || s.length() > 64) return false;
        for (int i = 0; i < s.length(); i++) if (Character.isISOControl(s.charAt(i))) return false;
        return true;
    }

    public static boolean isValidTfa(String s) {
        if (s == null || s.length() < 6 || s.length() > 8) return false;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        return true;
    }
}
