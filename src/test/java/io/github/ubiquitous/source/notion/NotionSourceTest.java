package io.github.ubiquitous.source.notion;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.ui.TestInputDialog;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.sun.net.httpserver.HttpServer;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.source.LoginStore;
import io.github.ubiquitous.source.SignInDialog;
import io.github.ubiquitous.source.SourceSync;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.HashMap;
import java.util.Map;

/** 노션을 흉내 내는 서버로 로그인부터 행 저장까지 확인한다. 실제 계정은 쓰지 않는다. */
public class NotionSourceTest extends BasePlatformTestCase {

    private static final String DATABASE = "195de9221179449fab8075a27c979105";
    private static final String LOCATION = DATABASE + "/ds-1";

    private final List<String> requests = new ArrayList<>(), messages = new ArrayList<>(), warnings = new ArrayList<>();
    private final JsonObject schema = JsonParser.parseString("""
            {"설명":{"type":"rich_text"},"고친 시각":{"type":"last_edited_time"},"담당":{"type":"people"},"분류":{"type":"select"},"코드":{"type":"rich_text"},"이름":{"type":"title"}}""").getAsJsonObject();
    private final List<JsonObject> pages = new ArrayList<>();
    private HttpServer server;
    private int next = 9, busy;
    /** 이 번째 저장 요청부터 실패한다. */
    private int failFrom = Integer.MAX_VALUE, failTo = Integer.MAX_VALUE, writes;
    private boolean incomplete;
    /** 토큰과 그 봇의 번호. allowed만 데이터베이스를 열 수 있다. */
    private final Map<String, String> bots = new HashMap<>(Map.of("T", "company", "P", "home"));
    private final List<String> used = new ArrayList<>();
    private String allowed = "T";

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // 만든 시각이 같으면 ID의 순서로 읽는다
        page("b", "강의", "Course", "", null);
        page("a", "회원", "Member", "가입한 사람", "개념");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().toString(), method = exchange.getRequestMethod();
            String text = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int status = 200;
            String answer;
            synchronized (requests) {
                requests.add(method + " " + path);
                String token = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")).replace("Bearer ", "");
                used.add(token);
                if (path.equals("/users/me") && bots.containsKey(token)) {
                    answer = "{\"id\":\"" + bots.get(token) + "\",\"name\":\"용어\",\"bot\":{\"workspace_name\":\"" + bots.get(token) + " 팀\"}}";
                } else if (bots.containsKey(token) && !token.equals(allowed)) {
                    status = 404;
                    answer = "{}";
                } else if (!token.equals(allowed)) {
                    status = 401;
                    answer = "{\"message\":\"API token is invalid.\"}";
                } else if (busy > 0) {
                    busy--;
                    status = 429;
                    exchange.getResponseHeaders().set("Retry-After", "1");
                    answer = "{}";
                } else {
                    assertEquals("2026-03-11", exchange.getRequestHeaders().getFirst("Notion-Version"));
                    try {
                        answer = answer(method, path, text.isEmpty() ? null : JsonParser.parseString(text).getAsJsonObject());
                    } catch (IllegalStateException e) {
                        status = Integer.parseInt(e.getMessage());
                        answer = "{\"message\":\"막힘\"}";
                    }
                }
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        signOut();
        NotionClient.getInstance().replaceForTest("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        TestDialogManager.setTestInputDialog(message -> "https://www.notion.so/team/Terms-" + DATABASE + "?v=00000000000000000000000000000000");
        TestDialogManager.setTestDialog(message -> {
            messages.add(message);
            return Messages.OK;
        });
        answer("T");
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(Notification notification) {
                warnings.add(notification.getContent());
            }
        });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            server.stop(0);
            SignInDialog.answerForTest(null);
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
            TestDialogManager.setTestInputDialog(TestInputDialog.DEFAULT);
            signOut();
            NotionClient.getInstance().replaceForTest("https://api.notion.com/v1/");
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    private static void signOut() {
        NotionSource source = new NotionSource();
        source.logins().keySet().forEach(source::signOut);
    }

    private void answer(String... tokens) {
        List<String> left = new ArrayList<>(List.of(tokens));
        SignInDialog.answerForTest(fields -> left.isEmpty() ? null : List.of(left.removeFirst()));
    }

    private JsonObject page(String id, String word, String code, String description, String type) {
        JsonObject page = new JsonObject(), values = new JsonObject();
        page.addProperty("id", id);
        page.addProperty("created_time", "2026-12-28T01:00:00.000Z");
        page.addProperty("in_trash", false);
        page.add("properties", values);
        for (String name : schema.keySet()) values.add(name, empty(name));
        put(values, "이름", NotionProperty.wrap("title", new NotionProperty("", "title").value(word).get("title")));
        put(values, "코드", new NotionProperty("", "rich_text").value(code));
        put(values, "설명", new NotionProperty("", "rich_text").value(description));
        put(values, "분류", new NotionProperty("", "select").value(type == null ? "" : type));
        pages.add(page);
        return page;
    }

