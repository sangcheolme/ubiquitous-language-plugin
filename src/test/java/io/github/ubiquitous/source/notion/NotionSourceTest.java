package io.github.ubiquitous.source.notion;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.ui.TestInputDialog;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.ThrowableRunnable;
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

/** Checks everything from sign-in to saving rows with a server that imitates Notion. No real account is used. */
public class NotionSourceTest extends BasePlatformTestCase {

    private static final String DATABASE = "195de9221179449fab8075a27c979105";
    private static final String LOCATION = DATABASE + "/ds-1";

    private final List<String> requests = new ArrayList<>(), messages = new ArrayList<>(), warnings = new ArrayList<>();
    private final JsonObject schema = JsonParser.parseString("""
            {"설명":{"type":"rich_text"},"고친 시각":{"type":"last_edited_time"},"담당":{"type":"people"},"분류":{"type":"select"},"코드":{"type":"rich_text"},"이름":{"type":"title"}}""").getAsJsonObject();
    private final List<JsonObject> pages = new ArrayList<>();
    private HttpServer server;
    private int next = 9, busy;
    /** Fails from this save request on. */
    private int failFrom = Integer.MAX_VALUE, failTo = Integer.MAX_VALUE, writes;
    private boolean incomplete;
    /** Tokens and the ids of their bots. Only {@code allowed} can open the database. */
    private final Map<String, String> bots = new HashMap<>(Map.of("T", "company", "P", "home"));
    private final List<String> used = new ArrayList<>();
    private String allowed = "T";

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // With equal creation times, reads in the order of ids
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
                    answer = "{\"id\":\"" + bots.get(token) + "\",\"name\":\"용어\",\"bot\":{\"workspace_name\":\"" + bots.get(token)
                            + " 팀\"}}";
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
        TestDialogManager.setTestInputDialog(message -> "https://www.notion.so/team/Terms-" + DATABASE
                + "?v=00000000000000000000000000000000");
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

