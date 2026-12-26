package com.sce.api;

import com.sce.auth.AuthService;
import com.sce.core.EvaluationRecord;
import com.sce.database.DatabaseManager;
import com.sce.history.EvaluationHistoryService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GET  /api/activity?month=YYYY-MM&from=ISO&to=ISO  runs and programming time for one month
 * POST /api/activity  {"day":"YYYY-MM-DD","millis":n}  adds programming time
 */
final class ActivityHandler implements HttpHandler {
    private static final Pattern MILLIS = Pattern.compile("\"millis\"\\s*:\\s*(\\d{1,9})");
    private final EvaluationHistoryService history;
    private final AuthService auth = new AuthService();

    ActivityHandler(EvaluationHistoryService history) {
        this.history = history;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            String userId = auth.userId(exchange.getRequestHeaders().getFirst("Authorization"));
            if (userId == null) {
                ApiResponse.sendJson(exchange, 401, "{\"error\":\"Please log in.\"}");
            } else if (exchange.getRequestMethod().equals("POST")) {
                addTime(exchange, userId);
            } else if (exchange.getRequestMethod().equals("GET")) {
                month(exchange, userId);
            } else {
                ApiResponse.sendJson(exchange, 405, "{\"error\":\"Method Not Allowed\"}");
            }
        } catch (IllegalArgumentException | DateTimeParseException e) {
            ApiResponse.sendJson(exchange, 400, "{\"error\":\"Invalid request.\"}");
        } catch (Exception e) {
            System.err.println("[ActivityHandler] " + e);
            ApiResponse.sendJson(exchange, 500, "{\"error\":\"Internal Server Error\"}");
        } finally {
            exchange.close();
        }
    }

    private void addTime(HttpExchange exchange, String userId) throws IOException, SQLException {
        String body = new String(exchange.getRequestBody().readNBytes(1000), StandardCharsets.UTF_8);
        LocalDate day = LocalDate.parse(String.valueOf(JsonUtil.extractStringField(body, "day")));
        Matcher m = MILLIS.matcher(body);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (!m.find() || day.isBefore(today.minusDays(2)) || day.isAfter(today.plusDays(2))) {
            throw new IllegalArgumentException();
        }
        long millis = Math.min(Long.parseLong(m.group(1)), 300_000);
        try (Connection c = DatabaseManager.getConnection(); PreparedStatement s = c.prepareStatement(
                "INSERT INTO programming_time (user_id, day, millis) VALUES (?, ?, ?) "
                        + "ON CONFLICT(user_id, day) DO UPDATE SET millis = "
                        + "CASE WHEN programming_time.millis + excluded.millis > 86400000 THEN 86400000 "
                        + "ELSE programming_time.millis + excluded.millis END")) {
            s.setString(1, userId);
            s.setString(2, day.toString());
            s.setLong(3, millis);
            s.executeUpdate();
        }
        ApiResponse.sendJson(exchange, 200, "{}");
    }

    private void month(HttpExchange exchange, String userId) throws Exception {
        Map<String, String> query = new HashMap<>();
        for (String pair : String.valueOf(exchange.getRequestURI().getRawQuery()).split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) {
                query.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        YearMonth month = YearMonth.parse(String.valueOf(query.get("month")));
        Instant from = Instant.parse(String.valueOf(query.get("from")));
        Instant to = Instant.parse(String.valueOf(query.get("to")));
        if (Duration.between(from, to).toDays() > 32 || !from.isBefore(to)) {
            throw new IllegalArgumentException();
        }

        StringBuilder json = new StringBuilder("{\"runs\":[");
        String separator = "";
        for (EvaluationRecord r : history.getForUserBetween(userId, from, to)) {
            json.append(separator).append("{\"evaluationId\":\"").append(r.getEvaluationId())
                    .append("\",\"timestamp\":\"").append(r.getTimestamp())
                    .append("\",\"className\":\"").append(JsonUtil.escapeJsonString(r.getClassName()))
                    .append("\",\"status\":\"").append(r.getStatus().name()).append("\"}");
            separator = ",";
        }
        json.append("],\"time\":{");
        separator = "";
        try (Connection c = DatabaseManager.getConnection(); PreparedStatement s = c.prepareStatement(
                "SELECT day, millis FROM programming_time WHERE user_id = ? AND day LIKE ?")) {
            s.setString(1, userId);
            s.setString(2, month + "-%");
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    json.append(separator).append('"').append(r.getString(1)).append("\":").append(r.getLong(2));
                    separator = ",";
                }
            }
        }
        ApiResponse.sendJson(exchange, 200, json.append("}}").toString());
    }
}
