package io.github.ubiquitous.source.confluence;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.util.io.HttpRequests;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.source.ApiRequest;
import io.github.ubiquitous.source.ApiRequest.Response;
import io.github.ubiquitous.source.GlossarySource.AccessRequiredException;
import io.github.ubiquitous.source.LoginStore;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Sends requests to Confluence Cloud with an API token. Everything waits for the network, so call it in the background.
 */
@Service(Service.Level.APP)
public final class ConfluenceClient {

    /**
     * {@code site} is an address such as team.atlassian.net, and {@code api} the request address for this kind of
     * token.
     */
    record Login(String site, String email, String token, String api) {
        String authorization() {
            return "Basic " + Base64.getEncoder().encodeToString((email + ":" + token).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static final LoginStore LOGIN = new LoginStore("Confluence");

    private String root = "https://";

    public static ConfluenceClient getInstance() {
        return ApplicationManager.getApplication().getService(ConfluenceClient.class);
    }

    /** Puts the address of a fake server before every address in tests. */
    public void replaceForTest(String root) {
        this.root = root;
    }

    /** One login is kept per site. */
    synchronized List<Login> logins() {
        List<Login> logins = LOGIN.all(Login[].class);
        // 0.19.0 kept the login of a single site
        String old = logins.isEmpty() ? LOGIN.get("login", "") : null;
        try {
            return old == null ? logins : List.of(new Gson().fromJson(old, Login.class));
        } catch (JsonParseException e) {
            return List.of();
        }
    }

    @Nullable Login login(String site) {
        return logins().stream().filter(login -> login.site.equals(site)).findFirst().orElse(null);
    }

    void signOut(String site) {
        replace(site, null);
    }

    private synchronized void replace(String site, @Nullable Login login) {
        List<Login> logins = new ArrayList<>(logins());
        logins.removeIf(other -> other.site.equals(site));
        if (login != null) logins.add(login);
        LOGIN.setAll(logins);
        LOGIN.set("login", "", null);
    }

    /** Tries the token and stores it if it works. */
    void signIn(String site, String email, String token) throws IOException {
        Login login = new Login(site, email, token, site);
        Response response = checkToken(login);
        if (response == null) {
            // Tokens with scopes are not accepted at the site address, only here
            Response tenant = ApiRequest.send(HttpRequests.request(root + site + "/_edge/tenant_info"), null, null);
            if (tenant.status() == 200 && tenant.json().has("cloudId")) {
                login = new Login(site, email, token, "api.atlassian.com/ex/confluence/"
                        + ApiRequest.encode(tenant.json().get("cloudId").getAsString()));
                response = checkToken(login);
            }
        }
        if (response == null) throw new AccessRequiredException(Texts.get("confluence.rejected"));
        if (response.status() != 200) throw failed(response);
        replace(site, login);
    }

    /**
     * Null when the token is rejected. Public sites do not reject a wrong token but answer as an anonymous user, so the
     * user is checked too. A token with scopes may lack permission to read the user, so it is rejected only when the
     * answer is anonymous.
     */
    private @Nullable Response checkToken(Login login) throws IOException {
        Response response = request(login, "pages?limit=1");
        if (response.status() == 401 || response.status() == 403) return null;
        Response user = ApiRequest.send(HttpRequests.request(root + login.api + "/wiki/rest/api/user/current"), login.authorization(),
                null);
        return user.status() == 200 && user.json().has("type") && user.json().get("type").getAsString().equals("anonymous")
                ? null : response;
    }

    /** The page with its body in the storage format. */
    JsonObject page(String site, String id) throws IOException {
        JsonObject page = check(request(required(site), "pages/" + id + "?body-format=storage")).json();
        if (!page.get("status").getAsString().equals("current")) throw new AccessRequiredException(Texts.get("confluence.no.access"));
        return page;
    }

    /** If someone edited the page after it was read, the version does not match and nothing is saved. */
    void save(String site, JsonObject page, String storage) throws IOException {
        JsonObject body = new JsonObject(), version = new JsonObject(), update = new JsonObject();
        body.addProperty("representation", "storage");
        body.addProperty("value", storage);
        version.addProperty("number", page.getAsJsonObject("version").get("number").getAsInt() + 1);
        version.addProperty("message", "Ubiquitous Language");
        update.add("id", page.get("id"));
        update.addProperty("status", "current");
        update.add("title", page.get("title"));
        update.add("body", body);
        update.add("version", version);
        Login login = required(site);
        check(ApiRequest.send(HttpRequests.put(url(login, "pages/" + page.get("id").getAsString()), "application/json; charset=utf-8"),
                login.authorization(), update.toString()));
    }

    /**
     * Only sends requests to a site the user signed in to, so that an address in the glossary file cannot send a token
     * to another site.
     */
    private Login required(String site) throws IOException {
        Login login = login(site);
        if (login == null) throw new AccessRequiredException(Texts.get("confluence.sign.in", site));
        return login;
    }

    private Response request(Login login, String path) throws IOException {
        return ApiRequest.send(HttpRequests.request(url(login, path)), login.authorization(), null);
    }

    private String url(Login login, String path) {
        return root + login.api + "/wiki/api/v2/" + path;
    }

    private static Response check(Response response) throws IOException {
        return switch (response.status()) {
            case 200 -> response;
            case 401 -> throw new AccessRequiredException(Texts.get("confluence.expired"));
            // A page without access also answers 404, like a missing one
            case 404 -> throw new AccessRequiredException(Texts.get("confluence.no.access"));
            case 409 -> throw new IOException(Texts.get("confluence.conflict", detail(response)));
            default -> throw failed(response);
        };
    }

    private static IOException failed(Response response) {
        return new IOException(Texts.get("confluence.failed", detail(response)));
    }

    private static String detail(Response response) {
        try {
            JsonObject error = response.json().getAsJsonArray("errors").get(0).getAsJsonObject();
            return response.status() + " " + error.get("title").getAsString();
        } catch (IOException | RuntimeException e) {
            return String.valueOf(response.status());
        }
    }
}
