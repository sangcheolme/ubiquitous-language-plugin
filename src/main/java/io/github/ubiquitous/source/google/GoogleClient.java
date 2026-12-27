package io.github.ubiquitous.source.google;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.io.HttpRequests;
import com.intellij.util.io.RequestBuilder;
import com.sun.net.httpserver.HttpServer;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.settings.AiSettings;
import io.github.ubiquitous.source.ApiRequest;
import io.github.ubiquitous.source.ApiRequest.Response;
import io.github.ubiquitous.source.GlossarySource.AccessRequiredException;
import io.github.ubiquitous.source.LoginStore;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * 구글 로그인과 요청. 사용자가 구글의 파일 선택 창에서 고른 시트에만 접근하는 drive.file 권한을 쓴다.
 * 네트워크를 기다리므로 모두 백그라운드에서 호출한다.
 */
@Service(Service.Level.APP)
public final class GoogleClient {

    public record Endpoints(String auth, String token, String sheets) {
    }

    /** 구글에 등록한 앱. 데스크톱 앱의 secret은 구글도 비밀로 보지 않지만, 로그인할 때 함께 보내야 한다. */
    public record App(String id, String secret) {
    }

    private static final String SCOPE = "https://www.googleapis.com/auth/drive.file";
    private static final int SIGN_IN_MINUTES = 5;
    private static final LoginStore LOGIN = new LoginStore("Google");

    private Endpoints endpoints = new Endpoints("https://accounts.google.com/o/oauth2/v2/auth",
            "https://oauth2.googleapis.com/token", "https://sheets.googleapis.com/v4/spreadsheets");
    private Consumer<String> browser = BrowserUtil::browse;
    private @Nullable App bundled = bundled();
    private @Nullable String accessToken;
    /** accessToken을 받은 앱의 id. */
    private String tokenOwner = "";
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

    public void bundleForTest(@Nullable App app) {
        bundled = app;
    }

    /** 빌드할 때 google-oauth.properties로 넣은 앱. 그 파일 없이 빌드했으면 null이다. */
    private static @Nullable App bundled() {
        try (InputStream file = GoogleClient.class.getResourceAsStream("/oauth/google-oauth.properties")) {
            if (file == null) return null;
            Properties values = new Properties();
            values.load(file);
            String id = values.getProperty("clientId", "").strip();
            return id.isEmpty() ? null : new App(id, values.getProperty("clientSecret", "").strip());
        } catch (IOException e) {
            return null;
        }
    }

    /** 플러그인에 들어 있는 앱으로 로그인할 수 있다. */
    public boolean hasBundledApp() {
        return bundled != null;
    }

    public boolean configured() {
        return bundled != null || !ownId().isEmpty();
    }

    private static String ownId() {
        return AiSettings.getInstance().getState().googleClientId.strip();
    }

    /** 설정에 직접 등록한 앱이 있으면 그것을 쓴다. */
    private App app() throws IOException {
        String id = ownId();
        if (!id.isEmpty()) return new App(id, StringUtil.notNullize(LOGIN.get("client-secret", id)));
        if (bundled == null) throw new IOException(Texts.get("sheet.setup"));
        return bundled;
    }

    /** 설정에 직접 등록한 앱의 비밀번호. null이면 지운다. */
    public static void saveSecret(String id, @Nullable String secret) {
        LOGIN.set("client-secret", id, secret);
    }

    /** 앱을 바꾸면 앞의 앱으로 받은 로그인은 쓸 수 없다. */
    public boolean signedIn() {
        try {
            return LOGIN.get("refresh-token", app().id) != null;
        } catch (IOException e) {
            return false;
        }
    }

    public synchronized void signOut() {
        accessToken = null;
        LOGIN.set("refresh-token", "", null);
    }

    /** 브라우저에서 로그인하고 시트를 고르게 한 뒤 그 시트의 ID를 돌려준다. wanted가 있으면 그 시트를 고르도록 보여 준다. */
    public String pick(@Nullable String wanted, ProgressIndicator indicator) throws IOException {
        Map<String, String> picker = new LinkedHashMap<>();
        picker.put("trigger_onepick", "true");
        picker.put("mimetypes", "application/vnd.google-apps.spreadsheet");
        if (wanted != null) picker.put("file_ids", wanted);
        return authorize(picker, "sheet.browser.done", indicator);
    }

    /** 시트를 고르지 않고 로그인만 한다. 권한은 고른 시트에만 생기므로, 연결하려면 {@link #pick}이 필요하다. */
    public void signIn(ProgressIndicator indicator) throws IOException {
        authorize(Map.of(), "sheet.browser.signed.in", indicator);
    }