    private JsonObject empty(String name) {
        String type = schema.getAsJsonObject(name).get("type").getAsString();
        JsonObject value = JsonParser.parseString(switch (type) {
            case "title", "rich_text" -> "{\"" + type + "\":[]}";
            case "people" -> "{\"people\":[{\"name\":\"운영자\"},{\"name\":null}]}";
            case "last_edited_time" -> "{\"last_edited_time\":\"2026-12-28T01:00:00.000Z\"}";
            default -> "{\"" + type + "\":null}";
        }).getAsJsonObject();
        value.addProperty("type", type);
        return value;
    }

    /** 노션처럼 저장한 글에 plain_text를 붙인다. */
    private void put(JsonObject values, String name, JsonObject written) {
        if (!schema.has(name)) throw new IllegalStateException("400");
        String type = schema.getAsJsonObject(name).get("type").getAsString();
        if (written.size() != 1 || !written.has(type)) throw new IllegalStateException("400");
        JsonObject value = written.deepCopy();
        value.addProperty("type", type);
        if (value.get(type) instanceof JsonArray parts && !type.equals("people")) {
            for (JsonElement part : parts) {
                String content = part.getAsJsonObject().getAsJsonObject("text").get("content").getAsString();
                if (content.length() > 2000) throw new IllegalStateException("400");
                part.getAsJsonObject().addProperty("plain_text", content);
            }
        }
        values.add(name, value);
    }

    private String answer(String method, String path, JsonObject body) {
        if (path.equals("/users/me")) return "{}";
        if (path.equals("/databases/" + DATABASE)) return "{\"data_sources\":[{\"id\":\"ds-1\",\"name\":\"용어\"}]}";
        if (path.equals("/data_sources/ds-1") && method.equals("GET")) return NotionProperty.wrap("properties", schema).toString();
        if (path.equals("/data_sources/ds-1/query")) {
            List<JsonObject> found = pages.stream().filter(page -> !page.get("in_trash").getAsBoolean()).toList();
            // 한 번에 하나씩만 돌려준다
            int start = body.has("start_cursor") ? body.get("start_cursor").getAsInt() : 0;
            JsonObject answer = new JsonObject();
            JsonArray results = new JsonArray();
            if (start < found.size()) results.add(found.get(start));
            answer.add("results", results);
            answer.addProperty("has_more", start + 1 < found.size());
            answer.addProperty("next_cursor", String.valueOf(start + 1));
            answer.add("request_status", JsonParser.parseString(incomplete ? "{\"type\":\"incomplete\"}" : "{\"type\":\"complete\"}"));
            return answer.toString();
        }
        assertEquals(path, path.equals("/pages") ? "POST" : "PATCH", method);
        writes++;
        if (writes >= failFrom && writes <= failTo) throw new IllegalStateException("500");
        if (path.equals("/data_sources/ds-1")) {
            for (String name : body.getAsJsonObject("properties").keySet()) {
                schema.add(name, NotionProperty.wrap("type", new com.google.gson.JsonPrimitive("rich_text")));
                pages.forEach(page -> page.getAsJsonObject("properties").add(name, empty(name)));
            }
            return "{}";
        }
        if (path.equals("/pages")) {
            assertEquals("{\"type\":\"data_source_id\",\"data_source_id\":\"ds-1\"}", body.get("parent").toString());
            JsonObject page = page("p" + next--, "", "", "", null);
            body.getAsJsonObject("properties").entrySet().forEach(entry -> put(page.getAsJsonObject("properties"), entry.getKey(), entry.getValue().getAsJsonObject()));
            return page.toString();
        }
        JsonObject page = pages.stream().filter(other -> path.equals("/pages/" + other.get("id").getAsString())).findFirst().orElseThrow();
        if (body.has("in_trash")) page.add("in_trash", body.get("in_trash"));
        if (body.has("properties")) body.getAsJsonObject("properties").entrySet()
                .forEach(entry -> put(page.getAsJsonObject("properties"), entry.getKey(), entry.getValue().getAsJsonObject()));
        return page.toString();
    }

    private GlossaryService service() {
        return GlossaryService.getInstance(getProject());
    }

    private VirtualFile connected() {
        VirtualFile file = myFixture.addFileToProject("glossary.md", "# 용어 사전\n").getVirtualFile();
        SourceSync.connect(getProject(), new NotionSource());
        assertNotNull(messages.toString(), service().link());
        requests.clear();
        writes = 0;
        return file;
    }

