package io.github.ubiquitous.source.google;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.util.io.HttpRequests;
import com.intellij.util.io.RequestBuilder;
import com.sun.net.httpserver.HttpServer;
import io.github.ubiquitous.Texts;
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
 * Google sign-in and requests. Uses the drive.file scope, which covers only sheets the user chose in Google's file
 * picker. Everything waits for the network, so call it in the background.
 */
@Service(Service.Level.APP)
public final class GoogleClient {

    public record Endpoints(String auth, String token, String sheets) {
    }

    /**
     * The app registered with Google. Google does not treat the secret of a desktop app as confidential, but it must be
     * sent when signing in.
     */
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
    /** The id of the app that received {@link #accessToken}. */
    private String tokenOwner = "";
    private long expiresAt;

    public static GoogleClient getInstance() {
        return ApplicationManager.getApplication().getService(GoogleClient.class);
    }

    /** Uses a fake server and browser in tests. */
    public void replaceForTest(Endpoints endpoints, Consumer<String> browser) {
        this.endpoints = endpoints;
        this.browser = browser;
        accessToken = null;
    }

    public void bundleForTest(@Nullable App app) {
        bundled = app;
    }

    /** The app from google-oauth.properties at build time, or null when built without that file. */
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

    boolean hasApp() {
        return bundled != null;
    }

    private App app() throws IOException {
        if (bundled == null) throw new IOException(Texts.get("sheet.setup"));
        return bundled;
    }

    /** A build with another app cannot use logins received by the previous one. */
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

    /**
     * Signs in and lets the user choose a sheet in the browser, then returns its id. With {@code wanted}, that sheet is
     * offered.
     */
    public String pick(@Nullable String wanted, ProgressIndicator indicator) throws IOException {
        Map<String, String> picker = new LinkedHashMap<>();
        picker.put("trigger_onepick", "true");
        picker.put("mimetypes", "application/vnd.google-apps.spreadsheet");
        if (wanted != null) picker.put("file_ids", wanted);
        return authorize(picker, "sheet.browser.done", indicator);
    }

    /**
     * Signs in without choosing a sheet. Access is granted only to chosen sheets, so linking still needs {@link #pick}.
     */
    public void signIn(ProgressIndicator indicator) throws IOException {
        authorize(Map.of(), "sheet.browser.signed.in", indicator);
    }

    /** With an empty {@code picker}, only signs in and returns an empty string. */
    private String authorize(Map<String, String> picker, String done, ProgressIndicator indicator) throws IOException {
        App app = app();
        String verifier = random(), state = random();
        CompletableFuture<Map<String, String>> answer = new CompletableFuture<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", exchange -> {
            Map<String, String> query = parse(exchange.getRequestURI().getRawQuery());
            // Requests from other programs or web pages have a different state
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

    private static Map<String, String> await(CompletableFuture<Map<String, String>> answer,
            ProgressIndicator indicator) throws IOException {
        for (long end = System.nanoTime() + TimeUnit.MINUTES.toNanos(SIGN_IN_MINUTES); System.nanoTime() < end; ) {
            indicator.checkCanceled();
            try {
                return answer.get(200, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                // Check for cancellation and keep waiting
            } catch (InterruptedException | ExecutionException e) {
                throw new IOException(e);
            }
        }
        throw new IOException(Texts.get("sheet.timeout"));
    }

    /** Sends a request to the Sheets API. {@code path} starts with the spreadsheet id. */
    JsonObject get(String path) throws IOException {
        return send(HttpRequests.request(endpoints.sheets + "/" + path), null);
    }

    JsonObject post(String path, JsonObject body) throws IOException {
        return send(HttpRequests.post(endpoints.sheets + "/" + path, "application/json; charset=utf-8"), body.toString());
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
        // A sheet the user did not choose answers 404 even if it exists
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
        Response response = ApiRequest.send(HttpRequests.post(endpoints.token, "application/x-www-form-urlencoded"), null,
                ApiRequest.form(form));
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
        // Renew one minute early so that it does not expire during a request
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

    /** For sign-in errors {@code error} is a string; for sheet errors {@code error.message} has the description. */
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
