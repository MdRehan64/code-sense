package com.sce.database;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

public final class DatabaseManager {

    public static final String DATABASE_PATH =
            System.getenv().getOrDefault("DB_PATH", "smart_evaluator.db");
    private static final String DATABASE_URL = "jdbc:sqlite:" + DATABASE_PATH + "?busy_timeout=5000";

    /** Set DATABASE_URL (postgresql://...) to keep data in Postgres; unset means a local SQLite file. */
    private static final String POSTGRES = System.getenv().getOrDefault("DATABASE_URL", "").trim();
    public static final boolean USES_POSTGRES = !POSTGRES.isEmpty();

    private DatabaseManager() {
        // Utility class - no object creation
    }

    public static Connection getConnection() throws SQLException {

        if (USES_POSTGRES) {
            return postgresConnection();
        }

        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new SQLException("SQLite JDBC driver could not be loaded.", e);
        }

        return DriverManager.getConnection(DATABASE_URL);
    }

    private static Connection postgresConnection() throws SQLException {
        try {
            // Accepts the string exactly as Neon shows it, even wrapped as psql '...'.
            String value = POSTGRES.substring(Math.max(0, POSTGRES.indexOf("postgres"))).replaceAll("['\"]+$", "");
            URI uri = URI.create(value);
            String[] login = uri.getRawUserInfo().split(":", 2);
            String url = "jdbc:postgresql://" + uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort())
                    + uri.getPath() + "?sslmode=require&connectTimeout=15";
            return DriverManager.getConnection(url,
                    URLDecoder.decode(login[0], StandardCharsets.UTF_8),
                    URLDecoder.decode(login[1], StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            // Never include the value: it contains the database password.
            throw new SQLException("DATABASE_URL is not a valid postgresql://user:password@host/database string.");
        }
    }

    public static void initializeDatabase() throws SQLException {

        String createTableSQL =
                "CREATE TABLE IF NOT EXISTS evaluations (" +
                "evaluation_id TEXT PRIMARY KEY, " +
                "timestamp TEXT NOT NULL, " +
                "class_name TEXT NOT NULL, " +
                "source_code TEXT NOT NULL, " +
                "status TEXT NOT NULL, " +
                "exit_code INTEGER NOT NULL, " +
                "stdout TEXT NOT NULL, " +
                "stderr TEXT NOT NULL, " +
                "ai_hint TEXT NOT NULL, " +
                "ai_suggested_fix TEXT NOT NULL, " +
                "ai_request_status TEXT NOT NULL, " +
                "duration_millis INTEGER NOT NULL" +
                ")";

        try (Connection connection = getConnection();
             Statement statement = connection.createStatement()) {

            statement.executeUpdate(createTableSQL);
            if (USES_POSTGRES) {
                statement.executeUpdate("ALTER TABLE evaluations ADD COLUMN IF NOT EXISTS user_id TEXT");
            } else {
                boolean hasUserColumn = false;
                try (var columns = statement.executeQuery("PRAGMA table_info(evaluations)")) {
                    while (columns.next()) {
                        hasUserColumn |= "user_id".equals(columns.getString("name"));
                    }
                }
                if (!hasUserColumn) {
                    statement.executeUpdate("ALTER TABLE evaluations ADD COLUMN user_id TEXT");
                }
            }
            statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_eval_user ON evaluations(user_id, timestamp)");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS users (id TEXT PRIMARY KEY, username TEXT UNIQUE NOT NULL, "
                    + "password_hash TEXT, salt TEXT, google_sub TEXT UNIQUE)");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS sessions (token_hash TEXT PRIMARY KEY, "
                    + "user_id TEXT NOT NULL, expires_at INTEGER NOT NULL)");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS programming_time (user_id TEXT NOT NULL, "
                    + "day TEXT NOT NULL, millis INTEGER NOT NULL, PRIMARY KEY (user_id, day))");
        }
    }
}