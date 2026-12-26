package com.sce.api;

import com.sce.auth.AuthService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** /api/auth/{config, register, login, google, me, logout} */
final class AuthHandler implements HttpHandler {
    private final AuthService auth = new AuthService();
    private final RateLimiter limiter = new RateLimiter(10, 60_000);

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            String action = exchange.getRequestURI().getPath().replaceFirst("^/api/auth/?", "");
            String method = exchange.getRequestMethod();
            String header = exchange.getRequestHeaders().getFirst("Authorization");

            if (method.equals("GET") && action.equals("config")) {
                send(exchange, 200, "googleClientId", AuthService.GOOGLE_CLIENT_ID);
            } else if (method.equals("GET") && action.equals("me")) {
                String userId = auth.userId(header);
                if (userId == null) {
                    send(exchange, 401, "error", "Not logged in.");
                } else {
                    send(exchange, 200, "username", auth.username(userId));
                }
            } else if (method.equals("POST") && action.equals("logout")) {
                auth.logout(header);
                ApiResponse.sendJson(exchange, 200, "{}");
            } else if (method.equals("POST")) {
                if (!limiter.allow(RateLimiter.clientKey(exchange))) {
                    send(exchange, 429, "error", "Too many attempts. Please wait a minute.");
                    return;
                }
                String body = new String(exchange.getRequestBody().readNBytes(20_000), StandardCharsets.UTF_8);
                String token = switch (action) {
                    case "register" -> auth.register(field(body, "username"), field(body, "password"));
                    case "login" -> auth.login(field(body, "username"), field(body, "password"));
                    case "google" -> auth.googleLogin(field(body, "credential"));
                    default -> null;
                };
                if (token == null) {
                    send(exchange, 404, "error", "Not found.");
                    return;
                }
                String username = auth.username(auth.userId("Bearer " + token));
                ApiResponse.sendJson(exchange, 200, "{\"token\":\"" + token + "\",\"username\":\""
                        + JsonUtil.escapeJsonString(username) + "\"}");
            } else {
                send(exchange, 405, "error", "Method Not Allowed");
            }
        } catch (IllegalArgumentException e) {
            send(exchange, 400, "error", e.getMessage());
        } catch (Exception e) {
            System.err.println("[AuthHandler] " + e);
            send(exchange, 500, "error", "Internal Server Error");
        } finally {
            exchange.close();
        }
    }

    private static String field(String body, String name) {
        return JsonUtil.extractStringField(body, name);
    }

    private static void send(HttpExchange exchange, int status, String key, String value) throws IOException {
        ApiResponse.sendJson(exchange, status,
                "{\"" + key + "\":\"" + JsonUtil.escapeJsonString(String.valueOf(value)) + "\"}");
    }
}
