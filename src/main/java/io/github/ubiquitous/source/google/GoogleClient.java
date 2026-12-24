package io.github.ubiquitous.source.google;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.ide.BrowserUtil;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.util.io.HttpRequests;
import com.intellij.util.io.RequestBuilder;
import com.sun.net.httpserver.HttpServer;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.settings.AiSettings;
import io.github.ubiquitous.source.GlossarySource.AccessRequiredException;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 구글 로그인과 요청. 사용자가 구글의 파일 선택 창에서 고른 시트에만 접근하는 drive.file 권한을 쓴다.
 * 네트워크를 기다리므로 모두 백그라운드에서 호출한다.
 */
@Service(Service.Level.APP)
public final class GoogleClient {

    public record Endpoints(String auth, String token, String sheets) {
    }

    private record Response(int status, String body) {
    }

    private static final String SCOPE = "https://www.googleapis.com/auth/drive.file";
    private static final int SIGN_IN_MINUTES = 5;

    private Endpoints endpoints = new Endpoints("https://accounts.google.com/o/oauth2/v2/auth",
            "https://oauth2.googleapis.com/token", "https://sheets.googleapis.com/v4/spreadsheets");
    private Consumer<String> browser = BrowserUtil::browse;
    private @Nullable String accessToken;
    private long expiresAt;

    public static GoogleClient getInstance() {
        return ApplicationManager.getApplication().getService(GoogleClient.class);
    }

    /** 테스트에서 가짜 서버와 브라우저를 쓴다. */
    public void replaceForTest(Endpoints endpoints, Consumer<String> browser) {
        this.endpoints = endpoints;
        this.browser = browser;
        accessToken = null;
    }

    public static boolean configured() {
        return !AiSettings.getInstance().getState().googleClientId.isBlank();
    }

    public static void saveSecret(String secret) {
        PasswordSafe.getInstance().setPassword(key("client-secret"), secret);
    }

    public boolean signedIn() {
        return PasswordSafe.getInstance().getPassword(key("refresh-token")) != null;
    }

    public synchronized void signOut() {
        accessToken = null;
        PasswordSafe.getInstance().setPassword(key("refresh-token"), null);
    }

    private static CredentialAttributes key(String name) {
        return new CredentialAttributes(CredentialAttributesKt.generateServiceName("Ubiquitous Language Google", name));
    }