    /** Adds plain_text to saved text like Notion does. */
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
            // Returns only one at a time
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
            body.getAsJsonObject("properties").entrySet().forEach(entry ->
                    put(page.getAsJsonObject("properties"), entry.getKey(), entry.getValue().getAsJsonObject()));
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
                .map(values -> NotionProperty.text(values.getAsJsonObject("이름")) + "="
                        + NotionProperty.text(values.getAsJsonObject("코드"))).toList();
    }

    public void testLinkingADatabaseFetchesATable() throws Exception {
        String text = VfsUtilCore.loadText(connected());
        assertTrue(text, text.contains("source=notion location=" + LOCATION + " hash="));
        assertTrue(text, text.contains("(https://www.notion.so/" + DATABASE + ")"));
        // Reads the title column as the term and leaves out columns that change with every edit
        assertTrue(text, text.contains("""
                | 이름 (term) | 코드 | 설명 | 분류 | 담당 |
                | --- | --- | --- | --- | --- |
                | 회원 | Member | 가입한 사람 | 개념 | 운영자 |
                | 강의 | Course |  |  | 운영자 |
                """.strip()));
        assertEquals(List.of("회원", "강의"), service().terms().stream().map(Term::word).toList());
        assertEquals(List.of(), messages);
    }

    public void testEditsInTheWindowAreSavedRowByRow() throws Exception {
        connected();
        service().update(service().terms().getLast(), Map.of("@code", "Lecture", "@description", "가".repeat(1999) + "😀나", "@type", "개념"));
        assertEquals(1, requests.stream().filter(request -> request.startsWith("PATCH")).count());
        Term lecture = service().terms().getLast();
        assertEquals("Lecture", lecture.code());
        assertEquals("개념", lecture.get("@type"));
        assertTrue(lecture.description().endsWith("😀나"));

        // Does not report a wrong save when Notion uses another order
        service().merge(Map.of(), List.of(new Term("쿠폰", "Coupon", ""), new Term("후기", "Review", "평가", -1, Map.of("비고", "새 열"))));
        assertEquals(List.of("강의=Lecture", "회원=Member", "쿠폰=Coupon", "후기=Review"), live());
        assertEquals("새 열", service().terms().stream().filter(term -> term.word().equals("후기")).findFirst().orElseThrow().get("비고"));
        service().delete(service().terms().stream().filter(term -> !term.word().equals("쿠폰")).toList());
        assertEquals(List.of("쿠폰=Coupon"), live());
        assertFalse(service().copyEdited());
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(List.of(), warnings);
    }

    public void testUndoesEarlierSavesWhenOneFails() throws Exception {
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

    public void testUndoesOnUnexpectedErrorsToo() {
        List<String> done = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> NotionSource.run(List.of(
                new NotionSource.Step(() -> done.add("저장"), () -> done.add("되돌림")),
                new NotionSource.Step(() -> {
                    throw new IllegalStateException();
                }, () -> done.add("실행하지 않은 것")))));
        assertEquals(List.of("저장", "되돌림"), done);
    }

    public void testDoesNotShowATokenWithInvalidCharacters() {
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

    public void testReportsAFailedUndoAndUpdatesTheCopy() {
        connected();
        failFrom = 2;
        assertThrows(IOException.class, "되돌리지 못했습니다",
                () -> service().merge(Map.of(), List.of(new Term("쿠폰", "Coupon", ""), new Term("후기", "Review", ""))));
        assertEquals(List.of("강의=Course", "회원=Member", "쿠폰=Coupon"), live());
        assertEquals(3, service().terms().size());
        assertFalse(service().copyEdited());
    }

    public void testSendsNothingForAnUneditableColumn() {
        connected();
        assertThrows(IOException.class, "담당 열은", () -> service()
                .merge(Map.of(service().terms().getFirst(), Map.of("담당", "나")), List.of(new Term("쿠폰", "Coupon", ""))));
        assertEquals(0, writes);
    }

    public void testWaitsAndRetriesWhenRateLimited() throws Exception {
        connected();
        busy = 1;
        service().add(List.of(new Term("쿠폰", "Coupon", "")));
        assertEquals(3, live().size());
    }

    public void testKeepsTheCopyWhenOnlyPartWasRead() {
        connected();
        incomplete = true;
        assertThrows(IOException.class, "10,000행", () -> new NotionSource().read(LOCATION));
    }

    public void testAsksAgainForAWrongTokenAndStopsOnCancel() throws Exception {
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

    public void testRemembersTheLoginThatWorks() throws Exception {
        NotionSource source = new NotionSource();
        source.signIn(null);
        answer("P");
        source.signIn(null);
        assertEquals(Map.of("company", "company 팀 / 용어", "home", "home 팀 / 용어"), source.logins());

        // Tries the newest login first, and from then on uses only the one that works
        answer();
        connected();
        assertEquals(List.of(), messages);
        used.clear();
        source.read(LOCATION);
        assertEquals(Set.of("T"), Set.copyOf(used));

        // Signing out keeps logins that open other databases
        source.signOut("home");
        assertEquals(Set.of("company"), source.logins().keySet());
        source.read(LOCATION);
    }

    public void testAsksAgainInsteadOfStoringAnAccountWithoutAccess() throws Exception {
        answer("P", "T");
        connected();
        assertEquals(1, messages.size());
        assertEquals(Set.of("company"), new NotionSource().logins().keySet());
    }

    public void testANewTokenReplacesThePreviousLogin() throws Exception {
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

    public void testUsesAnAddedAccountWhenTheLoginInUseIsRejected() throws Exception {
        connected();
        bots.put("T2", "company-2");
        NotionSource source = new NotionSource();
        answer("T2");
        source.signIn(null);
        // The token has expired
        bots.remove("T");
        allowed = "T2";
        assertEquals(3, source.read(LOCATION).rows().size());
        // From then on uses only the one that works. Logins the user did not remove stay
        used.clear();
        source.read(LOCATION);
        assertEquals(Set.of("T2"), Set.copyOf(used));
        assertEquals(Set.of("company", "company-2"), source.logins().keySet());

        // If none works, reports the error of the login used so far
        allowed = "없음";
        bots.remove("T2");
        assertThrows(IOException.class, "토큰을 받지 않았습니다", () -> source.read(LOCATION));
    }

    public void testKeepsTheLoginOfThePreviousVersion() throws Exception {
        LoginStore store = new LoginStore("Notion");
        store.set("token", "", "T");
        answer();
        assertEquals(3, new NotionSource().read(LOCATION).rows().size());
        assertNull(store.get("token", ""));
        assertEquals(3, new NotionSource().read(LOCATION).rows().size());
    }

    public void testUndoKeepsFormattingAndLinks() {
        JsonObject read = JsonParser.parseString("""
                {"id":"x","type":"rich_text","rich_text":[{"type":"text","text":{"content":"굵게","link":{"url":"https://a"}},"annotations":{"bold":true},"plain_text":"굵게","href":"https://a"},
                {"type":"mention","mention":{},"annotations":{"bold":false},"plain_text":"@나"}]}""").getAsJsonObject();
        assertEquals("""
                {"rich_text":[{"type":"text","text":{"content":"굵게","link":{"url":"https://a"}},"annotations":{"bold":true}},{"type":"text","text":{"content":"@나"},"annotations":{"bold":false}}]}""",
                NotionProperty.restore(read).toString());
    }

    public void testSavesNothingToNotionWhenTheCopyIsReadOnly() throws Exception {
        VirtualFile file = connected();
        Term course = service().terms().getLast();
        WriteAction.run(() -> file.setWritable(false));
        try {
            for (ThrowableRunnable<IOException> edit : List.<ThrowableRunnable<IOException>>of(
                    () -> service().add(List.of(new Term("쿠폰", "Coupon", ""))),
                    () -> service().update(course, "@code", "Lecture"), () -> service().delete(List.of(course)),
                    () -> service().updateRules("", "- 규칙"), () -> service().disconnect())) {
                assertTrue(assertThrows(edit).contains("읽기 전용"));
            }
            assertEquals(0, writes);
            // Reading the same content again changes nothing, so there is nothing to report
            NotionSource source = new NotionSource();
            service().pull(source, LOCATION, source.read(LOCATION).rows(), false);
        } finally {
            WriteAction.run(() -> file.setWritable(true));
        }
        service().update(course, "@code", "Lecture");
        assertEquals("Lecture", service().terms().getLast().code());
    }

    private static String assertThrows(ThrowableRunnable<IOException> edit) {
        try {
            edit.run();
        } catch (IOException e) {
            return e.getMessage();
        }
        throw new AssertionError("saved");
    }
}
