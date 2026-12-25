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

    /** 최신순으로 적는다. 첫 번째는 커밋하지 않은 지금의 파일이다. */
    private static List<Change> history(boolean complete, String... files) {
        List<Version> versions = new ArrayList<>();
        for (int i = 0; i < files.length; i++) versions.add(new Version(files[i], i == 0 ? null : new Date(files.length - i), "a", "m" + (files.length - i)));
        return TermHistory.of(versions, complete);
    }

    private static List<String> lines(List<Change> changes) {
        return changes.stream().map(change -> change.version().message() + " " + change.id() + " " + change.kind() + " " + change.term().word()).toList();
    }

    public void test이름이_바뀌어도_같은_용어로_잇는다() {
        List<Change> changes = history(true,
                HEAD + "| 쿠폰 | Coupon | 할인 | |\n| 수업 | Lesson | 파는 상품 | 교육 |\n",
                HEAD + "| 쿠폰 | Coupon | 할인 | |\n| 수업 | Lesson | 파는 상품 | |\n",
                HEAD + "| 강의 | Lecture | 파는 상품 | |\n",
                HEAD + "| 강의 | Course | 파는 상품 | |\n",
                HEAD + "| 코스 | Course | 상품 | |\n");
        assertEquals(List.of("m5 1 EDITED 수업", "m4 0 ADDED 쿠폰", "m4 1 EDITED 수업", "m3 1 EDITED 강의", "m2 1 EDITED 강의", "m1 1 ADDED 코스"), lines(changes));
        assertNull(changes.getFirst().version().date());
        assertEquals(List.of(new Field("담당", "", "교육")), changes.getFirst().fields());
        assertEquals(List.of(new Field("한국어", "강의", "수업"), new Field("영어", "Lecture", "Lesson")), changes.get(2).fields());
        assertEquals(List.of(new Field("한국어", "코스", "강의"), new Field("설명", "상품", "파는 상품")), changes.get(4).fields());
    }

    public void test지운_용어와_다시_더한_용어를_구분한다() {
        List<Change> changes = history(true,
                HEAD + "| 회원 | Member | | |\n| 쿠폰 | Coupon | | |\n",
                HEAD + "| 회원 | Member | | |\n",
                HEAD + "| 쿠폰 | Coupon | | |\n| 회원 | Member | | |\n");
        assertEquals(List.of("m3 1 ADDED 쿠폰", "m2 2 DELETED 쿠폰", "m1 2 ADDED 쿠폰", "m1 0 ADDED 회원"), lines(changes));
    }

    public void test순서와_공백과_표가_깨진_버전은_변경이_아니다() {
        List<Change> changes = history(true,
                HEAD + "| 회원 | Member | | |\n| 쿠폰 | Coupon | | |\n",
                "<<<<<<< HEAD\n",
                "| 용어 | 코드 |\n|---|---|\n| 쿠폰   | `Coupon` |\n| 회원 | Member |\n");
        assertEquals(List.of("m1 0 ADDED 회원", "m1 1 ADDED 쿠폰").stream().sorted().toList(), lines(changes).stream().sorted().toList());
    }

    public void test오래된_버전을_다_읽지_않았으면_추가로_보지_않는다() {
        String text = HEAD + "| 회원 | Member | | |\n";
        assertEquals(List.of(), history(false, text, text));
        assertEquals(1, history(true, text, text).size());
    }

    private static Version commit(String revision, String text, String... parents) {
        return new Version(text, new Date(List.of("base", "feature", "main", "merge").indexOf(revision)), "a", revision, revision, List.of(parents));
    }

    /** 목록에는 두 브랜치의 커밋이 날짜순으로 섞여 있다. */
    public void test합친_브랜치의_커밋은_실제로_고친_버전과_비교한다() {
        String base = HEAD + "| 회원 | Member | | |\n| 강의 | Course | 상품 | |\n";
        String main = HEAD + "| 강의 | Lecture | 상품 | |\n";
        String feature = HEAD + "| 회원 | Member | | |\n| 강의 | Course | 파는 상품 | |\n| 쿠폰 | Coupon | | |\n";
        String merged = HEAD + "| 강의 | Lecture | 파는 상품 | 교육 |\n| 쿠폰 | Coupon | | |\n";
        List<Change> changes = TermHistory.of(List.of(new Version(merged, null, "", ""), commit("merge", merged, "main", "feature"),
                commit("feature", feature, "base"), commit("main", main, "base"), commit("base", base)), true);
        // 합친 커밋에는 두 브랜치 어디에도 없던 담당만 남고, 회원은 main에서 지운 것이다
        assertEquals(List.of("merge 0 EDITED 강의", "main 0 EDITED 강의", "main 2 DELETED 회원", "feature 0 EDITED 강의", "feature 1 ADDED 쿠폰",
                "base 2 ADDED 회원", "base 0 ADDED 강의"), lines(changes));
        assertEquals(List.of(new Field("담당", "", "교육")), changes.getFirst().fields());
        assertEquals(List.of(new Field("설명", "상품", "파는 상품")), changes.get(3).fields());
        assertEquals(List.of(new Field("영어", "Course", "Lecture")), changes.get(1).fields());
    }
}
