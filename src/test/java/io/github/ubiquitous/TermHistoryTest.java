package io.github.ubiquitous;

import io.github.ubiquitous.history.TermHistory;
import io.github.ubiquitous.history.TermHistory.Change;
import io.github.ubiquitous.history.TermHistory.Field;
import io.github.ubiquitous.history.TermHistory.Kind;
import io.github.ubiquitous.history.TermHistory.Version;
import junit.framework.TestCase;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

public class TermHistoryTest extends TestCase {

    private static final String HEAD = "# 용어\n\n| 한국어 | 영어 | 설명 | 담당 |\n|---|---|---|---|\n";

    /** Written newest first. The first is the current file, not committed yet. */
    private static List<Change> history(boolean complete, String... files) {
        List<Version> versions = new ArrayList<>();
        for (int i = 0; i < files.length; i++) versions.add(new Version(files[i], i == 0 ? null : new Date(files.length - i), "a", "m"
                + (files.length - i)));
        return TermHistory.of(versions, complete);
    }

    private static List<String> lines(List<Change> changes) {
        return changes.stream().map(change -> change.version().message() + " " + change.id() + " " + change.kind() + " "
                + change.term().word()).toList();
    }

    public void testFollowsATermThroughRenames() {
        List<Change> changes = history(true,
                HEAD + "| 쿠폰 | Coupon | 할인 | |\n| 수업 | Lesson | 파는 상품 | 교육 |\n",
                HEAD + "| 쿠폰 | Coupon | 할인 | |\n| 수업 | Lesson | 파는 상품 | |\n",
                HEAD + "| 강의 | Lecture | 파는 상품 | |\n",
                HEAD + "| 강의 | Course | 파는 상품 | |\n",
                HEAD + "| 코스 | Course | 상품 | |\n");
        assertEquals(List.of("m5 1 EDITED 수업", "m4 0 ADDED 쿠폰", "m4 1 EDITED 수업", "m3 1 EDITED 강의", "m2 1 EDITED 강의", "m1 1 ADDED 코스"),
                lines(changes));
        assertNull(changes.getFirst().version().date());
        assertEquals(List.of(new Field("담당", "", "교육")), changes.getFirst().fields());
        assertEquals(List.of(new Field("한국어", "강의", "수업"), new Field("영어", "Lecture", "Lesson")), changes.get(2).fields());
        assertEquals(List.of(new Field("한국어", "코스", "강의"), new Field("설명", "상품", "파는 상품")), changes.get(4).fields());
    }

    public void testTellsDeletedAndReaddedTermsApart() {
        List<Change> changes = history(true,
                HEAD + "| 회원 | Member | | |\n| 쿠폰 | Coupon | | |\n",
                HEAD + "| 회원 | Member | | |\n",
                HEAD + "| 쿠폰 | Coupon | | |\n| 회원 | Member | | |\n");
        assertEquals(List.of("m3 1 ADDED 쿠폰", "m2 2 DELETED 쿠폰", "m1 2 ADDED 쿠폰", "m1 0 ADDED 회원"), lines(changes));
    }

    /** A placeholder shared by several terms does not tell which term was renamed. */
    public void testASharedDescriptionIsNotARename() {
        List<Change> changes = history(true,
                HEAD + "| 주문 | Order | 미정 | |\n| 쿠폰 | Coupon | 미정 | |\n",
                HEAD + "| 회원 | Member | 미정 | |\n| 주문 | Order | 미정 | |\n");
        assertEquals(List.of("m2 1 ADDED 쿠폰", "m2 2 DELETED 회원", "m1 2 ADDED 회원", "m1 0 ADDED 주문"), lines(changes));
    }

    public void testARenamedColumnIsNotAChangeOfItsTerms() {
        String terms = "| 회원 | Member | | 가입 |\n| 주문 | Order | | 거래 |\n| 쿠폰 | Coupon | | 혜택 |\n";
        String renamed = HEAD.replace("담당", "담당 팀");
        assertEquals(3, history(true, renamed + terms, HEAD + terms).size());
        // A value edited together with the title is still reported, and only that one
        List<Change> changes = history(true, renamed + terms.replace("거래", "결제"), HEAD + terms);
        assertEquals(List.of("m2 1 EDITED 주문"), lines(changes).subList(0, 1));
        assertEquals(List.of(new Field("담당 팀", "거래", "결제")), changes.getFirst().fields());
        assertEquals(4, changes.size());
        // Another column with other values replaced it
        assertEquals(6, history(true, renamed + "| 회원 | Member | | 1 |\n| 주문 | Order | | 2 |\n| 쿠폰 | Coupon | | 3 |\n", HEAD + terms)
                .size());
    }

    public void testOrderSpacesAndBrokenVersionsAreNotChanges() {
        List<Change> changes = history(true,
                HEAD + "| 회원 | Member | | |\n| 쿠폰 | Coupon | | |\n",
                "<<<<<<< HEAD\n",
                "| 용어 | 코드 |\n|---|---|\n| 쿠폰   | `Coupon` |\n| 회원 | Member |\n");
        assertEquals(List.of("m1 0 ADDED 회원", "m1 1 ADDED 쿠폰").stream().sorted().toList(), lines(changes).stream().sorted().toList());
    }

    public void testDoesNotReportAdditionsWhenOlderVersionsAreUnread() {
        String text = HEAD + "| 회원 | Member | | |\n";
        assertEquals(List.of(), history(false, text, text));
        assertEquals(1, history(true, text, text).size());
    }

    private static Version commit(String revision, String text, String... parents) {
        return new Version(text, new Date(List.of("base", "feature", "main", "merge").indexOf(revision)), "a", revision, revision,
                List.of(parents));
    }

    /** The list mixes commits of two branches by date. */
    public void testComparesMergedCommitsWithTheVersionsTheyChanged() {
        String base = HEAD + "| 회원 | Member | | |\n| 강의 | Course | 상품 | |\n";
        String main = HEAD + "| 강의 | Lecture | 상품 | |\n";
        String feature = HEAD + "| 회원 | Member | | |\n| 강의 | Course | 파는 상품 | |\n| 쿠폰 | Coupon | | |\n";
        String merged = HEAD + "| 강의 | Lecture | 파는 상품 | 교육 |\n| 쿠폰 | Coupon | | |\n";
        List<Change> changes = TermHistory.of(List.of(new Version(merged, null, "", ""), commit("merge", merged, "main", "feature"),
                commit("feature", feature, "base"), commit("main", main, "base"), commit("base", base)), true);
        // For the merge, only the owner column that was in neither branch remains; the member was deleted on main
        assertEquals(List.of("merge 0 EDITED 강의", "main 0 EDITED 강의", "main 2 DELETED 회원", "feature 0 EDITED 강의", "feature 1 ADDED 쿠폰",
                "base 2 ADDED 회원", "base 0 ADDED 강의"), lines(changes));
        assertEquals(List.of(new Field("담당", "", "교육")), changes.getFirst().fields());
        assertEquals(List.of(new Field("설명", "상품", "파는 상품")), changes.get(3).fields());
        assertEquals(List.of(new Field("영어", "Course", "Lecture")), changes.get(1).fields());
    }
}
