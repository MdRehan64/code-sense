package com.sce.api;

import com.sce.SystemController;
import com.sce.auth.AuthService;
import com.sce.core.EvaluationRecord;
import com.sce.core.EvaluationRequest;
import com.sce.engine.InteractiveSession;
import com.sce.engine.Language;
import com.sce.engine.SourceInfo;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Live console runs.
 * POST /api/run                start      {className, sourceCode} -> {sessionId}
 * GET  /api/run/{id}?from=n    new output, and the result once finished
 * POST /api/run/{id}/input     {line}
 * POST /api/run/{id}/eof
 * POST /api/run/{id}/stop
 */
final class RunHandler implements HttpHandler {
    private static final int MAX_RUNNING = 4;
    private static final Pattern FROM = Pattern.compile("from=(\\d{1,7})");

    private record Run(InteractiveSession session, CompletableFuture<EvaluationRecord> result, long created) {
    }

    private final SystemController controller;
    private final AuthService auth = new AuthService();
    private final RateLimiter limiter = new RateLimiter(30, 60_000);
    private final Semaphore slots = new Semaphore(MAX_RUNNING);
    private final Map<String, Run> runs = new ConcurrentHashMap<>();

    RunHandler(SystemController controller) {
        this.controller = controller;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            String[] parts = exchange.getRequestURI().getPath().replaceFirst("^/api/run/?", "").split("/");
            boolean post = exchange.getRequestMethod().equals("POST");
            if (parts[0].isEmpty()) {
                if (post) {
                    start(exchange);
                } else {
                    error(exchange, 405, "Method Not Allowed");
                }
                return;
            }
            Run run = runs.get(parts[0]);
            if (run == null) {
                error(exchange, 404, "This run has ended.");
                return;
            }
            String action = parts.length > 1 ? parts[1] : "";
            if (!post && action.isEmpty()) {
                poll(exchange, run);
            } else if (post && action.equals("input")) {
                String line = JsonUtil.extractStringField(body(exchange), "line");
                boolean sent = line != null && line.length() <= 10_000 && run.session().type(line);
                ApiResponse.sendJson(exchange, 200, "{\"sent\":" + sent + "}");
            } else if (post && action.equals("eof")) {
                run.session().endInput();
                ApiResponse.sendJson(exchange, 200, "{}");
            } else if (post && action.equals("stop")) {
                run.session().stop();
                ApiResponse.sendJson(exchange, 200, "{}");
            } else {
                error(exchange, 404, "Not found.");
            }
        } catch (Exception e) {
            System.err.println("[RunHandler] " + e);
            error(exchange, 500, "Internal Server Error");
        } finally {
            exchange.close();
        }
    }

    private void start(HttpExchange exchange) throws IOException {
        if (!limiter.allow(RateLimiter.clientKey(exchange))) {
            error(exchange, 429, "Too many requests. Please wait a minute.");
            return;
        }
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        String userId = auth.userId(header);
        if (header != null && userId == null) {
            error(exchange, 401, "Session expired. Please log in again.");
            return;
        }
        String body = body(exchange);
        String className = JsonUtil.extractStringField(body, "className");
        Language language = Language.fromId(JsonUtil.extractStringField(body, "language"));
        if (language != null) {
            className = language.fileName;
        } else if (className == null || !SourceInfo.isIdentifier(className.trim())) {
            error(exchange, 400, "Class name must be a valid Java identifier.");
            return;
        }
        EvaluationRequest request;
        try {
            request = EvaluationRequest.fromWeb(className, JsonUtil.extractStringField(body, "sourceCode"), "", userId);
        } catch (IllegalArgumentException e) {
            error(exchange, 400, e.getMessage());
            return;
        }
        // Forget runs nobody collected.
        runs.values().removeIf(r -> r.result().isDone() && System.currentTimeMillis() - r.created() > 600_000);
        if (!slots.tryAcquire()) {
            error(exchange, 503, "Server is busy. Please try again in a moment.");
            return;
        }
        InteractiveSession session = new InteractiveSession();
        CompletableFuture<EvaluationRecord> result = new CompletableFuture<>();
        String id = UUID.randomUUID().toString();
        runs.put(id, new Run(session, result, System.currentTimeMillis()));
        Thread worker = new Thread(() -> {
            try {
                result.complete(controller.evaluateInteractive(request.withSession(session)));
            } catch (Throwable e) {
                System.err.println("[RunHandler] Run failed: " + e);
                result.completeExceptionally(e);
            } finally {
                slots.release();
            }
        }, "sce-interactive");
        worker.setDaemon(true);
        worker.start();
        ApiResponse.sendJson(exchange, 200, "{\"sessionId\":\"" + id + "\"}");
    }

    private void poll(HttpExchange exchange, Run run) throws Exception {
        Matcher m = FROM.matcher(String.valueOf(exchange.getRequestURI().getQuery()));
        int from = m.find() ? Integer.parseInt(m.group(1)) : 0;
        boolean done = run.result().isDone();
        String output = run.session().readFrom(from, done ? 0 : 700);
        StringBuilder json = new StringBuilder("{\"output\":\"").append(JsonUtil.escapeJsonString(output))
                .append("\",\"next\":").append(from + output.length())
                .append(",\"done\":").append(done);
        if (done) {
            if (run.result().isCompletedExceptionally()) {
                json.append(",\"error\":\"Evaluation could not be completed.\"");
            } else {
                EvaluationRecord r = run.result().get(1, TimeUnit.SECONDS);
                json.append(",\"record\":{\"evaluationId\":\"").append(r.getEvaluationId()).append('"')
                        .append(",\"durationMillis\":").append(r.getDurationMillis());
                field(json, "className", r.getClassName());
                field(json, "status", r.getStatus().name());
                field(json, "stdout", r.getStdout());
                field(json, "stderr", r.getStderr());
                field(json, "aiRequestStatus", r.getAiRequestStatus().name());
                field(json, "aiHint", r.getAiHint());
                field(json, "aiSuggestedFix", r.getAiSuggestedFix());
                json.append('}');
            }
        }
        ApiResponse.sendJson(exchange, 200, json.append('}').toString());
    }

    private static void field(StringBuilder json, String name, String value) {
        json.append(",\"").append(name).append("\":\"").append(JsonUtil.escapeJsonString(value)).append('"');
    }

    private static String body(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readNBytes(2_000_000), StandardCharsets.UTF_8);
    }

    private static void error(HttpExchange exchange, int status, String message) throws IOException {
        ApiResponse.sendJson(exchange, status, "{\"error\":\"" + JsonUtil.escapeJsonString(message) + "\"}");
    }
}
