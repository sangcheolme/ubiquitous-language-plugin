package io.github.ubiquitous.source.notion;

import com.google.gson.JsonObject;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.util.net.JdkProxyProvider;
import com.intellij.util.net.ssl.CertificateManager;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.source.ApiRequest.Response;
import io.github.ubiquitous.source.GlossarySource.AccessRequiredException;
import io.github.ubiquitous.source.LoginStore;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** 노션에 API 토큰으로 요청한다. 네트워크를 기다리므로 모두 백그라운드에서 호출한다. */
@Service(Service.Level.APP)
public final class NotionClient implements Disposable {

    /** 다음 버전(2026-12-01)부터는 데이터베이스를 읽을 때 제목 외의 속성을 따로 요청해야 한다. */
    private static final String VERSION = "2026-03-11";
    private static final int TRIES = 6;
    private static final LoginStore LOGIN = new LoginStore("Notion");

    private @Nullable HttpClient client;
    private String root = "https://api.notion.com/v1/";

    public static NotionClient getInstance() {
        return ApplicationManager.getApplication().getService(NotionClient.class);
    }

    public void replaceForTest(String root) {
        this.root = root;
    }

    public boolean signedIn() {
        return LOGIN.get("token", "") != null;
    }

    public void signOut() {
        LOGIN.set("token", "", null);
    }

    /** 토큰을 써 보고 맞으면 저장한다. */
    void signIn(String token) throws IOException {
        check(send("GET", "users/me", null, token));
        LOGIN.set("token", "", token);
    }

    JsonObject get(String path) throws IOException {
        return check(send("GET", path, null, token())).json();
    }

    JsonObject post(String path, JsonObject body) throws IOException {
        return check(send("POST", path, body, token())).json();
    }

    void patch(String path, JsonObject body) throws IOException {
        check(send("PATCH", path, body, token()));
    }

    private static String token() throws IOException {
        String token = LOGIN.get("token", "");
        if (token == null) throw new AccessRequiredException(Texts.get("notion.sign.in"));
        return token;
    }

    /** 요청이 많다고 거절하면 노션이 알려 준 만큼 기다렸다가 다시 보낸다. 이때 거절한 요청은 처리되지 않았다. */
    private Response send(String method, String path, @Nullable JsonObject body, String token) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(root + path)).timeout(Duration.ofMinutes(1))
                .header("Authorization", "Bearer " + token).header("Notion-Version", VERSION).header("Content-Type", "application/json; charset=utf-8")
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body.toString())).build();
        for (int i = 1; ; i++) {
            HttpResponse<String> response;
            try {
                response = client().send(request, BodyHandlers.ofString());
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            if (response.statusCode() != 429 && response.statusCode() != 529 || i == TRIES) return new Response(response.statusCode(), response.body());
            sleep((int) Math.clamp(response.headers().firstValueAsLong("Retry-After").orElse(1), 1, 60));
        }
    }

    /** IDE의 HttpRequests는 PATCH를 POST로 바꿔 보내는데 노션이 받는지 알 수 없다. 프록시와 인증서 설정은 IDE를 따른다. */
    private synchronized HttpClient client() {
        if (client == null) {
            client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER)
                    .proxy(JdkProxyProvider.getInstance().getProxySelector()).authenticator(JdkProxyProvider.getInstance().getAuthenticator())
                    .sslContext(CertificateManager.getInstance().getSslContext()).build();
        }
        return client;
    }

    @Override
    public synchronized void dispose() {
        if (client != null) client.shutdownNow();
        client = null;
    }

    private static void sleep(int seconds) throws IOException {
        for (int i = 0; i < seconds * 5; i++) {
            ProgressManager.checkCanceled();
            try {
                TimeUnit.MILLISECONDS.sleep(200);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }
    }

    private static Response check(Response response) throws IOException {
        return switch (response.status()) {
            case 200 -> response;
            case 401 -> throw new AccessRequiredException(Texts.get("notion.rejected"));
            // 공유하지 않은 데이터베이스도 없는 것처럼 404로 답한다
            case 403, 404 -> throw new AccessRequiredException(Texts.get("notion.no.access"));
            default -> throw new IOException(Texts.get("notion.failed", detail(response)));
        };
    }

    private static String detail(Response response) {
        try {
            return response.status() + " " + response.json().get("message").getAsString();
        } catch (IOException | RuntimeException e) {
            return String.valueOf(response.status());
        }
    }
}
