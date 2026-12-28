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

/** Sends requests to Notion with an API token. Everything waits for the network, so call it in the background. */
@Service(Service.Level.APP)
public final class NotionClient implements Disposable {

    /**
     * From the next version (2026-12-01), properties other than the title must be requested separately when reading a
     * database.
     */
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

    /**
     * One Notion bot user. Every token has its own bot. {@code databases} are the ids of the databases opened with this
     * token.
     */
    record Login(String id, String label, String token, List<String> databases) {
    }

    /** Uses the same token while reading and editing one database. */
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
        // 0.19.0 kept a single token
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
     * Tries the token and stores it if it works. With {@code database}, stores it only if it can open that database,
     * which is opened with this token from then on.
     */
    void signIn(String token, @Nullable String database) throws IOException {
        JsonObject user = check(send("GET", "users/me", null, token)).json();
        if (database != null) check(send("GET", "databases/" + database, null, token));
        String id = user.get("id").getAsString();
        JsonObject bot = user.has("bot") ? user.getAsJsonObject("bot") : new JsonObject();
        String label = Stream.of(bot.get("workspace_name"), user.get("name")).filter(name -> name != null && !name.isJsonNull())
                .map(JsonElement::getAsString).filter(name -> !name.isBlank()).distinct().collect(Collectors.joining(" / "));
        synchronized (this) {
            List<String> databases = logins().stream().filter(login -> login.id.equals(id)).findFirst().map(Login::databases)
                    .orElse(List.of());
            List<Login> logins = new ArrayList<>(logins());
            logins.removeIf(login -> login.id.equals(id) || login.token.equals(token));
            logins.add(new Login(id, label.isEmpty() ? id : label, token, databases));
            save(logins);
            if (database == null) return;
            // Logins used only for this database are being replaced because they expired or lack access, so remove them
            save(logins().stream().filter(login -> login.id.equals(id) || !login.databases.equals(List.of(key(database)))).toList());
            remember(database, id);
        }
    }

    /** Sets the token that opens a database. */
    private synchronized void remember(String database, String id) {
        save(logins().stream().map(login -> {
            List<String> databases = new ArrayList<>(login.databases);
            databases.remove(key(database));
            if (login.id.equals(id)) databases.add(key(database));
            return new Login(login.id, login.label, login.token, databases);
        }).toList());
    }

    /** Depending on where the address was copied, the id may contain hyphens. */
    private static String key(String database) {
        return database.replace("-", "");
    }

    /**
     * Tries the token that opened this database before, then the others, newest login first, and remembers the one that
     * works. If none does, throws the error of the first one tried.
     */
    Session open(String database) throws IOException {
        List<Login> logins = new ArrayList<>(logins().reversed());
        Predicate<Login> remembered = login -> login.databases.contains(key(database));
        logins.sort(Comparator.comparing(login -> !remembered.test(login)));
        // With no other token to try, skip the check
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

    /**
     * When Notion rejects a request because there are too many, waits as long as it says and sends it again. A rejected
     * request was not processed.
     */
    private Response send(String method, String path, @Nullable JsonObject body, String token) throws IOException {
        HttpRequest request = authorized(URI.create(root + path), token).timeout(Duration.ofMinutes(1)).header("Notion-Version", VERSION)
                .header("Content-Type", "application/json; charset=utf-8")
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body.toString())).build();
        for (int i = 1; ; i++) {
            HttpResponse<String> response;
            try {
                response = client().send(request, BodyHandlers.ofString());
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            if (response.statusCode() != 429 && response.statusCode() != 529 || i == TRIES)
                return new Response(response.statusCode(), response.body());
            sleep((int) Math.clamp(response.headers().firstValueAsLong("Retry-After").orElse(1), 1, 60));
        }
    }

    /**
     * If the header contains invalid characters, Java's error message includes the token, so a new error is thrown
     * without the cause.
     */
    private static HttpRequest.Builder authorized(URI address, String token) throws AccessRequiredException {
        try {
            return HttpRequest.newBuilder(address).header("Authorization", "Bearer " + token);
        } catch (IllegalArgumentException e) {
            throw new AccessRequiredException(Texts.get("notion.rejected"));
        }
    }

    /**
     * The IDE's HttpRequests sends PATCH as POST, and it is unknown whether Notion accepts that. Proxy and certificate
     * settings follow the IDE.
     */
    private synchronized HttpClient client() {
        if (client == null) {
            client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER)
                    .proxy(JdkProxyProvider.getInstance().getProxySelector())
                    .authenticator(JdkProxyProvider.getInstance().getAuthenticator())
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
            // A database that was not shared also answers 404, like a missing one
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
