package com.sce.auth;

import com.sce.database.DatabaseManager;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Accounts and sessions. Passwords are stored as salted PBKDF2 hashes, tokens as SHA-256 hashes. */
public class AuthService {

    public static final String GOOGLE_CLIENT_ID = System.getenv().getOrDefault("GOOGLE_CLIENT_ID", "").trim();

    private static final long SESSION_SECONDS = 7L * 24 * 3600;
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9_]{3,30}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private static volatile boolean schemaReady;

    /** token hash -> {user id, time until which the database need not be asked again} */
    private static final Map<String, Map.Entry<String, Long>> RECENT = new ConcurrentHashMap<>();

    private static Connection open() throws SQLException {
        if (!schemaReady) {
            synchronized (AuthService.class) {
                if (!schemaReady) {
                    DatabaseManager.initializeDatabase();
                    schemaReady = true;
                }
            }
        }
        return DatabaseManager.getConnection();
    }

    /** @return a session token; throws IllegalArgumentException with a message safe to show. */
    public String register(String username, String password) throws SQLException {
        String name = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        if (!USERNAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Username: 3-30 characters, only letters, numbers and _.");
        }
        if (password == null || password.length() < 8 || password.length() > 200) {
            throw new IllegalArgumentException("Password must be 8 to 200 characters.");
        }
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        String id = UUID.randomUUID().toString();
        int added = update("INSERT INTO users (id, username, password_hash, salt) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                id, name, hash(password, salt), Base64.getEncoder().encodeToString(salt));
        if (added == 0) {
            throw new IllegalArgumentException("That username is already taken.");
        }
        return newSession(id);
    }

    public String login(String username, String password) throws SQLException {
        String name = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        String[] user = row("SELECT id, password_hash, salt FROM users WHERE username = ?", 3, name);
        if (user == null || user[1] == null || password == null || password.length() > 200
                || !MessageDigest.isEqual(user[1].getBytes(StandardCharsets.UTF_8),
                        hash(password, Base64.getDecoder().decode(user[2])).getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("Wrong username or password.");
        }
        return newSession(user[0]);
    }

    /** Verifies a Google ID token with Google, then finds or creates the account. */
    public String googleLogin(String idToken) throws Exception {
        if (GOOGLE_CLIENT_ID.isEmpty() || idToken == null || idToken.isBlank()) {
            throw new IllegalArgumentException("Google login is not configured.");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/tokeninfo?id_token="
                + URLEncoder.encode(idToken, StandardCharsets.UTF_8))).timeout(Duration.ofSeconds(15)).build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        String body = response.body();
        String sub = field(body, "sub");
        String issuer = field(body, "iss");
        if (response.statusCode() != 200 || sub == null || !GOOGLE_CLIENT_ID.equals(field(body, "aud"))
                || !("accounts.google.com".equals(issuer) || "https://accounts.google.com".equals(issuer))
                || Long.parseLong(String.valueOf(field(body, "exp"))) < Instant.now().getEpochSecond()) {
            throw new IllegalArgumentException("Google sign-in could not be verified.");
        }
        String[] user = row("SELECT id FROM users WHERE google_sub = ?", 1, sub);
        if (user == null) {
            String id = UUID.randomUUID().toString();
            String email = field(body, "email");
            // "." and "@" are not allowed in password usernames, so these can never collide with them.
            String name = email != null ? email : "google." + sub;
            update("INSERT INTO users (id, username, google_sub) VALUES (?, ?, ?) ON CONFLICT DO NOTHING", id, name, sub);
            user = row("SELECT id FROM users WHERE google_sub = ?", 1, sub);
        }
        if (user == null) {
            throw new IllegalArgumentException("Could not create the account.");
        }
        return newSession(user[0]);
    }

    /** @param header the Authorization header. @return the user id, or null if not logged in. */
    public String userId(String header) {
        String token = token(header);
        if (token == null) {
            return null;
        }
        String key = sha256(token);
        Map.Entry<String, Long> recent = RECENT.get(key);
        if (recent != null && recent.getValue() > System.currentTimeMillis()) {
            return recent.getKey();
        }
        try {
            String[] found = row("SELECT user_id FROM sessions WHERE token_hash = ? AND expires_at > ?", 1,
                    key, String.valueOf(Instant.now().getEpochSecond()));
            if (found == null) {
                return null;
            }
            RECENT.put(key, Map.entry(found[0], System.currentTimeMillis() + 60_000));
            return found[0];
        } catch (SQLException e) {
            System.err.println("[AuthService] Session lookup failed: " + e.getMessage());
            return null;
        }
    }

    public String username(String userId) throws SQLException {
        String[] found = row("SELECT username FROM users WHERE id = ?", 1, userId);
        return found == null ? "" : found[0];
    }

    public void logout(String header) throws SQLException {
        String token = token(header);
        if (token != null) {
            RECENT.remove(sha256(token));
            update("DELETE FROM sessions WHERE token_hash = ?", sha256(token));
        }
    }

    private static String token(String header) {
        return header != null && header.startsWith("Bearer ") ? header.substring(7) : null;
    }

    private String newSession(String userId) throws SQLException {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long now = Instant.now().getEpochSecond();
        update("DELETE FROM sessions WHERE expires_at < CAST(? AS INTEGER)", String.valueOf(now));
        update("INSERT INTO sessions (token_hash, user_id, expires_at) VALUES (?, ?, CAST(? AS INTEGER))",
                sha256(token), userId, String.valueOf(now + SESSION_SECONDS));
        return token;
    }

    private static String hash(String password, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 210_000, 256);
            return Base64.getEncoder().encodeToString(
                    SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"\\\\]*+)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private static int update(String sql, String... parameters) throws SQLException {
        try (Connection c = open(); PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                s.setString(i + 1, parameters[i]);
            }
            return s.executeUpdate();
        }
    }

    private static String[] row(String sql, int columns, String... parameters) throws SQLException {
        // expires_at is numeric, so compare it as a number.
        String typed = sql.replace("expires_at > ?", "expires_at > CAST(? AS INTEGER)");
        try (Connection c = open(); PreparedStatement s = c.prepareStatement(typed)) {
            for (int i = 0; i < parameters.length; i++) {
                s.setString(i + 1, parameters[i]);
            }
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) {
                    return null;
                }
                String[] values = new String[columns];
                for (int i = 0; i < columns; i++) {
                    values[i] = r.getString(i + 1);
                }
                return values;
            }
        }
    }
}
