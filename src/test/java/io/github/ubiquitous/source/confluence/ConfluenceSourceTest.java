package io.github.ubiquitous.source.confluence;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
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
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Checks everything from sign-in to saving the page with a server that imitates Confluence. No real account is used.
 */
public class ConfluenceSourceTest extends BasePlatformTestCase {

    private static final String ID = "5264dbe5-05c2-4541-a6c2-d92af2882832";
    private static final String BEFORE =
            "<h1>안내</h1><p>A &amp; B&nbsp;<ac:link><ri:user ri:account-id=\"1\" /></ac:link></p><table><tbody><tr><td>다른 "
            + "표</td></tr></tbody></table><ac:layout><ac:layout-section><ac:layout-cell>";
    private static final String HEAD = "<table data-layout=\"default\" ac:local-id=\"" + ID
            + "\"><colgroup><col style=\"width: 100.0px;\" /><col "
            + "/></colgroup><tbody><tr><th><p><strong>용어</strong></p></th><th><p>코드</p></th><th><p>설명</p></th></tr>";
    private static final String MEMBER =
            "<tr ac:local-id=\"a\"><td data-highlight-colour=\"#fff\"><p local-id=\"b\">회원</p></td><td><p>Member</p></td><td><p>가입한 "
            + "<em>사람</em></p><p>R&amp;D &lt;팀&gt;</p></td></tr>";
    private static final String COURSE = "<tr><td><p>강의</p></td><td><p>Course</p></td><td /></tr>";
    private static final String AFTER =
            "</tbody></table></ac:layout-cell></ac:layout-section></ac:layout><ac:structured-macro "
            + "ac:name=\"code\"><ac:plain-text-body><![CDATA[<table><tr>]]></ac:plain-text-body></ac:structured-macro><!-- > -->";

