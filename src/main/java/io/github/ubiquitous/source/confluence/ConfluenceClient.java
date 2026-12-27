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

/** Confluence Cloud에 API 토큰으로 요청한다. 네트워크를 기다리므로 모두 백그라운드에서 호출한다. */
@Service(Service.Level.APP)
public final class ConfluenceClient {

    /** site는 team.atlassian.net 같은 주소이고, api는 토큰의 종류에 맞는 요청 주소다. */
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

    /** 테스트에서 모든 주소 앞에 가짜 서버의 주소를 붙인다. */
    public void replaceForTest(String root) {
        this.root = root;
    }

    /** 로그인은 사이트마다 하나씩 보관한다. */
    synchronized List<Login> logins() {
        List<Login> logins = LOGIN.all(Login[].class);
        // 0.19.0은 한 사이트의 로그인만 보관했다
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

    /** 토큰을 써 보고 맞으면 저장한다. */
    void signIn(String site, String email, String token) throws IOException {
        Login login = new Login(site, email, token, site);
        Response response = checkToken(login);
        if (response == null) {
            // 권한 범위를 정해 만든 토큰은 사이트 주소에서 받지 않고 이 주소에서만 받는다
            Response tenant = ApiRequest.send(HttpRequests.request(root + site + "/_edge/tenant_info"), null, null);
            if (tenant.status() == 200 && tenant.json().has("cloudId")) {
                login = new Login(site, email, token, "api.atlassian.com/ex/confluence/" + ApiRequest.encode(tenant.json().get("cloudId").getAsString()));
                response = checkToken(login);
            }
        }
        if (response == null) throw new AccessRequiredException(Texts.get("confluence.rejected"));
        if (response.status() != 200) throw failed(response);
        replace(site, login);
    }

    /**
     * 토큰을 받지 않으면 null. 누구나 볼 수 있는 사이트는 틀린 토큰도 거절하지 않고 익명 사용자로 답하므로 누구인지도 확인한다.
     * 권한 범위를 정한 토큰은 사용자를 읽을 권한이 없을 수 있어, 익명이라고 답할 때만 거절한다.
     */
    private @Nullable Response checkToken(Login login) throws IOException {
        Response response = request(login, "pages?limit=1");
        if (response.status() == 401 || response.status() == 403) return null;
        Response user = ApiRequest.send(HttpRequests.request(root + login.api + "/wiki/rest/api/user/current"), login.authorization(), null);
        return user.status() == 200 && user.json().has("type") && user.json().get("type").getAsString().equals("anonymous") ? null : response;
    }

    /** 저장 형식의 본문을 포함한 페이지. */
    JsonObject page(String site, String id) throws IOException {
        JsonObject page = check(request(required(site), "pages/" + id + "?body-format=storage")).json();
        if (!page.get("status").getAsString().equals("current")) throw new AccessRequiredException(Texts.get("confluence.no.access"));
        return page;
    }

    /** 읽은 뒤에 다른 사람이 페이지를 고쳤으면 버전이 맞지 않아 저장되지 않는다. */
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

    /** 용어 사전 파일에 적힌 주소로 다른 사이트의 토큰을 보내지 않도록, 로그인한 사이트일 때만 요청한다. */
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
            // 권한이 없는 페이지도 없는 페이지처럼 404로 답한다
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
