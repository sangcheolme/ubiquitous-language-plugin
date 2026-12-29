package io.github.ubiquitous.discover;

import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.ubiquitous.ai.Provider;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Set;

public class TermDiscoveryTest extends BasePlatformTestCase {

    @Override
    protected void tearDown() throws Exception {
        try {
            AiSettings.getInstance().loadState(new AiSettings.Data());
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    private static Vocabulary.Candidate find(Vocabulary vocabulary, String name) {
        return vocabulary.candidates(Set.of()).stream().filter(candidate -> candidate.name().equals(name)).findFirst().orElse(null);
    }

    public void testStripsTechnicalWordsAndCollectsSingulars() {
        assertEquals(List.of("enrollment"), Vocabulary.words("EnrollmentServiceImpl"));
        assertEquals(List.of("enrollment"), Vocabulary.words("findAllEnrollments"));
        assertEquals(List.of("order", "line"), Vocabulary.words("MAX_ORDER_LINES"));
        assertEquals(List.of("category"), Vocabulary.words("categories"));
        assertEquals(List.of("course"), Vocabulary.words("courses"));
        assertEquals(List.of("address"), Vocabulary.words("addresses"));
        assertEquals(List.of(), Vocabulary.words("getId"));
    }

    public void testCollectsDeclarationsAndTheCommentsAbove() {
        Vocabulary vocabulary = new Vocabulary();
        vocabulary.add("a/Enrollment.java", """
                /* Copyright Example Corp */
                package a;
                import java.util.Coupon;
                /**
                 * 회원이 강의를 신청한 <b>기록</b>.
                 * @author someone
                 */
                @Entity
                public class Enrollment {
                    private Course course; // 신청한 강의
                    private String apiKey = "secret Refund refund;";
                    // Invoice invoice = old;
                    public List<Course> findCourses(Discount discount) { return courses; }
                }
                """);
        vocabulary.add("b.kt", "data class EnrollmentRequest(val course: Course)\nfun enroll(member: Member) {}\n");
        vocabulary.add("c.sql", "create table if not exists enrollments (id int);\n");
        Vocabulary.Candidate enrollment = find(vocabulary, "Enrollment");
        assertEquals(3, enrollment.files());
        assertTrue(enrollment.type());
        assertEquals("a/Enrollment.java", enrollment.path());
        assertEquals(List.of("회원이 강의를 신청한 기록."), enrollment.comments());
        assertEquals(List.of("Enrollment", "EnrollmentRequest", "enrollments"), enrollment.names());
        assertEquals(List.of("신청한 강의"), find(vocabulary, "Course").comments());
        assertNotNull(find(vocabulary, "Discount"));
        assertNotNull(find(vocabulary, "Member"));
        // Imports, strings, commented-out code and license text are not sent
        for (String name : List.of("Coupon", "Refund", "Invoice")) assertNull(name, find(vocabulary, name));
        String sent = TermDiscovery.prompt(vocabulary.candidates(Set.of()), List.of());
        for (String text : List.of("secret", "Copyright", "Invoice", "someone")) assertFalse(text, sent.contains(text));
        assertEquals("Enrollment", vocabulary.candidates(Set.of()).getFirst().name());
        assertFalse(vocabulary.candidates(Set.of("enrollment")).stream().anyMatch(candidate -> candidate.name().equals("Enrollment")));
    }

    public void testCollectsDeclarationsOfMoreLanguages() {
        Vocabulary vocabulary = new Vocabulary();
        vocabulary.add("a.cpp", "#include <refund.h>\nclass Course {\n  Student *student;\n  void enroll(const Coupon& coupon);\n};\n");
        vocabulary.add("a.m", "@interface Lecture : NSObject\n- (void)attend:(int)n;\n@end\n");
        vocabulary.add("a.ex", "defmodule Shop.Invoice do\n  def settle(x) do\n");
        List<String> names = vocabulary.candidates(Set.of()).stream().map(Vocabulary.Candidate::name).toList();
        for (String name : List.of("Course", "Student", "Enroll", "Coupon", "Lecture", "Attend", "Invoice", "Settle"))
            assertTrue(name + names, names.contains(name));
        Vocabulary python = new Vocabulary();
        python.add("a.py", "# define a refund\nclass Refund:\n");
        assertEquals(List.of("define a refund"), python.candidates(Set.of()).getFirst().comments());
        // An include line is not a comment
        assertTrue(vocabulary.candidates(Set.of()).stream().allMatch(candidate -> candidate.comments().isEmpty()));
    }

    public void testManyFilesDoNotTakeLong() {
        Vocabulary vocabulary = new Vocabulary();
        // A line that makes a regular expression backtrack, and minified code
        String hard = "a".repeat(480) + "\n" + "Map<String, ".repeat(35) + "\n" + "a b ".repeat(110) + "\n" + "x".repeat(100_000)
                + "\n\"" + "\\\\".repeat(200) + "\n";
        long start = System.nanoTime();
        for (int i = 0; i < 5_000; i++) {
            String name = "Thing" + (char) ('A' + i % 26) + (char) ('a' + i / 26 % 26) + "zone";
            vocabulary.add("f" + i, "/** 설명 */\nclass " + name + "Service {\n"
                    + "    private final Course course; // 강의\n    public void find(Member member) {}\n".repeat(50) + "}\n"
                    + (i % 50 == 0 ? hard : ""));
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println("SCAN " + ms + "ms " + vocabulary.candidates(Set.of()).size());
        assertEquals(5_000, find(vocabulary, "Course").files());
        // Usually 3 to 5 seconds. Backtracking would take far longer, and a CI server can be slow.
        assertTrue(ms + "ms", ms < 60_000);
    }

    public void testDoesNotReadSecretsOrFilesOtherThanCode() {
        myFixture.addFileToProject("a/Course.java", "class Course {}");
        myFixture.addFileToProject(".env.sql", "create table Leaked (id int);");
        myFixture.addFileToProject("notes.txt", "class Memo {}");
        // In the test project every folder is a source folder
        Vocabulary vocabulary = TermDiscovery.scan(getProject());
        assertEquals(List.of("Course"), vocabulary.candidates(Set.of()).stream().map(Vocabulary.Candidate::name).toList());
        assertEquals(1, vocabulary.files());
    }

    public void testDropsDraftsWithoutEvidenceAndDuplicates() {
        Vocabulary vocabulary = new Vocabulary();
        vocabulary.add("a.java", "class Member {}\nclass User {}\nclass Course {}\nclass Order {}\n");
        List<Draft> drafts = Draft.parse("""
                {"terms":[
                {"type":"entity","word":"회원","code":"Member","description":"가입한 사람","from":["Member","User"]},
                {"word":"강의","code":"Course","description":"","from":["course"]},
                {"word":"환불","code":"Refund","description":"x","from":["Refund"]},
                {"word":"주문","code":"Order","description":"x","from":["Order"]},
                {"word":"회원","code":"Person","description":"x","from":["Member"]},
                {"word":"","code":"Order2","description":"x","from":["Order"]}]}""",
                vocabulary.candidates(Set.of()), List.of(new Term("구매", "Order", "")));
        assertEquals(List.of("Member", "Course"), drafts.stream().map(draft -> draft.term().code()).toList());
        assertEquals("엔티티", drafts.getFirst().term().get(io.github.ubiquitous.glossary.GlossaryMarkdown.TYPE));
        assertEquals(2, drafts.getFirst().from().size());
        assertThrows(IllegalArgumentException.class, () -> Draft.parse("[]", List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> Draft.parse("{}", List.of(), List.of()));
    }

    public void testCreatesAMissingFileAndDoesNotSaveDuplicates() throws Exception {
        assertNull(GlossaryService.getInstance(getProject()).findFile());
        TermDiscovery.save(getProject(), List.of(new Term("회원", "Member", "가입한 사람"), new Term("강의", "Course", "")));
        GlossaryService glossary = GlossaryService.getInstance(getProject());
        assertEquals("glossary.md", glossary.findFile().getName());
        assertEquals(List.of("분류", "명칭", "영문명", "설명"), glossary.columns().stream().map(glossary::title).toList());
        assertThrows(IOException.class, () -> TermDiscovery.save(getProject(),
                List.of(new Term("쿠폰", "Coupon", ""), new Term("멤버", "Member", ""))));
        assertEquals(2, glossary.terms().size());
    }

    public void testDoesNotStartTwiceAtOnce() {
        int[] shown = {0};
        TestDialog old = TestDialogManager.setTestDialog(message -> {
            // Without the check this would open another window each time
            if (shown[0]++ < 5) TermDiscovery.start(getProject(), () -> {});
            return Messages.OK;
        });
        try {
            TermDiscovery.start(getProject(), () -> {});
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
            assertEquals(1, shown[0]);
            // It can be started again after it has finished
            TermDiscovery.start(getProject(), () -> {});
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
            assertEquals(2, shown[0]);
        } finally {
            TestDialogManager.setTestDialog(old);
        }
    }

    public void testSelectsNoDraftsAtFirst() {
        Vocabulary vocabulary = new Vocabulary();
        vocabulary.add("a.java", "class Member {}");
        DraftDialog dialog = new DraftDialog(getProject(),
                List.of(new Draft(new Term("회원", "Member", ""), vocabulary.candidates(Set.of()))));
        try {
            assertEquals(List.of(), dialog.selected());
            assertNotNull(dialog.doValidate());
        } finally {
            dialog.close(0);
        }
    }

    public void testReadsDraftsOfAFakeCli() throws Exception {
        File script = FileUtil.createTempFile("claude", ".sh");
        FileUtil.writeToFile(script, """
                #!/bin/sh
                read -r line
                case "$line" in *'- Member (type, 1 file)'*) ;; *) exit 3;; esac
                echo '{"type":"result","structured_output":{"terms":[{"word":"회원","code":"Member","description":"","from":["Member"]}]}}'
                """);
        assertTrue(script.setExecutable(true));
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = script.getPath();
        Vocabulary vocabulary = new Vocabulary();
        vocabulary.add("a.java", "class Member {}");
        List<Vocabulary.Candidate> candidates = vocabulary.candidates(Set.of());
        assertEquals("회원", TermDiscovery.ask(candidates, List.of(), TermDiscovery.prompt(candidates, List.of()),
                new EmptyProgressIndicator()).getFirst().term().word());
    }

    /** Calls the signed-in Claude account for real, only with LIVE_AI=1. */
    public void testLiveClaudeDraftsTerms() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        Vocabulary vocabulary = new Vocabulary();
        vocabulary.add("Member.java", "/** 서비스에 가입한 회원. */\nclass Member { String email; }\n");
        vocabulary.add("Course.java", "/** 회원이 구매해 수강하는 강의. */\nclass Course { String title; int price; }\n");
        vocabulary.add("Enrollment.java", "/** 회원이 강의를 수강 신청한 기록. */\nclass Enrollment { Member member; Course course; }\n");
        vocabulary.add("EnrollmentService.java",
                "class EnrollmentService { EnrollmentRepository repository; void enroll(Member member, Course course) {} }\n");
        vocabulary.add("UserController.java", "/** 회원 정보를 조회한다. */\nclass UserController { MemberRepository repository; User user; }\n");
        vocabulary.add("Settlement.java", "class Settlement { long amount; }\nclass JwtTokenProvider {}\nclass RedisLockAspect {}\n");
        List<Vocabulary.Candidate> candidates = vocabulary.candidates(Set.of());
        long start = System.nanoTime();
        // Gets the raw text so that the response can be checked before it is corrected
        String prompt = TermDiscovery.prompt(candidates, List.of());
        List<String> answers = new java.util.ArrayList<>();
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            List<java.util.concurrent.Callable<String>> asks =
                    java.util.Collections.nCopies(4, () -> io.github.ubiquitous.ai.AiClient.discover(prompt, new EmptyProgressIndicator()));
            for (var answer : pool.invokeAll(asks)) answers.add(answer.get());
        }
        for (String answer : answers) {
            System.out.println("LIVE-TYPES " + java.util.regex.Pattern.compile("\"type\":\\s*\"([^\"]*)\"").matcher(answer).results()
                    .map(each -> each.group(1)).toList());
            for (Draft draft : Draft.parse(answer, candidates, List.of())) {
                assertTrue(draft.term().toString(), Set.of("엔티티", "속성", "상태", "행위")
                        .contains(draft.term().get(io.github.ubiquitous.glossary.GlossaryMarkdown.TYPE)));
            }
        }
        List<Draft> drafts = Draft.parse(answers.getFirst(), candidates, List.of());
        System.out.println("LIVE-DISCOVER " + (System.nanoTime() - start) / 1_000_000 + "ms");
        for (Draft draft : drafts) System.out.println("LIVE-DISCOVER " + draft.term());
        List<String> codes = drafts.stream().map(draft -> draft.term().code()).toList();
        assertTrue(codes.toString(), codes.containsAll(List.of("Member", "Course", "Enrollment")));
        assertFalse(codes.toString(), codes.stream().anyMatch(code -> code.contains("Jwt") || code.contains("Redis")));
        assertEquals("회원", drafts.get(codes.indexOf("Member")).term().word());
    }
}