    private final List<String> requests = new ArrayList<>(), messages = new ArrayList<>();
    private HttpServer server;
    private volatile String storage = BEFORE + HEAD + MEMBER + COURSE + AFTER;
    private volatile int version = 3;
    private volatile boolean scoped, edited, revoked, open;
    private volatile int pageStatus = 200;
    private volatile String host = "team.atlassian.net";
    private String address = "https://team.atlassian.net/wiki/spaces/DEV/pages/123/Terms?x=1";

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().toString(),
                    body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            synchronized (requests) {
                requests.add(exchange.getRequestMethod() + " " + path);
            }
            String api = scoped ? "/api.atlassian.com/ex/confluence/cloud-1/wiki/" : "/" + host + "/wiki/";
            String login = "Basic " + Base64.getEncoder().encodeToString("me@example.com:T".getBytes(StandardCharsets.UTF_8));
            int status = 200;
            String answer = "{\"results\":[]}";
            if (path.equals("/team.atlassian.net/_edge/tenant_info")) {
                assertNull(exchange.getRequestHeaders().getFirst("Authorization"));
                answer = "{\"cloudId\":\"cloud-1\"}";
            } else if (open && (!path.startsWith(api) || !login.equals(exchange.getRequestHeaders().getFirst("Authorization")))) {
                if (path.endsWith("/user/current")) answer = "{\"type\":\"anonymous\"}";
            } else if (path.endsWith("/user/current") && scoped) {
                status = 401;
                answer = "{\"message\":\"scope does not match\"}";
            } else if (path.endsWith("/user/current") && !revoked && login.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                answer = "{\"type\":\"known\"}";
            } else if (!path.startsWith(api) || revoked || !login.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                status = 401;
                answer = "<html>";
            } else if (path.contains("/pages/") && pageStatus != 200) {
                status = pageStatus;
                answer = "{\"errors\":[{\"status\":" + pageStatus + ",\"title\":\"막힘\"}]}";
            } else if (exchange.getRequestMethod().equals("PUT")) {
                JsonObject update = JsonParser.parseString(body).getAsJsonObject();
                if (edited) version++;
                if (update.getAsJsonObject("version").get("number").getAsInt() != version + 1) {
                    status = 409;
                    answer = "{\"errors\":[{\"title\":\"Version conflict\"}]}";
                } else {
                    assertEquals("Terms", update.get("title").getAsString());
                    assertEquals("current", update.get("status").getAsString());
                    storage = update.getAsJsonObject("body").get("value").getAsString();
                    version++;
                    answer = "{}";
                }
            } else if (path.contains("/pages/123?body-format=storage")) {
                JsonObject page = JsonParser.parseString("{\"id\":\"123\",\"status\":\"current\",\"title\":\"Terms\",\"version\":{\"number\":" + version
                        + "},\"body\":{\"storage\":{\"representation\":\"storage\"}}}").getAsJsonObject();
                page.getAsJsonObject("body").getAsJsonObject("storage").addProperty("value", storage);
                answer = page.toString();
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        signOut();
        ConfluenceClient.getInstance().replaceForTest("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        TestDialogManager.setTestInputDialog(message -> address);
        TestDialogManager.setTestDialog(message -> {
            messages.add(message);
            return Messages.OK;
        });
        answer("T");
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            server.stop(0);
            SignInDialog.answerForTest(null);
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
            TestDialogManager.setTestInputDialog(com.intellij.openapi.ui.TestInputDialog.DEFAULT);
            signOut();
            ConfluenceClient.getInstance().replaceForTest("https://");
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    private static void signOut() {
        ConfluenceSource source = new ConfluenceSource();
        source.logins().keySet().forEach(source::signOut);
    }

    /** Enters the tokens one by one in the sign-in window and cancels when they run out. */
    private void answer(String... tokens) {
        List<String> left = new ArrayList<>(List.of(tokens));
        SignInDialog.answerForTest(fields -> left.isEmpty() ? null
                : List.of(fields.getFirst().value().isEmpty() ? "team.atlassian.net" : fields.getFirst().value(), "me@example.com",
                        left.removeFirst()));
    }

    private GlossaryService service() {
        return GlossaryService.getInstance(getProject());
    }

    private VirtualFile connected() {
        VirtualFile file = myFixture.addFileToProject("glossary.md", "# 용어 사전\n\n| 용어 | 코드 |\n|---|---|\n| 회원 | Member |\n")
                .getVirtualFile();
        SourceSync.connect(getProject(), new ConfluenceSource());
        assertNotNull(messages.toString(), service().link());
        return file;
    }

    public void testLinkingAPageFetchesTheTable() throws Exception {
        String text = VfsUtilCore.loadText(connected());
        assertTrue(text, text.contains("source=confluence location=team.atlassian.net/123/" + ID + " hash="));
        assertTrue(text, text.contains("(https://team.atlassian.net/wiki/pages/viewpage.action?pageId=123)"));
        assertTrue(text, text.contains("| 회원 | Member | 가입한 사람<br>R&D <팀> |\n| 강의 | Course |  |"));
        assertFalse(text, text.contains("me@example.com"));
        assertFalse(service().copyEdited());
        assertEquals(List.of(), messages);
    }

    public void testChangesOnlyEditedCellsAndKeepsTheRestOfThePage() throws Exception {
        connected();
        service().update(service().terms().getLast(), "@code", "A<B>&C");
        assertEquals(BEFORE + HEAD + MEMBER + COURSE.replace("Course", "A&lt;B&gt;&amp;C") + AFTER, storage);
        service().update(service().terms().getLast(), Map.of("@code", "Course", "@description", "첫 줄\n둘째 줄"));
        String course = COURSE.replace("<td />", "<td><p>첫 줄</p><p>둘째 줄</p></td>");
        assertEquals(BEFORE + HEAD + MEMBER + course + AFTER, storage);

        service().add(List.of(new Term("쿠폰", "Coupon", "")));
        assertEquals(BEFORE + HEAD + MEMBER + course + "<tr><td><p>쿠폰</p></td><td><p>Coupon</p></td><td><p /></td></tr>" + AFTER, storage);
        service().delete(List.of(service().terms().get(1)));
        assertEquals(List.of("회원", "쿠폰"), service().terms().stream().map(Term::word).toList());
        assertTrue(storage, storage.startsWith(BEFORE + HEAD + MEMBER + "<tr><td><p>쿠폰") && storage.endsWith(AFTER));
        assertFalse(service().copyEdited());
        assertEquals(List.of(), messages);
    }

    public void testAddingAColumnFillsEveryRow() throws Exception {
        connected();
        service().update(service().terms().getFirst(), "담당", "운영");
        assertEquals(BEFORE + HEAD.replace("</colgroup>", "<col /></colgroup>").replace("</tr>", "<th><p>담당</p></th></tr>")
                + MEMBER.replace("</tr>", "<td><p>운영</p></td></tr>") + COURSE.replace("</tr>", "<td><p /></td></tr>") + AFTER, storage);
        assertEquals("운영", service().terms().getFirst().get("담당"));
    }

    public void testDoesNotSaveWhenThePageChanged() throws Exception {
        VirtualFile file = connected();
        String before = VfsUtilCore.loadText(file), page = storage;
        edited = true;
        assertThrows(IOException.class, "409 Version conflict", () -> service().add(List.of(new Term("쿠폰", "Coupon", ""))));
        assertEquals(page, storage);
        assertEquals(before, VfsUtilCore.loadText(file));
        // What someone else edited is kept by the next save
        edited = false;
        storage = storage.replace("Member", "Student");
        service().add(List.of(new Term("쿠폰", "Coupon", "")));
        assertEquals(List.of("Student", "Course", "Coupon"), service().terms().stream().map(Term::code).toList());
    }

    public void testAcceptsTokensWithScopes() throws Exception {
        scoped = true;
        connected();
        service().add(List.of(new Term("쿠폰", "Coupon", "")));
        assertTrue(storage, storage.contains("Coupon"));
        assertTrue(requests.toString(), requests.contains("PUT /api.atlassian.com/ex/confluence/cloud-1/wiki/api/v2/pages/123"));
    }

    public void testAsksAgainForAWrongTokenAndStopsOnCancel() {
        answer("wrong", "T");
        connected();
        assertEquals(1, messages.size());
        assertTrue(messages.getFirst(), messages.getFirst().contains("토큰이 틀렸거나"));

        signOut();
        answer("wrong");
        String link = service().link().toString();
        SourceSync.connect(getProject(), new ConfluenceSource());
        assertEquals(link, service().link().toString());
        assertFalse(new ConfluenceSource().ready("team.atlassian.net/123"));
    }

    public void testDetectsAWrongTokenOnPublicSites() throws Exception {
        open = true;
        answer("wrong", "T");
        connected();
        assertEquals(1, messages.size());
        assertTrue(messages.getFirst(), messages.getFirst().contains("토큰이 틀렸거나"));

        signOut();
        scoped = true;
        answer("T");
        new ConfluenceSource().signIn(null);
        assertTrue(ConfluenceClient.getInstance().login("team.atlassian.net").api().startsWith("api.atlassian.com/"));
    }

    public void testSignsInAgainOnRefreshWhenTheTokenExpires() {
        connected();
        revoked = true;
        SourceSync.sync(getProject(), true);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals("Course", service().terms().getLast().code());
        revoked = false;
        storage = storage.replace("Course", "Lecture");
        signOut();
        answer("T");
        SourceSync.sync(getProject(), true);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals("Lecture", service().terms().getLast().code());
    }

    public void testKeepsALoginPerSite() throws Exception {
        connected();
        ConfluenceSource source = new ConfluenceSource();
        host = "home.atlassian.net";
        answer("T");
        address = "https://home.atlassian.net/wiki/spaces/DEV/pages/123/Terms";
        requests.clear();
        assertEquals("home.atlassian.net/123/" + ID, source.connect(getProject(), null));
        assertTrue(requests.toString(), requests.stream().noneMatch(request -> request.contains("team.atlassian.net")));
        assertEquals(List.of("team.atlassian.net", "home.atlassian.net"), List.copyOf(source.logins().keySet()));

        // A site signed in to earlier is read without asking
        answer();
        host = "team.atlassian.net";
        assertEquals(3, source.read("team.atlassian.net/123/" + ID).rows().size());
        source.signOut("team.atlassian.net");
        assertFalse(source.ready("team.atlassian.net/123/" + ID));
        assertTrue(source.ready("home.atlassian.net/123/" + ID));
    }

    public void testKeepsTheLoginOfThePreviousVersion() {
        LoginStore store = new LoginStore("Confluence");
        store.set("login", "",
                "{\"site\":\"team.atlassian.net\",\"email\":\"me@example.com\",\"token\":\"T\",\"api\":\"team.atlassian.net\"}");
        answer();
        connected();
        signOut();
        assertNull(store.get("login", ""));
        assertTrue(new ConfluenceSource().logins().isEmpty());
    }

    public void testDoesNotSendTheTokenToAnotherSite() throws Exception {
        connected();
        requests.clear();
        assertThrows(IOException.class, () -> new ConfluenceSource().read("evil.atlassian.net/123/" + ID));
        assertEquals(List.of(), requests);
        for (String bad : List.of("https://evil.example.com/wiki/spaces/A/pages/123", "https://evil.com/team.atlassian.net/pages/123",
                "https://team.atlassian.net/wiki/x/AbCd", "https://team.atlassian.net.evil.com/wiki/spaces/A/pages/123")) {
            address = bad;
            messages.clear();
            SourceSync.connect(getProject(), new ConfluenceSource());
            assertEquals(bad, 1, messages.size());
        }
        assertEquals(List.of(), requests);
    }

    public void testDoesNotLinkUnreadableTables() throws Exception {
        connected();
        ConfluenceSource source = new ConfluenceSource();
        String location = "team.atlassian.net/123/" + ID, page = storage;
        for (String broken : List.of(page.replace("<td><p>Member", "<td rowspan=\"2\"><p>Member"), page.replace("용어", "말"),
                page.replace("</tbody></table></ac:layout-cell>", "</table></ac:layout-cell>"))) {
            storage = broken;
            assertThrows(IOException.class, () -> source.read(location));
        }
        storage = page.replace("<td><p>Member", "<td colspan=\"1\"><p>Member");
        assertEquals(3, source.read(location).rows().size());
        pageStatus = 404;
        assertThrows(IOException.class, () -> source.read(location));
    }

    public void testFindsTablesWithMissingOrChangedIds() throws Exception {
        connected();
        ConfluenceSource source = new ConfluenceSource();
        storage = storage.replace(ID, "00000000-0000");
        assertEquals("Member", source.read("team.atlassian.net/123/" + ID).rows().get(1).get(1));
        storage = storage + HEAD.replace(" ac:local-id=\"" + ID + "\"", "") + "<tr><td>쿠폰</td><td>Coupon</td><td /></tr></tbody></table>";
        assertEquals("Coupon", source.read("team.atlassian.net/123/n2").rows().get(1).get(1));
        assertEquals("Member", source.read("team.atlassian.net/123/n1").rows().get(1).get(1));
        // Does not fetch a wrong table when it is unclear which one is meant
        assertThrows(IOException.class, () -> source.read("team.atlassian.net/123/" + ID));
        assertThrows(IOException.class, () -> source.read("team.atlassian.net/123/n3"));
    }

    public void testReadsMacrosAndLinksAsVisibleText() throws Exception {
        String cell = "<ac:structured-macro ac:name=\"status\"><ac:parameter ac:name=\"title\">완료</ac:parameter><ac:parameter "
                + "ac:name=\"colour\">Green</ac:parameter></ac:structured-macro>"
                + "<ac:link><ri:page ri:content-title=\"회원 &amp; 등급\" /></ac:link><br /><ac:link><ri:page ri:content-title=\"숨김\" "
                + "/><ac:plain-text-link-body><![CDATA[보임]]></ac:plain-text-link-body></ac:link>"
                + "<ul><li>하나</li>\n  <li>둘 &#9733;&frac12;&unknown;</li></ul>";
        StorageTable table = StorageTable.parse("<table><tbody><tr><td>" + cell + "</td></tr></tbody></table>").getFirst();
        assertEquals("완료회원 & 등급\n보임\n하나\n둘 ★½&unknown;", table.rows().getFirst().cells().getFirst().text());
    }
}