    /** 브라우저에서 로그인하고 시트를 고르게 한 뒤 그 시트의 ID를 돌려준다. wanted가 있으면 그 시트를 고르도록 보여 준다. */
    public String pick(@Nullable String wanted, ProgressIndicator indicator) throws IOException {
        String verifier = random(), state = random();
        CompletableFuture<Map<String, String>> answer = new CompletableFuture<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", exchange -> {
            Map<String, String> query = parse(exchange.getRequestURI().getRawQuery());
            // 다른 프로그램이나 웹 페이지가 보낸 요청은 state가 다르다
            boolean ours = state.equals(query.get("state"));
            byte[] page = ("<!DOCTYPE html><meta charset=utf-8><p>" + (ours ? Texts.get("sheet.browser.done") : "")).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(ours ? 200 : 404, page.length);
            exchange.getResponseBody().write(page);
            exchange.close();
            if (ours) answer.complete(query);
        });
        server.start();
        try {
            String redirect = "http://127.0.0.1:" + server.getAddress().getPort();
            Map<String, String> query = new LinkedHashMap<>();
            query.put("client_id", AiSettings.getInstance().getState().googleClientId.strip());
            query.put("redirect_uri", redirect);
            query.put("response_type", "code");
            query.put("scope", SCOPE);
            query.put("access_type", "offline");
            query.put("prompt", "consent");
            query.put("trigger_onepick", "true");
            query.put("mimetypes", "application/vnd.google-apps.spreadsheet");
            if (wanted != null) query.put("file_ids", wanted);
            query.put("state", state);
            query.put("code_challenge", challenge(verifier));
            query.put("code_challenge_method", "S256");
            browser.accept(endpoints.auth + "?" + form(query));

            Map<String, String> result = await(answer, indicator);
            if (result.containsKey("error")) throw new IOException(Texts.get("sheet.denied", result.get("error")));
            String picked = result.getOrDefault("picked_file_ids", "").split(",")[0];
            if (picked.isEmpty() || !result.containsKey("code")) throw new IOException(Texts.get("sheet.not.picked"));
            JsonObject token = token(Map.of("grant_type", "authorization_code", "code", result.get("code"),
                    "code_verifier", verifier, "redirect_uri", redirect));
            if (token.has("refresh_token")) {
                PasswordSafe.getInstance().setPassword(key("refresh-token"), token.get("refresh_token").getAsString());
            }
            return picked;
        } finally {
            server.stop(0);
        }
    }

    private static Map<String, String> await(CompletableFuture<Map<String, String>> answer, ProgressIndicator indicator) throws IOException {
        for (long end = System.nanoTime() + TimeUnit.MINUTES.toNanos(SIGN_IN_MINUTES); System.nanoTime() < end; ) {
            indicator.checkCanceled();
            try {
                return answer.get(200, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                // 취소를 확인하고 계속 기다린다
            } catch (InterruptedException | ExecutionException e) {
                throw new IOException(e);
            }
        }
        throw new IOException(Texts.get("sheet.timeout"));
    }

    /** 시트 API에 요청을 보낸다. path는 스프레드시트 ID부터 적는다. */
    JsonObject get(String path) throws IOException {
        return send(HttpRequests.request(endpoints.sheets + "/" + path), null);
    }

    void post(String path, JsonObject body) throws IOException {
        send(HttpRequests.post(endpoints.sheets + "/" + path, "application/json; charset=utf-8"), body.toString());
    }

    private JsonObject send(RequestBuilder builder, @Nullable String body) throws IOException {
        String token = accessToken();
        Response response = builder.throwStatusCodeException(false).gzip(false)
                .tuner(connection -> connection.setRequestProperty("Authorization", "Bearer " + token))
                .connect(request -> {
                    if (body != null) request.write(body);
                    return read(request);
                });
        if (response.status == 200) return json(response.body);
        String detail = error(response);
        if (response.status == 401) {
            synchronized (this) {
                accessToken = null;
            }
            throw new AccessRequiredException(Texts.get("sheet.expired"));
        }
        // 직접 고르지 않은 시트는 있어도 404로 답한다
        if (response.status == 404) throw new AccessRequiredException(Texts.get("sheet.no.access"));
        throw new IOException(Texts.get("sheet.failed", detail));
    }

    private synchronized String accessToken() throws IOException {
        if (accessToken != null && System.currentTimeMillis() < expiresAt) return accessToken;
        String refresh = PasswordSafe.getInstance().getPassword(key("refresh-token"));
        if (refresh == null) throw new AccessRequiredException(Texts.get("sheet.sign.in"));
        token(Map.of("grant_type", "refresh_token", "refresh_token", refresh));
        return accessToken;
    }

    private synchronized JsonObject token(Map<String, String> grant) throws IOException {
        Map<String, String> form = new LinkedHashMap<>(grant);
        form.put("client_id", AiSettings.getInstance().getState().googleClientId.strip());
        String secret = PasswordSafe.getInstance().getPassword(key("client-secret"));
        if (secret != null && !secret.isBlank()) form.put("client_secret", secret);
        Response response = HttpRequests.post(endpoints.token, "application/x-www-form-urlencoded")
                .throwStatusCodeException(false).gzip(false).connect(request -> {
                    request.write(form(form));
                    return read(request);
                });
        if (response.status != 200) {
            String detail = error(response);
            if (detail.contains("invalid_grant")) {
                signOut();
                throw new AccessRequiredException(Texts.get("sheet.expired"));
            }
            throw new IOException(Texts.get("sheet.failed", detail));
        }
        JsonObject token = json(response.body);
        accessToken = token.get("access_token").getAsString();
        // 요청하는 도중에 만료되지 않도록 1분 일찍 새로 받는다
        expiresAt = System.currentTimeMillis() + (token.get("expires_in").getAsLong() - 60) * 1000;
        return token;
    }

    private static Response read(HttpRequests.Request request) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) request.getConnection();
        int status = connection.getResponseCode();
        if (status < 400) return new Response(status, request.readString());
        // 오류의 본문은 따로 읽어야 한다
        try (InputStream body = connection.getErrorStream()) {
            return new Response(status, body == null ? "" : new String(body.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static JsonObject json(String body) throws IOException {
        try {
            return JsonParser.parseString(body).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw new IOException(Texts.get("sheet.failed", e.getMessage()), e);
        }
    }

    /** 로그인 오류는 error가 문자열이고, 시트 오류는 error.message에 설명이 있다. */
    private static String error(Response response) {
        try {
            var error = JsonParser.parseString(response.body).getAsJsonObject().get("error");
            return response.status + " " + (error.isJsonObject() ? error.getAsJsonObject().get("message") : error).getAsString();
        } catch (RuntimeException e) {
            return String.valueOf(response.status);
        }
    }

    private static String random() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return base64(bytes);
    }

    private static String challenge(String verifier) {
        try {
            return base64(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String form(Map<String, String> values) {
        return values.entrySet().stream().map(entry -> entry.getKey() + "=" + encode(entry.getValue())).collect(Collectors.joining("&"));
    }

    private static Map<String, String> parse(@Nullable String query) {
        Map<String, String> values = new HashMap<>();
        if (query == null) return values;
        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2);
            values.put(parts[0], parts.length < 2 ? "" : URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return values;
    }
}