    /** picker가 비어 있으면 로그인만 하고 빈 문자열을 돌려준다. */
    private String authorize(Map<String, String> picker, String done, ProgressIndicator indicator) throws IOException {
        App app = app();
        String verifier = random(), state = random();
        CompletableFuture<Map<String, String>> answer = new CompletableFuture<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", exchange -> {
            Map<String, String> query = parse(exchange.getRequestURI().getRawQuery());
            // 다른 프로그램이나 웹 페이지가 보낸 요청은 state가 다르다
            boolean ours = state.equals(query.get("state"));
            byte[] page = ("<!DOCTYPE html><meta charset=utf-8><p>" + (ours ? Texts.get(done) : "")).getBytes(StandardCharsets.UTF_8);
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
            query.put("client_id", app.id);
            query.put("redirect_uri", redirect);
            query.put("response_type", "code");
            query.put("scope", SCOPE);
            query.put("access_type", "offline");
            query.put("prompt", "consent");
            query.putAll(picker);
            query.put("state", state);
            query.put("code_challenge", challenge(verifier));
            query.put("code_challenge_method", "S256");
            browser.accept(endpoints.auth + "?" + ApiRequest.form(query));

            Map<String, String> result = await(answer, indicator);
            if (result.containsKey("error")) throw new IOException(Texts.get("sheet.denied", result.get("error")));
            String picked = result.getOrDefault("picked_file_ids", "").split(",")[0];
            if (!picker.isEmpty() && picked.isEmpty() || !result.containsKey("code")) throw new IOException(Texts.get("sheet.not.picked"));
            JsonObject token = token(app, Map.of("grant_type", "authorization_code", "code", result.get("code"),
                    "code_verifier", verifier, "redirect_uri", redirect));
            if (token.has("refresh_token")) {
                LOGIN.set("refresh-token", app.id, token.get("refresh_token").getAsString());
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
        Response response = ApiRequest.send(builder, "Bearer " + accessToken(), body);
        if (response.status() == 200) return json(response);
        String detail = error(response);
        if (response.status() == 401) {
            synchronized (this) {
                accessToken = null;
            }
            throw new AccessRequiredException(Texts.get("sheet.expired"));
        }
        // 직접 고르지 않은 시트는 있어도 404로 답한다
        if (response.status() == 404) throw new AccessRequiredException(Texts.get("sheet.no.access"));
        throw new IOException(Texts.get("sheet.failed", detail));
    }

    private synchronized String accessToken() throws IOException {
        App app = app();
        if (accessToken != null && tokenOwner.equals(app.id) && System.currentTimeMillis() < expiresAt) return accessToken;
        String refresh = LOGIN.get("refresh-token", app.id);
        if (refresh == null) throw new AccessRequiredException(Texts.get("sheet.sign.in"));
        token(app, Map.of("grant_type", "refresh_token", "refresh_token", refresh));
        return accessToken;
    }

    private synchronized JsonObject token(App app, Map<String, String> grant) throws IOException {
        Map<String, String> form = new LinkedHashMap<>(grant);
        form.put("client_id", app.id);
        if (!app.secret.isBlank()) form.put("client_secret", app.secret);
        Response response = ApiRequest.send(HttpRequests.post(endpoints.token, "application/x-www-form-urlencoded"), null, ApiRequest.form(form));
        if (response.status() != 200) {
            String detail = error(response);
            if (detail.contains("invalid_grant")) {
                signOut();
                throw new AccessRequiredException(Texts.get("sheet.expired"));
            }
            throw new IOException(Texts.get("sheet.failed", detail));
        }
        JsonObject token = json(response);
        tokenOwner = app.id;
        accessToken = token.get("access_token").getAsString();
        // 요청하는 도중에 만료되지 않도록 1분 일찍 새로 받는다
        expiresAt = System.currentTimeMillis() + (token.get("expires_in").getAsLong() - 60) * 1000;
        return token;
    }

    private static JsonObject json(Response response) throws IOException {
        try {
            return response.json();
        } catch (IOException e) {
            throw new IOException(Texts.get("sheet.failed", e.getMessage()), e);
        }
    }

    /** 로그인 오류는 error가 문자열이고, 시트 오류는 error.message에 설명이 있다. */
    private static String error(Response response) {
        try {
            var error = JsonParser.parseString(response.body()).getAsJsonObject().get("error");
            return response.status() + " " + (error.isJsonObject() ? error.getAsJsonObject().get("message") : error).getAsString();
        } catch (RuntimeException e) {
            return String.valueOf(response.status());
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
