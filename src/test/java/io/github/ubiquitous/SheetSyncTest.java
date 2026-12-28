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
import io.github.ubiquitous.source.ConnectDialog;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.SourceLink;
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
import java.util.Set;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;

/**
 * Checks everything from sign-in to saving the file with a server that imitates Google. No real Google account is used.
 */
public class SheetSyncTest extends BasePlatformTestCase {

    private static final String FILE = "---\ntags: a\n---\n\n# 용어 사전\n\n설명 글\n\n| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n\n## 다른 글\n";
    private static final String SHEET =
            "[[\"우리 팀 용어\"],[],[\"용어\",\"코드\",\"\",\"담당\"],[\"회원\",\"Member\",\"x\",\"a|b\"],[\"강의\",\"Course\"],[],[\"쿠폰\"]]";

    private final List<String> requests = new ArrayList<>();
    private HttpServer google;
    private volatile String values = SHEET, redirectExtra = "";
    private volatile int sheetStatus = 200, writeStatus = 200;
    /** The request before which someone inserts a row above 회원. */
    private volatile String shiftBefore = "none";
    /** The rows with marks, by the value of the mark. */
    private final Map<String, Integer> marks = new HashMap<>();
    private volatile boolean refreshFails;
    private Map<String, String> authorization = Map.of();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        com.intellij.openapi.util.registry.Registry.get(GlossarySource.EXPERIMENTAL).setValue(true, getTestRootDisposable());
        google = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        google.createContext("/", exchange -> {
            String path = exchange.getRequestURI().toString(),
                    body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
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
                answer = valid ? "{\"access_token\":\"A\",\"expires_in\":3600" + (refresh ? "" : ",\"refresh_token\":\"R\"")
                        + "}" : "{\"error\":\"invalid_grant\"}";
            } else if (!"Bearer A".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                status = 401;
                answer = "{}";
            } else if (sheetStatus != 200) {
                status = sheetStatus;
                answer = "{\"error\":{\"message\":\"막힘\"}}";
            } else if (path.endsWith(":batchUpdate")) {
                shift(body);
                status = writeStatus;
                if (status == 200) {
                    // Google applies all requests or none
                    Map<String, Integer> changed = new HashMap<>(marks);
                    try {
                        values = FakeSheet.apply(values, body, changed);
                        marks.clear();
                        marks.putAll(changed);
                    } catch (IllegalStateException e) {
                        status = 400;
                    }
                }
                answer = "{}";
            } else if (path.contains("/values:")) {
                shift(path);
                if (path.endsWith("values:batchUpdateByDataFilter")) values = FakeSheet.applyMarked(values, body, marks);
                answer = path.endsWith("values:batchGetByDataFilter") ? FakeSheet.marked(values, body, marks) : "{}";
            } else {
                answer = path.contains("/values/") ? "{\"values\":" + values + "}"
                        : "{\"sheets\":[{\"properties\":{\"sheetId\":7,\"title\":\"팀's "
                        + "용어\",\"gridProperties\":{\"columnCount\":4}}},{\"properties\":{\"sheetId\":8,\"title\":\"차트\",\"sheetType\":\"OBJECT\"}}]}";
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        google.start();
        String url = "http://127.0.0.1:" + google.getAddress().getPort();
        GoogleClient.getInstance().bundleForTest(new GoogleClient.App("client", "비밀"));
        GoogleClient.getInstance().signOut();
        GoogleClient.getInstance().replaceForTest(new GoogleClient.Endpoints(url + "/auth", url + "/token", url + "/sheets"), this::browse);
    }

    private void shift(String request) {
        if (!request.contains(shiftBefore)) return;
        shiftBefore = "none";
        values = values.replace("[\"회원\"", "[\"수료\",\"Completion\"],[\"회원\"");
        // Marks follow their rows
        marks.replaceAll((mark, line) -> line + 1);
    }

    /** Sends the user back to the IDE as if a sheet was chosen in the browser. */
    private void browse(String url) {
        authorization = query(URI.create(url).getRawQuery());
        ForkJoinPool.commonPool().execute(() -> {
            String back = authorization.get("redirect_uri");
            assertEquals(404, visit(back + "/?state=wrong&code=evil&picked_file_ids=evil"));
            visit(back + "/?state=" + authorization.get("state")
                    + (redirectExtra.isEmpty() ? "&code=C&picked_file_ids=SHEET_1" : redirectExtra));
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

    /** Merging two branches that fetched the source at different times conflicts on the hash. */
    public void testAFileWithConflictMarksIsLeftAlone() throws Exception {
        VirtualFile file = connected();
        String text = VfsUtilCore.loadText(file);
        String mark = text.lines().filter(line -> line.startsWith("<!-- ubiquitous-language")).findFirst().orElseThrow();
        String conflict = text.replace(mark, "<<<<<<< HEAD\n" + mark + "\n=======\n" + mark.replaceAll("hash=\\w+", "hash=abc")
                + "\n>>>>>>> feature");
        write(file, conflict);
        sync();
        assertEquals(conflict, VfsUtilCore.loadText(file));
        for (com.intellij.util.ThrowableRunnable<IOException> work : List.<com.intellij.util.ThrowableRunnable<IOException>>of(
                () -> service().delete(List.of(service().terms().getFirst())), () -> service().disconnect())) {
            try {
                work.run();
                fail();
            } catch (IOException e) {
                assertEquals(Texts.get("source.conflict"), e.getMessage());
            }
        }
        assertEquals(conflict, VfsUtilCore.loadText(file));
        write(file, text);
        sync();
        assertEquals(text, VfsUtilCore.loadText(file));
    }

    public void testLinkingASheetReplacesOnlyTheTable() throws Exception {
        VirtualFile file = connected();
        String text = VfsUtilCore.loadText(file);
        assertTrue(text, text.startsWith("---\ntags: a\n---\n\n# 용어 사전\n\n설명 글\n\n<!-- ubiquitous-language source=google-sheet "
                + "location=SHEET_1/7 hash="));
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
        // Requests access only to chosen files, and keeps quotes in tab names
        assertEquals("https://www.googleapis.com/auth/drive.file", authorization.get("scope"));
        assertEquals("true", authorization.get("trigger_onepick"));
        assertTrue(requests.toString(), requests.stream()
                .anyMatch(request -> request.startsWith("/sheets/SHEET_1/values/%27%ED%8C%80%27%27s")));
    }

    public void testCopyFollowsTheSheetAndStaysWhenEqual() throws Exception {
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

    public void testEditsInTheWindowAreSavedToTheSheetAndTheCopy() throws Exception {
        VirtualFile file = connected();
        GlossaryService service = service();
        service.update(service.terms().getLast(), "@code", "=Lecture|1");
        // The title and blank row above the table and the note in the untitled column stay
        assertEquals("[[\"우리 팀 용어\"],[],[\"용어\",\"코드\",\"\",\"담당\"],[\"회원\",\"Member\",\"x\",\"a|b\"],[\"강의\",\"=Lecture|1\"],[],[\"쿠폰\"]]", values);
        assertEquals("=Lecture|1", service.terms().getLast().code());

        service.add(List.of(new Term("후기", "Review", "강의 평가", -1, Map.of("담당", "운영"))));
        assertTrue(values, values.startsWith("[[\"우리 팀 용어\"],[],[\"용어\",\"코드\",\"\",\"담당\",\"설명\"]"));
        assertTrue(values, values.endsWith("[\"쿠폰\"],[\"후기\",\"Review\",\"\",\"운영\",\"강의 평가\"]]"));
        // Adds columns first when there are not enough
        assertTrue(requests.toString(), requests.stream().anyMatch(request -> request.contains("appendDimension")));

        service.delete(List.of(service.terms().get(0), service.terms().get(1)));
        assertEquals(List.of("Review"), service.terms().stream().map(Term::code).toList());
        assertFalse(values, values.contains("Member") || values.contains("Lecture"));
        assertTrue(values, values.contains("우리 팀 용어") && values.contains("쿠폰"));
        assertFalse(service.copyEdited());
        assertTrue(VfsUtilCore.loadText(file).contains("| 후기 | Review | 운영 | 강의 평가 |"));
    }

    public void testCopyIsCorrectAfterDeletingTheLastTerm() throws Exception {
        values = "[[\"용어\",\"코드\"],[\"회원\",\"Member\"]]";
        connected();
        service().delete(service().terms());
        assertEquals("[[\"용어\",\"코드\"]]", values);
        assertEquals(0, service().terms().size());
        assertNotNull(service().link());
        service().add(List.of(new Term("강의", "Course", "")));
        assertEquals("[[\"용어\",\"코드\"],[\"강의\",\"Course\"]]", values);
    }

    public void testDoesNotOverwriteWhatOthersEdited() throws Exception {
        connected();
        Term course = service().terms().getLast();
        // If other terms changed and rows moved, those changes are included
        values = values.replace("[\"회원\",\"Member\"", "[\"수료\",\"Completion\"],[\"회원\",\"Student\"");
        service().update(course, "담당", "콘텐츠");
        assertEquals(List.of("Completion", "Student", "Course"), service().terms().stream().map(Term::code).toList());
        assertTrue(values, values.contains("[\"강의\",\"Course\",\"\",\"콘텐츠\"]") && values.contains("Student"));

        // If the same term changed, does not save and shows the latest content
        Term stale = service().terms().getLast();
        values = values.replace("Course", "Lecture");
        String before = values;
        assertThrows(IOException.class, () -> service().update(stale, "담당", "운영"));
        assertEquals(before, values);
        assertEquals("Lecture", service().terms().getLast().code());
    }

    public void testWarnsWhenRowsMoveDuringSaving() throws Exception {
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
        shiftBefore = "appendCells";
        service().add(List.of(new Term("후기", "Review", "")));
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst(), warnings.getFirst().contains("맞는 용어에 저장됐는지"));
    }

    public void testEditsFollowRowsThatMoveDuringSaving() throws Exception {
        connected();
        service().add(List.of(new Term("후기", "Review", "")));
        // Moved before the row was marked, so the mark is on another term
        String before = values;
        shiftBefore = "createDeveloperMetadata";
        IOException error = null;
        try {
            service().update(service().terms().getLast(), "담당", "운영");
        } catch (IOException e) {
            error = e;
        }
        assertNotNull(error);
        assertTrue(error.getMessage(), error.getMessage().contains("그사이"));
        assertEquals(before.replace("[\"회원\"", "[\"수료\",\"Completion\"],[\"회원\""), values);
        assertTrue(marks.isEmpty());

        // Moved after the check, so the edit follows the mark
        shiftBefore = "batchUpdateByDataFilter";
        Term review = service().terms().getLast();
        service().update(review, Map.of("담당", "=운영", "@code", "Rating"));
        assertTrue(values, values.contains("[\"후기\",\"Rating\",\"\",\"=운영\"]"));
        assertEquals("Rating", service().terms().getLast().code());
        assertTrue(marks.isEmpty());

        // An empty value clears the cell, and the untitled column stays
        service().update(service().terms().stream().filter(term -> term.word().equals("회원")).findFirst().orElseThrow(), "담당", "");
        assertTrue(values, values.contains("[\"회원\",\"Member\",\"x\"]"));
    }

    public void testDeletesNoOtherTermWhenRowsMove() throws Exception {
        connected();
        service().add(List.of(new Term("후기", "Review", ""), new Term("쿠폰", "Coupon", "")));
        String inserted = "[\"수료\",\"Completion\"],";
        List<String> warnings = new ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(Notification notification) {
                warnings.add(notification.getContent());
            }
        });
        // Before the rows are marked, and between marking and checking
        for (String moment : List.of("createDeveloperMetadata", "batchGetByDataFilter")) {
            String before = values;
            shiftBefore = moment;
            List<Term> middle = service().terms().stream().filter(term -> Set.of("Member", "Review").contains(term.code())).toList();
            assertEquals(2, middle.size());
            try {
                service().delete(middle);
                fail(moment);
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("그사이"));
            }
            assertEquals("none", shiftBefore);
            assertEquals(before.replace("[\"회원\"", inserted + "[\"회원\""), values);
            assertTrue(marks.toString(), marks.isEmpty());
            values = before;
            SourceSync.sync(getProject(), true);
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(List.of(), warnings);

        // Google cannot refuse a move after the check, so the user is told to look at the sheet
        String original = values;
        shiftBefore = "deleteDimension";
        service().delete(service().terms().stream().filter(term -> Set.of("Member", "Review").contains(term.code())).toList());
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals("none", shiftBefore);
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst(), warnings.getFirst().contains("맞는 용어에 저장됐는지"));
        assertTrue(marks.toString(), marks.isEmpty());
        values = original;
        SourceSync.sync(getProject(), true);

        // Without a move, only the chosen terms disappear
        service().delete(service().terms().stream().filter(term -> Set.of("Member", "Review").contains(term.code())).toList());
        assertEquals(List.of("Course", "Coupon"), service().terms().stream().map(Term::code).toList());
        assertFalse(values, values.contains("Member") || values.contains("Review"));
        assertTrue(marks.toString(), marks.isEmpty());
    }

    public void testDoesNotAddATermSomeoneElseJustAdded() throws Exception {
        connected();
        values = values.replace("[\"회원\"", "[\"환불\",\"Refund\"],[\"회원\"");
        String before = values;
        // The word is the same but the code name is not, and the user has not seen the other term yet
        assertThrows(IOException.class, () -> service().add(List.of(new Term("환불", "MoneyBack", ""))));
        assertEquals(before, values);
        assertTrue(service().terms().stream().anyMatch(term -> term.code().equals("Refund")));
        assertThrows(IOException.class, () -> service().add(List.of(new Term("환불", "refund", ""))));
        assertEquals(before, values);
        // Once the term is known, a second code name for the same word is the user's choice
        service().add(List.of(new Term("환불", "MoneyBack", "")));
        assertTrue(values, values.contains("MoneyBack"));
    }

    public void testCopyDoesNotDependOnTheUiLanguage() throws Exception {
        VirtualFile file = connected();
        String before = VfsUtilCore.loadText(file);
        AiSettings.getInstance().getState().language = "en";
        sync();
        assertEquals(before, VfsUtilCore.loadText(file));
    }

    public void testCopyStaysWhenSavingToTheSheetFails() throws Exception {
        VirtualFile file = connected();
        String before = VfsUtilCore.loadText(file);
        for (int status : new int[]{403, 404, 500}) {
            writeStatus = status;
            assertThrows(IOException.class, () -> service().add(List.of(new Term("a", "A", ""))));
            assertEquals(before, VfsUtilCore.loadText(file));
        }
        assertEquals(SHEET, values);
        // Edits made directly in the file have to be dealt with first
        writeStatus = 200;
        write(file, before.replace("Course", "Lesson"));
        assertThrows(IOException.class, () -> service().add(List.of(new Term("a", "A", ""))));
        assertEquals(SHEET, values);
    }

    public void testGoingBackToTheFileDoesNotChangeTheSheet() throws Exception {
        VirtualFile file = connected();
        service().disconnect();
        assertNull(service().link());
        assertFalse(VfsUtilCore.loadText(file).contains("docs.google.com"));
        service().add(List.of(new Term("a", "A", "")));
        assertEquals(3, service().terms().size());
        assertEquals(SHEET, values);
    }

    /** The visible text. Collects only labels, not hints. */
    private static String text(javax.swing.JEditorPane pane) {
        try {
            return pane.getDocument().getText(0, pane.getDocument().getLength());
        } catch (javax.swing.text.BadLocationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> labels(java.awt.Container panel) {
        List<String> labels = new ArrayList<>();
        for (java.awt.Component each : panel.getComponents()) {
            if (!each.isVisible()) continue;
            if (each instanceof javax.swing.JLabel label && !label.getText().isBlank()) labels.add(label.getText());
            if (each instanceof java.awt.Container inner && !(each instanceof com.intellij.openapi.ui.ComboBox))
                labels.addAll(labels(inner));
        }
        return labels;
    }

    private static void click(javax.swing.JComponent panel, String text) {
        com.intellij.util.ui.UIUtil.findComponentsOfType(panel, javax.swing.JButton.class).stream()
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow().doClick();
    }

    public void testChangesTheSourceInTheSettings() throws Exception {
        VirtualFile file = myFixture.addFileToProject("glossary.md", FILE).getVirtualFile();
        var settings = new io.github.ubiquitous.settings.GlossaryConfigurable(getProject());
        var panel = settings.createComponent();
        var box = com.intellij.util.ui.UIUtil.findComponentOfType(panel, com.intellij.openapi.ui.ComboBox.class);
        settings.reset();
        // With the project file as the source, does not ask about sign-in or a table
        assertEquals(List.of("용어 원본:", "프로젝트 파일", "경로:"), labels(panel));
        assertEquals(4, box.getItemCount());
        assertEquals("프로젝트 파일", box.getItem().toString());
        assertFalse(settings.isModified());

        // Selecting without applying does not even start a sign-in
        box.setSelectedIndex(1);
        assertTrue(settings.isModified());
        assertTrue(authorization.isEmpty());
        // Cannot be applied before a table is chosen, and choosing alone does not change the file
        assertThrows(com.intellij.openapi.options.ConfigurationException.class, settings::apply);
        click(panel, "표 선택…");
        assertFalse(authorization.isEmpty());
        assertNull(service().link());
        assertEquals(FILE, VfsUtilCore.loadText(file));
        assertTrue(labels(panel).toString(), labels(panel).containsAll(List.of("용어 2개", "사본 파일")));
        settings.apply();
        assertEquals("google-sheet", service().link().sourceId());
        assertEquals("구글 시트", box.getItem().toString());
        assertFalse(settings.isModified());

        // When going back is cancelled, the page shows the current source too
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

    public void testShowsUnverifiedSourcesOnlyWhenLinked() {
        var experimental = com.intellij.openapi.util.registry.Registry.get(GlossarySource.EXPERIMENTAL);
        experimental.setValue(false);
        assertEquals(List.of("google-sheet", "notion"), GlossarySource.available(null).stream().map(GlossarySource::id).toList());
        // A build without the Google app cannot sign in
        GoogleClient.getInstance().bundleForTest(null);
        assertEquals(List.of("notion"), GlossarySource.available(null).stream().map(GlossarySource::id).toList());
        assertTrue(GlossarySource.available("google-sheet").stream().anyMatch(source -> source.id().equals("google-sheet")));
        experimental.setValue(true);
        assertEquals(3, GlossarySource.available(null).size());
    }

    public void testReportsABrokenSourceLocationInTheFile() throws Exception {
        for (String broken : List.of("google-sheet SHEET", "google-sheet SHEET/", "google-sheet SHEET/99999999999",
                "confluence team.atlassian.net",
                "confluence evil.com/123/n1", "confluence team.atlassian.net/123", "notion abc", "notion a/b/c")) {
            String[] parts = broken.split(" ");
            assertThrows(IOException.class, () -> new SourceLink(parts[0], parts[1], "0").source());
        }
        for (String valid : List.of("google-sheet SHEET_1/2147483647", "confluence team.atlassian.net/123/n1",
                "notion 0123abcd-0123-0123-0123-0123456789ab/0123abcd012301230123012345678901")) {
            String[] parts = valid.split(" ");
            assertEquals(parts[0], new SourceLink(parts[0], parts[1], "0").source().id());
        }
    }

    public void testChangingOnlyThePathShowsTheSourceOfThatFile() throws Exception {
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
            // The temporary file system uses relative paths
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

    public void testSettingsOpenWithABrokenSourceLocation() {
        for (String source : List.of("google-sheet location=broken", "confluence location=broken", "notion location=/")) {
            VirtualFile file = myFixture.addFileToProject("glossary.md",
                    "<!-- ubiquitous-language source=" + source + " hash=0 -->\n\n" + FILE).getVirtualFile();
            service().refresh(false);
            assertNotNull(source, service().link());
            var settings = new io.github.ubiquitous.settings.GlossaryConfigurable(getProject());
            var panel = settings.createComponent();
            settings.reset();
            assertTrue(source, com.intellij.util.ui.UIUtil.findComponentsOfType(panel, javax.swing.JEditorPane.class).stream()
                    .anyMatch(comment -> text(comment).contains("위치가 올바르지 않습니다")));
            assertFalse(settings.isModified());
            settings.disposeUIResources();
            com.intellij.openapi.application.WriteAction.run(() -> {
                try {
                    file.delete(this);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            service().refresh(false);
        }
    }

    /** Checks that a new source needs no change in shared code. */
    public void testAnotherSourceOnlyNeedsToBeRegistered() throws Exception {
        List<List<String>> rows = new ArrayList<>(List.of(List.of("Term", "Code"), List.of("Member", "Member")));
        GlossarySource memory = new GlossarySource() {
            public String id() { return "memory"; }
            public String name() { return "Memory"; }
            public String url(String location) { return "https://example.com/" + location; }
            public Map<String, String> logins() { return Map.of(); }
            public boolean ready(String location) { return true; }
            public void signOut(String login) { }
            public void signIn(javax.swing.JComponent parent) { }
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
        // Does not edit the copy when the source is not registered
        com.intellij.testFramework.ExtensionTestUtil.maskExtensions(GlossarySource.EP, List.of(), getTestRootDisposable());
        assertThrows(IOException.class, () -> service().add(List.of(new Term("Coupon", "", ""))));
        assertEquals(2, service().terms().size());
    }

    public void testAsksBeforeReplacingDirectEditsOfTheFile() throws Exception {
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
        // Aligning cell widths does not count as an edit
        write(file, VfsUtilCore.loadText(file).replace("| 강의 | Course |", "| 강의   | Course   |").replace("| --- |", "|------|"));
        assertFalse(service().copyEdited());
    }

    private void write(VirtualFile file, String text) {
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(getProject(), () ->
                com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(file).setText(text));
        com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().saveAllDocuments();
    }

    /** Registers a table in memory as a source. */
    private GlossarySource memory(List<List<String>> rows) {
        GlossarySource memory = new GlossarySource() {
            public String id() { return "memory"; }
            public String name() { return "Memory"; }
            public String url(String location) { return "https://example.com/" + location; }
            public Map<String, String> logins() { return Map.of(); }
            public boolean ready(String location) { return true; }
            public void signOut(String login) { }
            public void signIn(javax.swing.JComponent parent) { }
            public String connect(com.intellij.openapi.project.Project project, String wanted) { return "a"; }
            public Table read(String location) { return () -> List.copyOf(rows); }
            public void write(String location, Table before, TableChange change) throws IOException {
                if (writeStatus != 200) throw new IOException("save failed");
                assertEquals(List.of(), change.cells());
                List<String> header = new ArrayList<>(rows.getFirst());
                header.addAll(change.newColumns());
                rows.set(0, header);
                for (int i = 1; i < rows.size(); i++) {
                    List<String> row = new ArrayList<>(rows.get(i));
                    while (row.size() < header.size()) row.add("");
                    rows.set(i, row);
                }
                rows.addAll(change.newRows());
            }
        };
        com.intellij.testFramework.ExtensionTestUtil.maskExtensions(GlossarySource.EP, List.of(memory), getTestRootDisposable());
        return memory;
    }

    private static final String LOCAL =
            "| 용어 | 코드 | 설명 | 담당 |\n|---|---|---|---|\n| 회원 | User | | |\n| 강의 | Course | 배우는 것 | 김 |\n| 쿠폰 | Coupon | | |\n";

    public void testAsksBeforeLinkingWhenContentWouldDisappear() throws Exception {
        List<List<String>> rows = new ArrayList<>(List.of(List.of("용어", "코드"), List.of("회원", "Member"), List.of("쿠폰", "Coupon")));
        GlossarySource memory = memory(rows);
        VirtualFile file = myFixture.addFileToProject("glossary.md", LOCAL).getVirtualFile();
        List<String> messages = new ArrayList<>();
        ConnectDialog.answerForTest(message -> {
            messages.add(message);
            return ConnectDialog.Answer.CANCEL;
        });
        SourceSync.connect(getProject(), memory);
        assertEquals(List.of("파일에만 있는 용어 1개가 있습니다. Memory에 올리지 않으면 파일에서 사라집니다.\n올리면 Memory에 새 열이 생깁니다: 설명, 담당\n"
                + "내용이 다른 용어 1개는 Memory의 내용으로 바뀝니다."), messages);
        assertEquals(LOCAL, VfsUtilCore.loadText(file));
        assertEquals(3, rows.size());

        // Does not link when saving fails
        ConnectDialog.answerForTest(message -> ConnectDialog.Answer.UPLOAD);
        writeStatus = 500;
        List<String> errors = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            errors.add(message);
            return com.intellij.openapi.ui.Messages.OK;
        });
        SourceSync.connect(getProject(), memory);
        assertEquals(List.of("save failed"), errors);
        assertNull(service().link());
        assertEquals(LOCAL, VfsUtilCore.loadText(file));

        // Uploads only terms that exist only in the file; terms that differ follow the source
        writeStatus = 200;
        SourceSync.connect(getProject(), memory);
        assertEquals(List.of(List.of("용어", "코드", "설명", "담당"), List.of("회원", "Member", "", ""), List.of("쿠폰", "Coupon", "", ""),
                List.of("강의", "Course", "배우는 것", "김")), rows);
        assertEquals("a", service().link().location());
        assertEquals(List.of("Member", "Coupon", "Course"), service().terms().stream().map(Term::code).toList());
        // Does not ask when the file and the source are equal
        ConnectDialog.answerForTest(message -> { throw new AssertionError(message); });
        SourceSync.connect(getProject(), memory);
    }

    public void testLinksWithoutUploading() throws Exception {
        List<List<String>> rows = new ArrayList<>(List.of(List.of("용어", "코드"), List.of("회원", "Member")));
        GlossarySource memory = memory(rows);
        myFixture.addFileToProject("glossary.md", LOCAL);
        ConnectDialog.answerForTest(message -> ConnectDialog.Answer.CONNECT);
        SourceSync.connect(getProject(), memory);
        assertEquals(2, rows.size());
        assertEquals(List.of("Member"), service().terms().stream().map(Term::code).toList());
    }

    public void testAsksAgainWhenTheSourceChangesDuringTheQuestion() throws Exception {
        List<List<String>> rows = new ArrayList<>(List.of(List.of("용어", "코드"), List.of("회원", "User"), List.of("쿠폰", "Coupon")));
        GlossarySource memory = memory(rows);
        myFixture.addFileToProject("glossary.md", LOCAL);
        List<String> messages = new ArrayList<>();
        ConnectDialog.answerForTest(message -> {
            messages.add(message);
            // Someone else added the same term first, with another code name
            if (messages.size() == 1) rows.add(List.of("강의", "Lecture"));
            return messages.size() == 1 ? ConnectDialog.Answer.UPLOAD : ConnectDialog.Answer.CANCEL;
        });
        SourceSync.connect(getProject(), memory);
        assertEquals(2, messages.size());
        assertEquals("내용이 다른 용어 1개는 Memory의 내용으로 바뀝니다.", messages.getLast());
        assertNull(service().link());
        assertEquals(4, rows.size());
    }

    public void testUploadsToASourceWithOnlyAHeader() throws Exception {
        List<List<String>> rows = new ArrayList<>(List.of(List.of("용어", "코드", "설명", "담당")));
        GlossarySource memory = memory(rows);
        myFixture.addFileToProject("glossary.md", LOCAL);
        ConnectDialog.answerForTest(message -> ConnectDialog.Answer.UPLOAD);
        SourceSync.connect(getProject(), memory);
        assertEquals(4, rows.size());
        assertEquals(3, service().terms().size());
    }

    public void testKeepsTheCopyWhenTheSheetIsBroken() throws Exception {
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

    public void testChoosesAgainWhenTheLoginExpires() throws Exception {
        connected();
        // Gets a new token with the stored login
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
        assertTrue("automatic fetching must not open the browser", authorization.isEmpty());
        sync();
        assertEquals("SHEET_1", authorization.get("file_ids"));
        assertEquals("Course", service().terms().getLast().code());
    }

    public void testChoosesAgainWhenTheSheetHasNoAccess() throws Exception {
        VirtualFile file = connected();
        String before = VfsUtilCore.loadText(file);
        authorization = Map.of();
        sheetStatus = 404;
        redirectExtra = "&error=access_denied";
        // If the user cancels instead of choosing again, reports the error and keeps the copy
        TestDialogManager.setTestDialog(TestDialog.OK);
        sync();
        assertEquals("SHEET_1", authorization.get("file_ids"));
        assertEquals(before, VfsUtilCore.loadText(file));
    }

    private GoogleClient.Endpoints endpoints() {
        String url = "http://127.0.0.1:" + google.getAddress().getPort();
        return new GoogleClient.Endpoints(url + "/auth", url + "/token", url + "/sheets");
    }

    public void testCancellingInTheBrowserEndsWithAnError() throws Exception {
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

    public void testSignsInWithTheBundledApp() throws Exception {
        GoogleClient google = GoogleClient.getInstance();
        connected();
        assertEquals("client", authorization.get("client_id"));
        assertTrue(google.signedIn());

        // A login received by another app is not used
        google.bundleForTest(new GoogleClient.App("other", "비밀"));
        assertFalse(google.signedIn());
        sync();
        assertEquals("other", authorization.get("client_id"));
        assertTrue(google.signedIn());

        // The link and the copy stay after signing out
        new GoogleSheetSource().signOut("");
        assertFalse(google.signedIn());
        assertNotNull(service().link());
        assertEquals("Course", service().terms().getLast().code());
    }

    public void testExplainsABuildWithoutTheGoogleApp() {
        GoogleClient.getInstance().bundleForTest(null);
        assertFalse(GoogleClient.getInstance().signedIn());
        List<String> messages = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            messages.add(message);
            return com.intellij.openapi.ui.Messages.CANCEL;
        });
        SourceSync.connect(getProject(), new GoogleSheetSource());
        assertNull(service().link());
        assertTrue(messages.toString(), messages.getFirst().contains("구글 앱이 들어 있지 않아"));
        assertTrue(authorization.isEmpty());
    }

    public void testSignsInWithoutChoosingASheet() throws Exception {
        GoogleClient google = GoogleClient.getInstance();
        redirectExtra = "&code=C";
        new GoogleSheetSource().signIn(new javax.swing.JPanel());
        assertTrue(google.signedIn());
        assertFalse(authorization.containsKey("trigger_onepick"));
        assertEquals("https://www.googleapis.com/auth/drive.file", authorization.get("scope"));

        // Linking requires choosing a sheet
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
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            google.stop(0);
            GoogleClient.getInstance().signOut();
            GoogleClient.getInstance().bundleForTest(null);
            AiSettings.getInstance().loadState(new AiSettings.Data());
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
            ConnectDialog.answerForTest(null);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }
}