    private List<String> live() {
        return pages.stream().filter(page -> !page.get("in_trash").getAsBoolean()).map(page -> page.getAsJsonObject("properties"))
                .map(values -> NotionProperty.text(values.getAsJsonObject("이름")) + "=" + NotionProperty.text(values.getAsJsonObject("코드"))).toList();
    }

    public void test데이터베이스를_연결하면_표로_가져온다() throws Exception {
        String text = VfsUtilCore.loadText(connected());
        assertTrue(text, text.contains("source=notion location=" + LOCATION + " hash="));
        assertTrue(text, text.contains("(https://www.notion.so/" + DATABASE + ")"));
        // 제목 열을 용어로 읽고, 고칠 때마다 바뀌는 열은 가져오지 않는다
        assertTrue(text, text.contains("""
                | 이름 (term) | 코드 | 설명 | 분류 | 담당 |
                | --- | --- | --- | --- | --- |
                | 회원 | Member | 가입한 사람 | 개념 | 운영자 |
                | 강의 | Course |  |  | 운영자 |
                """.strip()));
        assertEquals(List.of("회원", "강의"), service().terms().stream().map(Term::word).toList());
        assertEquals(List.of(), messages);
    }

    public void test창에서_고치면_행마다_저장한다() throws Exception {
        connected();
        service().update(service().terms().getLast(), Map.of("@code", "Lecture", "@description", "가".repeat(1999) + "😀나", "@type", "개념"));
        assertEquals(1, requests.stream().filter(request -> request.startsWith("PATCH")).count());
        Term lecture = service().terms().getLast();
        assertEquals("Lecture", lecture.code());
        assertEquals("개념", lecture.get("@type"));
        assertTrue(lecture.description().endsWith("😀나"));

        // 노션에서 정한 순서가 달라도 잘못 저장됐다고 알리지 않는다
        service().merge(Map.of(), List.of(new Term("쿠폰", "Coupon", ""), new Term("후기", "Review", "평가", -1, Map.of("비고", "새 열"))));
        assertEquals(List.of("강의=Lecture", "회원=Member", "쿠폰=Coupon", "후기=Review"), live());
        assertEquals("새 열", service().terms().stream().filter(term -> term.word().equals("후기")).findFirst().orElseThrow().get("비고"));
        service().delete(service().terms().stream().filter(term -> !term.word().equals("쿠폰")).toList());
        assertEquals(List.of("쿠폰=Coupon"), live());
        assertFalse(service().copyEdited());
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(List.of(), warnings);
    }

    public void test도중에_실패하면_앞서_저장한_것을_되돌린다() throws Exception {
        VirtualFile file = connected();
        String before = VfsUtilCore.loadText(file);
        List<String> rows = live();
        Term member = service().terms().getFirst();
        failFrom = failTo = 3;
        assertThrows(IOException.class, "500 막힘", () -> service().merge(Map.of(member, Map.of("@code", "Student", "@type", "")),
                List.of(new Term("쿠폰", "Coupon", ""), new Term("후기", "Review", ""))));
        assertEquals(rows, live());
        assertEquals(before, VfsUtilCore.loadText(file));
        assertEquals("개념", service().terms().getFirst().get("@type"));

        writes = 0;
        failFrom = failTo = 2;
        assertThrows(IOException.class, () -> service().delete(service().terms()));
        assertEquals(rows, live());
        assertEquals(before, VfsUtilCore.loadText(file));
    }

