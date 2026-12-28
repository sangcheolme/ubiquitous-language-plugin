package io.github.ubiquitous.source.notion;

import com.google.gson.JsonElement;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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

    /** 노션의 봇 사용자 하나. 토큰마다 봇이 하나씩 있다. databases는 이 토큰으로 열 데이터베이스의 번호다. */
    record Login(String id, String label, String token, List<String> databases) {
    }

    /** 한 데이터베이스를 읽고 고치는 동안 같은 토큰을 쓴다. */
    final class Session {
        private final String token;

        private Session(String token) {
            this.token = token;
        }

        JsonObject get(String path) throws IOException {
            return check(send("GET", path, null, token)).json();
        }

        JsonObject post(String path, JsonObject body) throws IOException {
            return check(send("POST", path, body, token)).json();
        }

        void patch(String path, JsonObject body) throws IOException {
            check(send("PATCH", path, body, token));
        }
    }

    synchronized List<Login> logins() {
        List<Login> logins = LOGIN.all(Login[].class);
        // 0.19.0은 토큰 하나만 보관했다
        String old = logins.isEmpty() ? LOGIN.get("token", "") : null;
        return old == null ? logins : List.of(new Login("", Texts.get("settings.signed.in"), old, List.of()));
    }

    private synchronized void save(List<Login> logins) {
        LOGIN.setAll(logins);
        LOGIN.set("token", "", null);
    }

    synchronized void signOut(String id) {
        save(logins().stream().filter(login -> !login.id.equals(id)).toList());
    }

    /**
     * 토큰을 써 보고 맞으면 저장한다. database가 있으면 그 데이터베이스를 열 수 있을 때만 저장하고, 앞으로 이 토큰으로 연다.
     */
    void signIn(String token, @Nullable String database) throws IOException {
        JsonObject user = check(send("GET", "users/me", null, token)).json();
        if (database != null) check(send("GET", "databases/" + database, null, token));
        String id = user.get("id").getAsString();
        JsonObject bot = user.has("bot") ? user.getAsJsonObject("bot") : new JsonObject();
        String label = Stream.of(bot.get("workspace_name"), user.get("name")).filter(name -> name != null && !name.isJsonNull())
                .map(JsonElement::getAsString).filter(name -> !name.isBlank()).distinct().collect(Collectors.joining(" / "));
        synchronized (this) {
            List<String> databases = logins().stream().filter(login -> login.id.equals(id)).findFirst().map(Login::databases).orElse(List.of());
            List<Login> logins = new ArrayList<>(logins());
            logins.removeIf(login -> login.id.equals(id) || login.token.equals(token));
            logins.add(new Login(id, label.isEmpty() ? id : label, token, databases));
            save(logins);
            if (database == null) return;
            // 이 데이터베이스만 열던 로그인은 만료되었거나 권한이 없어서 바꾸는 것이므로 지운다
            save(logins().stream().filter(login -> login.id.equals(id) || !login.databases.equals(List.of(key(database)))).toList());
            remember(database, id);
        }
    }

    /** 데이터베이스를 여는 토큰을 정한다. */
    private synchronized void remember(String database, String id) {
        save(logins().stream().map(login -> {
            List<String> databases = new ArrayList<>(login.databases);
            databases.remove(key(database));
            if (login.id.equals(id)) databases.add(key(database));
            return new Login(login.id, login.label, login.token, databases);
        }).toList());
    }

    /** 주소를 복사한 곳에 따라 번호에 -가 있기도 하다. */
    private static String key(String database) {
        return database.replace("-", "");
    }

    /**
     * 전에 이 데이터베이스를 연 토큰을 먼저 쓰고, 거절되면 나중에 로그인한 것부터 열어 본다. 열리는 것을 기억한다.
     * 하나도 열리지 않으면 처음에 써 본 토큰의 오류를 던진다.
     */
    Session open(String database) throws IOException {
        List<Login> logins = new ArrayList<>(logins().reversed());
        Predicate<Login> remembered = login -> login.databases.contains(key(database));
        logins.sort(Comparator.comparing(login -> !remembered.test(login)));
        // 바꿔 볼 토큰이 없으면 미리 확인하지 않는다
        if (logins.size() == 1 && remembered.test(logins.getFirst())) return new Session(logins.getFirst().token);
        AccessRequiredException rejected = null;
        for (Login login : logins) {
            try {
                check(send("GET", "databases/" + database, null, login.token));
            } catch (AccessRequiredException e) {
                if (rejected == null) rejected = e;
                continue;
            }
            if (!remembered.test(login)) remember(database, login.id);
            return new Session(login.token);
        }
        throw rejected != null ? rejected : new AccessRequiredException(Texts.get("notion.sign.in"));
    }

    /** 요청이 많다고 거절하면 노션이 알려 준 만큼 기다렸다가 다시 보낸다. 이때 거절한 요청은 처리되지 않았다. */
    private Response send(String method, String path, @Nullable JsonObject body, String token) throws IOException {
        HttpRequest request = authorized(URI.create(root + path), token).timeout(Duration.ofMinutes(1)).header("Notion-Version", VERSION).header("Content-Type", "application/json; charset=utf-8")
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

    /** 헤더에 넣을 수 없는 글자가 있으면 Java의 오류 문구에 토큰이 그대로 나오므로, 원인을 이어 붙이지 않고 새 오류를 낸다. */
    private static HttpRequest.Builder authorized(URI address, String token) throws AccessRequiredException {
        try {
            return HttpRequest.newBuilder(address).header("Authorization", "Bearer " + token);
        } catch (IllegalArgumentException e) {
            throw new AccessRequiredException(Texts.get("notion.rejected"));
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
