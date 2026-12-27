package io.github.ubiquitous;

import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.sun.net.httpserver.HttpServer;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;
import io.github.ubiquitous.source.google.GoogleClient;
import io.github.ubiquitous.source.google.GoogleSheetSource;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.SourceSync;
import io.github.ubiquitous.source.TableChange;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;

/** 구글을 흉내 내는 서버로 로그인부터 파일 저장까지 확인한다. 실제 구글 계정은 쓰지 않는다. */
public class SheetSyncTest extends BasePlatformTestCase {

    private static final String FILE = "---\ntags: a\n---\n\n# 용어 사전\n\n설명 글\n\n| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n\n## 다른 글\n";
    private static final String SHEET = "[[\"우리 팀 용어\"],[],[\"용어\",\"코드\",\"\",\"담당\"],[\"회원\",\"Member\",\"x\",\"a|b\"],[\"강의\",\"Course\"],[],[\"쿠폰\"]]";

    private final List<String> requests = new ArrayList<>();
    private HttpServer google;
    private volatile String values = SHEET, redirectExtra = "";
    private volatile int sheetStatus = 200, writeStatus = 200;
    private volatile boolean shifted;
    private volatile boolean refreshFails;
    private Map<String, String> authorization = Map.of();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        google = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        google.createContext("/", exchange -> {
            String path = exchange.getRequestURI().toString(), body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            synchronized (requests) {
                requests.add(path + " " + body);
            }
            int status = 200;
            String answer;
            if (path.equals("/token")) {
                Map<String, String> form = query(body);
                boolean refresh = "refresh_token".equals(form.get("grant_type"));
                boolean valid = refresh ? !refreshFails && "R".equals(form.get("refresh_token"))
                        : challenge(form.get("code_verifier")).equals(authorization.get("code_challenge"))
                        && form.get("redirect_uri").equals(authorization.get("redirect_uri")) && "비밀".equals(form.get("client_secret"));
                status = valid ? 200 : 400;
                answer = valid ? "{\"access_token\":\"A\",\"expires_in\":3600" + (refresh ? "" : ",\"refresh_token\":\"R\"") + "}" : "{\"error\":\"invalid_grant\"}";
            } else if (!"Bearer A".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                status = 401;
                answer = "{}";
            } else if (sheetStatus != 200) {
                status = sheetStatus;
                answer = "{\"error\":{\"message\":\"막힘\"}}";
            } else if (path.endsWith(":batchUpdate")) {
                // 읽고 저장하는 사이에 다른 사람이 행을 넣었다
                if (shifted) values = values.replace("[\"회원\"", "[\"수료\",\"Completion\"],[\"회원\"");
                if (writeStatus == 200) values = FakeSheet.apply(values, body);
                status = writeStatus;
                answer = "{}";
            } else {
                answer = path.contains("/values/") ? "{\"values\":" + values + "}"
                        : "{\"sheets\":[{\"properties\":{\"sheetId\":7,\"title\":\"팀's 용어\",\"gridProperties\":{\"columnCount\":4}}},{\"properties\":{\"sheetId\":8,\"title\":\"차트\",\"sheetType\":\"OBJECT\"}}]}";
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        google.start();
        String url = "http://127.0.0.1:" + google.getAddress().getPort();
        AiSettings.getInstance().getState().googleClientId = "client";
        GoogleClient.saveSecret("client", "비밀");
        GoogleClient.getInstance().signOut();
        GoogleClient.getInstance().replaceForTest(new GoogleClient.Endpoints(url + "/auth", url + "/token", url + "/sheets"), this::browse);
    }

    /** 사용자가 브라우저에서 시트를 고른 것처럼 IDE로 되돌려 보낸다. */
    private void browse(String url) {
        authorization = query(URI.create(url).getRawQuery());
        ForkJoinPool.commonPool().execute(() -> {
            String back = authorization.get("redirect_uri");
            assertEquals(404, visit(back + "/?state=wrong&code=evil&picked_file_ids=evil"));
            visit(back + "/?state=" + authorization.get("state") + (redirectExtra.isEmpty() ? "&code=C&picked_file_ids=SHEET_1" : redirectExtra));
        });
    }

    private static int visit(String url) {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private GlossaryService service() {
        return GlossaryService.getInstance(getProject());
    }

    private VirtualFile connected() {
        VirtualFile file = myFixture.addFileToProject("glossary.md", FILE).getVirtualFile();
        SourceSync.connect(getProject(), new GoogleSheetSource());
        assertNotNull(service().link());
        return file;
    }

    private void sync() {
        SourceSync.sync(getProject(), true);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    public void test시트를_연결하면_표만_바꾸고_나머지_글은_지킨다() throws Exception {
        VirtualFile file = connected();
        String text = VfsUtilCore.loadText(file);
        assertTrue(text, text.startsWith("---\ntags: a\n---\n\n# 용어 사전\n\n설명 글\n\n<!-- ubiquitous-language source=google-sheet location=SHEET_1/7 hash="));
        assertTrue(text, text.endsWith("""
                (https://docs.google.com/spreadsheets/d/SHEET_1/edit#gid=7)에서 자동으로 만든 사본이다. 직접 고치지 말고 원본이나 용어 사전 창에서 고친다.

                | 용어 | 코드 | 담당 |
                | --- | --- | --- |
                | 회원 | Member | a\\|b |
                | 강의 | Course |  |
                | 쿠폰 |  |  |

                ## 다른 글
                """));
        assertEquals(List.of("회원", "강의"), service().terms().stream().map(Term::word).toList());
        assertFalse(service().copyEdited());
        // 고른 파일에만 접근하는 권한만 요청하고, 탭 이름의 따옴표를 지킨다
        assertEquals("https://www.googleapis.com/auth/drive.file", authorization.get("scope"));
        assertEquals("true", authorization.get("trigger_onepick"));
        assertTrue(requests.toString(), requests.stream().anyMatch(request -> request.startsWith("/sheets/SHEET_1/values/%27%ED%8C%80%27%27s")));
    }

    public void test시트가_바뀌면_사본도_바뀌고_같으면_그대로_둔다() throws Exception {
        VirtualFile file = connected();
        String before = VfsUtilCore.loadText(file);
        long stamp = file.getModificationStamp();
        sync();
        assertEquals(stamp, file.getModificationStamp());
        values = SHEET.replace("Course", "Lecture");
        sync();
        assertEquals(List.of("Member", "Lecture"), service().terms().stream().map(Term::code).toList());
        String after = VfsUtilCore.loadText(file);
        assertEquals(before.replace("Course", "Lecture").replaceAll("hash=\\w+", ""), after.replaceAll("hash=\\w+", ""));
        assertFalse(service().copyEdited());
    }

    public void test창에서_고치면_시트에_저장하고_사본을_맞춘다() throws Exception {
        VirtualFile file = connected();
        GlossaryService service = service();
        service.update(service.terms().getLast(), "@code", "=Lecture|1");
        // 표 위의 제목과 빈 행, 제목이 없는 열의 메모는 그대로 있다
        assertEquals("[[\"우리 팀 용어\"],[],[\"용어\",\"코드\",\"\",\"담당\"],[\"회원\",\"Member\",\"x\",\"a|b\"],[\"강의\",\"=Lecture|1\"],[],[\"쿠폰\"]]", values);
        assertEquals("=Lecture|1", service.terms().getLast().code());

        service.add(List.of(new Term("후기", "Review", "강의 평가", -1, Map.of("담당", "운영"))));
        assertTrue(values, values.startsWith("[[\"우리 팀 용어\"],[],[\"용어\",\"코드\",\"\",\"담당\",\"설명\"]"));
        assertTrue(values, values.endsWith("[\"쿠폰\"],[\"후기\",\"Review\",\"\",\"운영\",\"강의 평가\"]]"));
        // 열이 모자라면 먼저 늘린다
        assertTrue(requests.toString(), requests.stream().anyMatch(request -> request.contains("appendDimension")));

        service.delete(List.of(service.terms().get(0), service.terms().get(1)));
        assertEquals(List.of("Review"), service.terms().stream().map(Term::code).toList());
        assertFalse(values, values.contains("Member") || values.contains("Lecture"));
        assertTrue(values, values.contains("우리 팀 용어") && values.contains("쿠폰"));
        assertFalse(service.copyEdited());
        assertTrue(VfsUtilCore.loadText(file).contains("| 후기 | Review | 운영 | 강의 평가 |"));
    }

    public void test마지막_용어를_지워도_사본이_맞는다() throws Exception {
        values = "[[\"용어\",\"코드\"],[\"회원\",\"Member\"]]";
        connected();
        service().delete(service().terms());
        assertEquals("[[\"용어\",\"코드\"]]", values);
        assertEquals(0, service().terms().size());
        assertNotNull(service().link());
        service().add(List.of(new Term("강의", "Course", "")));
        assertEquals("[[\"용어\",\"코드\"],[\"강의\",\"Course\"]]", values);
    }

    public void test다른_사람이_고친_내용을_덮어쓰지_않는다() throws Exception {
        connected();
        Term course = service().terms().getLast();
        // 다른 용어가 바뀌고 행이 밀렸으면 함께 반영한다
        values = values.replace("[\"회원\",\"Member\"", "[\"수료\",\"Completion\"],[\"회원\",\"Student\"");
        service().update(course, "담당", "콘텐츠");
        assertEquals(List.of("Completion", "Student", "Course"), service().terms().stream().map(Term::code).toList());
        assertTrue(values, values.contains("[\"강의\",\"Course\",\"\",\"콘텐츠\"]") && values.contains("Student"));

        // 같은 용어가 바뀌었으면 저장하지 않고 최신 내용을 보여 준다
        Term stale = service().terms().getLast();
        values = values.replace("Course", "Lecture");
        String before = values;
        assertThrows(IOException.class, () -> service().update(stale, "담당", "운영"));
        assertEquals(before, values);
        assertEquals("Lecture", service().terms().getLast().code());
    }

    public void test저장하는_사이에_행이_밀리면_알린다() throws Exception {
        connected();
        List<String> warnings = new ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(Notification notification) {
                warnings.add(notification.getContent());
            }
        });
        service().update(service().terms().getLast(), "담당", "콘텐츠");
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(List.of(), warnings);
        shifted = true;
        service().update(service().terms().getLast(), "담당", "운영");
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst(), warnings.getFirst().contains("맞는 용어에 저장됐는지"));
    }

    public void test화면_언어가_달라도_사본은_그대로다() throws Exception {
        VirtualFile file = connected();
        String before = VfsUtilCore.loadText(file);
        AiSettings.getInstance().getState().language = "en";
        sync();
        assertEquals(before, VfsUtilCore.loadText(file));
    }

    public void test시트에_저장하지_못하면_사본도_바꾸지_않는다() throws Exception {
        VirtualFile file = connected();
        String before = VfsUtilCore.loadText(file);
        for (int status : new int[]{403, 404, 500}) {
            writeStatus = status;
            assertThrows(IOException.class, () -> service().add(List.of(new Term("a", "A", ""))));
            assertEquals(before, VfsUtilCore.loadText(file));
        }
        assertEquals(SHEET, values);
        // 파일을 직접 고친 내용이 있으면 먼저 처리하게 한다
        writeStatus = 200;
        write(file, before.replace("Course", "Lesson"));
        assertThrows(IOException.class, () -> service().add(List.of(new Term("a", "A", ""))));
        assertEquals(SHEET, values);
    }

    public void test파일을_원본으로_되돌리면_시트는_바뀌지_않는다() throws Exception {
        VirtualFile file = connected();
        service().disconnect();
        assertNull(service().link());
        assertFalse(VfsUtilCore.loadText(file).contains("docs.google.com"));
        service().add(List.of(new Term("a", "A", "")));
        assertEquals(3, service().terms().size());
        assertEquals(SHEET, values);
    }

    public void test설정에서_원본을_바꾼다() throws Exception {
        VirtualFile file = myFixture.addFileToProject("glossary.md", FILE).getVirtualFile();
        var settings = new io.github.ubiquitous.settings.GlossaryConfigurable(getProject());
        var box = com.intellij.util.ui.UIUtil.findComponentOfType(settings.createComponent(), com.intellij.openapi.ui.ComboBox.class);
        settings.reset();
        assertEquals(2, box.getItemCount());
        assertEquals("프로젝트 파일", box.getItem().toString());
        assertFalse(settings.isModified());

        // 고르기만 하고 적용하지 않으면 로그인도 시키지 않는다
        box.setSelectedIndex(1);
        assertTrue(settings.isModified());
        assertTrue(authorization.isEmpty());
        settings.apply();
        assertEquals("google-sheet", service().link().sourceId());
        assertEquals("구글 시트", box.getItem().toString());
        assertFalse(settings.isModified());

        // 되돌리기를 취소하면 화면도 지금의 원본을 보여 준다
        TestDialogManager.setTestDialog(message -> com.intellij.openapi.ui.Messages.CANCEL);
        box.setSelectedIndex(0);
        settings.apply();
        assertNotNull(service().link());
        assertEquals("구글 시트", box.getItem().toString());
        assertFalse(settings.isModified());
        TestDialogManager.setTestDialog(TestDialog.OK);
        box.setSelectedIndex(0);
        settings.apply();
        assertNull(service().link());
        assertFalse(VfsUtilCore.loadText(file).contains("docs.google.com"));
        assertEquals(SHEET, values);
    }

    public void test경로만_바꾸면_그_파일의_원본을_보여_준다() throws Exception {
        VirtualFile file = connected();
        myFixture.addFileToProject("docs/other.md", VfsUtilCore.loadText(file));
        service().disconnect();
        var settings = new io.github.ubiquitous.settings.GlossaryConfigurable(getProject());
        var panel = settings.createComponent();
        var box = com.intellij.util.ui.UIUtil.findComponentOfType(panel, com.intellij.openapi.ui.ComboBox.class);
        var data = io.github.ubiquitous.settings.GlossarySettings.getInstance(getProject()).getState();
        settings.reset();
        assertEquals("프로젝트 파일", box.getItem().toString());
        try {
            // 임시 파일 시스템에서는 상대 경로를 쓴다
            com.intellij.util.ui.UIUtil.findComponentOfType(panel, com.intellij.ui.components.JBTextField.class).setText("docs/other.md");
            settings.apply();
            assertEquals("구글 시트", box.getItem().toString());
            assertNotNull(service().link());
            assertFalse(settings.isModified());
        } finally {
            data.path = "";
            service().refresh(false);
        }
    }

    /** 원본을 새로 만들 때 공통 코드를 고치지 않아도 되는지 확인한다. */
    public void test다른_원본도_등록만_하면_쓸_수_있다() throws Exception {
        List<List<String>> rows = new ArrayList<>(List.of(List.of("Term", "Code"), List.of("Member", "Member")));
        GlossarySource memory = new GlossarySource() {
            public String id() { return "memory"; }
            public String name() { return "Memory"; }
            public String url(String location) { return "https://example.com/" + location; }
            public boolean ready() { return true; }
            public void signOut() { }
            public void signIn(com.intellij.openapi.progress.ProgressIndicator indicator) { }
            public String connect(com.intellij.openapi.project.Project project, String wanted) { return "team/a.b"; }
            public Table read(String location) { return () -> List.copyOf(rows); }
            public void write(String location, Table before, TableChange change) { rows.addAll(change.newRows()); }
        };
        var registered = com.intellij.openapi.util.Disposer.newDisposable(getTestRootDisposable());
        com.intellij.testFramework.ExtensionTestUtil.maskExtensions(GlossarySource.EP, List.of(memory), registered);
        SourceSync.connect(getProject(), memory);
        assertEquals("team/a.b", service().link().location());
        service().add(List.of(new Term("Course", "", "")));
        assertEquals(List.of("Course", "Course"), rows.getLast());
        assertEquals(2, service().terms().size());
        com.intellij.openapi.util.Disposer.dispose(registered);
        // 등록되지 않은 원본이면 사본을 고치지 않는다
        com.intellij.testFramework.ExtensionTestUtil.maskExtensions(GlossarySource.EP, List.of(), getTestRootDisposable());
        assertThrows(IOException.class, () -> service().add(List.of(new Term("Coupon", "", ""))));
        assertEquals(2, service().terms().size());
    }

    public void test파일을_직접_고쳤으면_물어보고_바꾼다() throws Exception {
        VirtualFile file = connected();
        String edited = VfsUtilCore.loadText(file).replace("| Course |", "| Lesson |");
        write(file, edited);
        assertTrue(service().copyEdited());
        SourceSync.sync(getProject(), false);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(edited, VfsUtilCore.loadText(file));
        TestDialogManager.setTestDialog(TestDialog.NO);
        sync();
        assertEquals(edited, VfsUtilCore.loadText(file));
        TestDialogManager.setTestDialog(TestDialog.OK);
        sync();
        assertEquals("Course", service().terms().getLast().code());
        // 칸 너비만 맞춘 것은 고친 것이 아니다
        write(file, VfsUtilCore.loadText(file).replace("| 강의 | Course |", "| 강의   | Course   |").replace("| --- |", "|------|"));
        assertFalse(service().copyEdited());
    }

    private void write(VirtualFile file, String text) {
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(getProject(), () ->
                com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(file).setText(text));
        com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().saveAllDocuments();
    }

    public void test파일에만_있는_용어가_있으면_연결하기_전에_묻는다() throws Exception {
        values = SHEET.replace("회원", "고객");
        VirtualFile file = myFixture.addFileToProject("glossary.md", FILE).getVirtualFile();
        List<String> messages = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            messages.add(message);
            return com.intellij.openapi.ui.Messages.CANCEL;
        });
        SourceSync.connect(getProject(), new GoogleSheetSource());
        assertEquals(1, messages.size());
        assertTrue(messages.getFirst(), messages.getFirst().contains("1개가 파일에서 사라집니다: 회원"));
        assertEquals(FILE, VfsUtilCore.loadText(file));
    }

    public void test시트를_잘못_고치면_사본을_지킨다() throws Exception {
        VirtualFile file = connected();
        String before = VfsUtilCore.loadText(file);
        for (String broken : List.of("[]", "[[\"용어\",\"코드\"]]", "[[\"가\",\"나\"],[\"회원\",\"Member\"]]")) {
            values = broken;
            sync();
            assertEquals(broken, before, VfsUtilCore.loadText(file));
        }
        values = SHEET;
        sheetStatus = 500;
        sync();
        assertEquals(before, VfsUtilCore.loadText(file));
    }

    public void test로그인이_만료되면_다시_고르게_한다() throws Exception {
        connected();
        // 저장된 로그인으로 새 토큰을 받는다
        GoogleClient.getInstance().replaceForTest(endpoints(), this::browse);
        authorization = Map.of();
        values = SHEET.replace("Course", "Lecture");
        sync();
        assertEquals("Lecture", service().terms().getLast().code());
        assertTrue(authorization.isEmpty());

        refreshFails = true;
        GoogleClient.getInstance().replaceForTest(endpoints(), this::browse);
        values = SHEET;
        SourceSync.sync(getProject(), false);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertTrue("자동으로 가져올 때는 브라우저를 열지 않는다", authorization.isEmpty());
        sync();
        assertEquals("SHEET_1", authorization.get("file_ids"));
        assertEquals("Course", service().terms().getLast().code());
    }

    public void test권한이_없는_시트는_다시_고르게_한다() throws Exception {
        VirtualFile file = connected();
        String before = VfsUtilCore.loadText(file);
        authorization = Map.of();
        sheetStatus = 404;
        redirectExtra = "&error=access_denied";
        // 다시 고르지 않고 취소하면 오류를 알리고 사본은 그대로 둔다
        TestDialogManager.setTestDialog(TestDialog.OK);
        sync();
        assertEquals("SHEET_1", authorization.get("file_ids"));
        assertEquals(before, VfsUtilCore.loadText(file));
    }

    private GoogleClient.Endpoints endpoints() {
        String url = "http://127.0.0.1:" + google.getAddress().getPort();
        return new GoogleClient.Endpoints(url + "/auth", url + "/token", url + "/sheets");
    }

    public void test브라우저에서_취소하면_오류로_끝난다() throws Exception {
        redirectExtra = "&error=access_denied";
        var result = com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread(
                () -> GoogleClient.getInstance().pick(null, new EmptyProgressIndicator()));
        try {
            result.get(10, TimeUnit.SECONDS);
            fail();
        } catch (java.util.concurrent.ExecutionException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("access_denied"));
        }
        assertFalse(GoogleClient.getInstance().signedIn());
    }

    public void test플러그인에_든_앱으로_설정_없이_로그인한다() throws Exception {
        AiSettings.getInstance().getState().googleClientId = "";
        GoogleClient google = GoogleClient.getInstance();
        google.bundleForTest(null);
        assertFalse(google.configured());
        google.bundleForTest(new GoogleClient.App("bundled", "비밀"));
        assertTrue(google.configured());
        connected();
        assertEquals("bundled", authorization.get("client_id"));
        assertTrue(google.signedIn());

        // 직접 등록한 앱이 있으면 그것을 쓰고, 다른 앱으로 받은 로그인은 쓰지 않는다
        AiSettings.getInstance().getState().googleClientId = "client";
        assertFalse(google.signedIn());
        sync();
        assertEquals("client", authorization.get("client_id"));
        assertTrue(google.signedIn());

        // 로그아웃해도 연결과 사본은 남는다
        new GoogleSheetSource().signOut();
        assertFalse(google.signedIn());
        assertNotNull(service().link());
        assertEquals("Course", service().terms().getLast().code());
    }

    public void test시트를_고르지_않고_로그인만_한다() throws Exception {
        GoogleClient google = GoogleClient.getInstance();
        redirectExtra = "&code=C";
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread(() -> {
            new GoogleSheetSource().signIn(new com.intellij.openapi.progress.EmptyProgressIndicator());
            return null;
        }).get();
        assertTrue(google.signedIn());
        assertFalse(authorization.containsKey("trigger_onepick"));
        assertEquals("https://www.googleapis.com/auth/drive.file", authorization.get("scope"));

        // 연결할 때는 시트를 골라야 한다
        redirectExtra = "";
        connected();
        assertEquals("true", authorization.get("trigger_onepick"));
        google.signOut();
        redirectExtra = "&error=access_denied";
        try {
            google.signIn(new com.intellij.openapi.progress.EmptyProgressIndicator());
            fail();
        } catch (java.io.IOException e) {
            assertFalse(google.signedIn());
        }
    }

    public void test설정에서_앱을_바꾸면_앞의_로그인을_지운다() throws Exception {
        connected();
        var page = new io.github.ubiquitous.settings.AiConfigurable();
        var own = com.intellij.util.ui.UIUtil.findComponentsOfType(page.createComponent(), com.intellij.ui.components.JBCheckBox.class).stream()
                .filter(box -> box.getText().contains("구글")).findFirst().orElseThrow();
        page.reset();
        assertFalse(page.isModified());
        assertTrue(own.isSelected());
        own.doClick();
        assertTrue(page.isModified());
        page.apply();
        assertEquals("", AiSettings.getInstance().getState().googleClientId);
        PlatformTestUtil.waitWithEventsDispatching("로그인이 지워지지 않았다", () -> {
            AiSettings.getInstance().getState().googleClientId = "client";
            boolean gone = !GoogleClient.getInstance().signedIn();
            AiSettings.getInstance().getState().googleClientId = "";
            return gone;
        }, 5);
        assertFalse(page.isModified());
    }

    private static Map<String, String> query(String text) {
        Map<String, String> values = new HashMap<>();
        for (String pair : text.split("&")) {
            String[] parts = pair.split("=", 2);
            values.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return values;
    }

    private static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            google.stop(0);
            GoogleClient.getInstance().signOut();
            GoogleClient.saveSecret("client", null);
            GoogleClient.getInstance().bundleForTest(null);
            AiSettings.getInstance().loadState(new AiSettings.Data());
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }
}