    public void test예상하지_못한_오류에도_되돌린다() {
        List<String> done = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> NotionSource.run(List.of(
                new NotionSource.Step(() -> done.add("저장"), () -> done.add("되돌림")),
                new NotionSource.Step(() -> {
                    throw new IllegalStateException();
                }, () -> done.add("실행하지 않은 것")))));
        assertEquals(List.of("저장", "되돌림"), done);
    }

    public void test토큰에_다른_글자가_섞여도_토큰을_보여_주지_않는다() {
        try {
            NotionClient.getInstance().signIn("ntn_비밀", null);
            fail();
        } catch (IOException e) {
            assertTrue(e.getClass().getSimpleName().equals("AccessRequiredException"));
            java.io.StringWriter text = new java.io.StringWriter();
            e.printStackTrace(new java.io.PrintWriter(text));
            assertFalse(text.toString(), text.toString().contains("비밀"));
        }
    }

    public void test되돌리지도_못하면_알리고_사본을_지금의_내용과_맞춘다() {
        connected();
        failFrom = 2;
        assertThrows(IOException.class, "되돌리지 못했습니다", () -> service().merge(Map.of(), List.of(new Term("쿠폰", "Coupon", ""), new Term("후기", "Review", ""))));
        assertEquals(List.of("강의=Course", "회원=Member", "쿠폰=Coupon"), live());
        assertEquals(3, service().terms().size());
        assertFalse(service().copyEdited());
    }

    public void test고칠_수_없는_열이면_아무것도_보내지_않는다() {
        connected();
        assertThrows(IOException.class, "담당 열은", () -> service().merge(Map.of(service().terms().getFirst(), Map.of("담당", "나")), List.of(new Term("쿠폰", "Coupon", ""))));
        assertEquals(0, writes);
    }

    public void test요청이_많다고_하면_기다렸다가_다시_보낸다() throws Exception {
        connected();
        busy = 1;
        service().add(List.of(new Term("쿠폰", "Coupon", "")));
        assertEquals(3, live().size());
    }

    public void test일부만_읽었으면_사본을_바꾸지_않는다() {
        connected();
        incomplete = true;
        assertThrows(IOException.class, "10,000행", () -> new NotionSource().read(LOCATION));
    }

    public void test토큰이_틀리면_다시_묻고_취소하면_그만둔다() throws Exception {
        answer("wrong", "T");
        connected();
        assertEquals(1, messages.size());
        signOut();
        assertThrows(IOException.class, () -> new NotionSource().read(LOCATION));
        assertEquals(List.of(), requests);
        answer("wrong");
        assertNull(new NotionSource().connect(getProject(), LOCATION));
        assertFalse(new NotionSource().ready(LOCATION));
    }

    public void test열_수_있는_로그인을_골라_기억한다() throws Exception {
        NotionSource source = new NotionSource();
        source.signIn(null);
        answer("P");
        source.signIn(null);
        assertEquals(Map.of("company", "company 팀 / 용어", "home", "home 팀 / 용어"), source.logins());

        // 나중에 로그인한 것부터 열어 보고, 다음부터는 열린 것만 쓴다
        answer();
        connected();
        assertEquals(List.of(), messages);
        used.clear();
        source.read(LOCATION);
        assertEquals(Set.of("T"), Set.copyOf(used));

        // 다른 데이터베이스를 여는 로그인은 로그아웃해도 남는다
        source.signOut("home");
        assertEquals(Set.of("company"), source.logins().keySet());
        source.read(LOCATION);
    }

    public void test열_수_없는_계정이면_저장하지_않고_다시_묻는다() throws Exception {
        answer("P", "T");
        connected();
        assertEquals(1, messages.size());
        assertEquals(Set.of("company"), new NotionSource().logins().keySet());
    }

    public void test토큰을_바꾸면_앞의_로그인을_대신한다() throws Exception {
        connected();
        bots.remove("T");
        bots.put("T2", "company-2");
        allowed = "T2";
        answer("T2");
        NotionSource source = new NotionSource();
        assertThrows(IOException.class, () -> source.read(LOCATION));
        assertEquals(LOCATION, source.connect(getProject(), LOCATION));
        assertEquals(Set.of("company-2"), source.logins().keySet());
        assertEquals(3, source.read(LOCATION).rows().size());
    }

    public void test쓰던_로그인이_거절되면_추가한_계정으로_연다() throws Exception {
        connected();
        bots.put("T2", "company-2");
        NotionSource source = new NotionSource();
        answer("T2");
        source.signIn(null);
        // 토큰이 만료되었다
        bots.remove("T");
        allowed = "T2";
        assertEquals(3, source.read(LOCATION).rows().size());
        // 다음부터는 열린 것만 쓴다. 사용자가 지우지 않은 로그인은 남긴다
        used.clear();
        source.read(LOCATION);
        assertEquals(Set.of("T2"), Set.copyOf(used));
        assertEquals(Set.of("company", "company-2"), source.logins().keySet());

        // 어느 것으로도 열 수 없으면 쓰던 로그인의 오류를 알린다
        allowed = "없음";
        bots.remove("T2");
        assertThrows(IOException.class, "토큰을 받지 않았습니다", () -> source.read(LOCATION));
    }

    public void test이전_버전의_로그인을_이어_쓴다() throws Exception {
        LoginStore store = new LoginStore("Notion");
        store.set("token", "", "T");
        answer();
        assertEquals(3, new NotionSource().read(LOCATION).rows().size());
        assertNull(store.get("token", ""));
        assertEquals(3, new NotionSource().read(LOCATION).rows().size());
    }

    public void test되돌릴_때_꾸밈과_링크를_남긴다() {
        JsonObject read = JsonParser.parseString("""
                {"id":"x","type":"rich_text","rich_text":[{"type":"text","text":{"content":"굵게","link":{"url":"https://a"}},"annotations":{"bold":true},"plain_text":"굵게","href":"https://a"},
                {"type":"mention","mention":{},"annotations":{"bold":false},"plain_text":"@나"}]}""").getAsJsonObject();
        assertEquals("""
                {"rich_text":[{"type":"text","text":{"content":"굵게","link":{"url":"https://a"}},"annotations":{"bold":true}},{"type":"text","text":{"content":"@나"},"annotations":{"bold":false}}]}""",
                NotionProperty.restore(read).toString());
    }
}
