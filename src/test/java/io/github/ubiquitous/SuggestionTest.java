package io.github.ubiquitous;

import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.glossary.Term;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class SuggestionTest {

    @Test
    public void dropsExistingTermsAndDuplicates() {
        Suggestion result = Suggestion.parse("""
                {"names":[{"name":"enroll","reason":"r","terms":["수강"]},{"name":"enroll","reason":"r","terms":[]}],
                 "newTerms":[{"word":"회원","code":"User","description":"","reason":""},
                             {"word":"수강생","code":"member","description":"","reason":""},
                             {"word":"쿠폰","code":"Coupon","description":"할인권","reason":"없음"}]}
                """, List.of(new Term("회원", "Member", "")));
        assertEquals(1, result.names().size());
        assertEquals(List.of("쿠폰"), result.newTerms().stream().map(Suggestion.NewTerm::word).toList());
    }

    @Test
    public void adjustsEnglishTypesToTheGlossary() {
        List<Term> none = List.of(new Term("회원", "Member", ""));
        assertEquals("엔티티", Term.typeFor(" entity ", "쿠폰", none));
        assertEquals("행위", Term.typeFor("Action", "수강 신청", none));
        assertEquals("Entity", Term.typeFor("entity", "Coupon", none));
        assertEquals("정책", Term.typeFor("정책", "환불 규정", none));
        assertEquals("", Term.typeFor("", "쿠폰", none));
        // A type the team already uses comes first
        assertEquals("ENTITY", Term.typeFor("entity", "쿠폰", List.of(Term.of("ENTITY", "회원", "Member", ""))));
        assertEquals("Action", Term.typeFor("action", "환불", List.of(Term.of("Entity", "회원", "Member", ""))));
        assertEquals("행위", Term.typeFor("action", "환불", List.of(Term.of("엔티티", "회원", "Member", ""))));

        Suggestion result = Suggestion.parse("""
                {"names":[{"name":"apply","reason":"","terms":[]}],
                 "newTerms":[{"type":"entity","word":"쿠폰","code":"Coupon","description":"","reason":""}]}
                """, none);
        assertEquals("엔티티", result.newTerms().getFirst().type());
    }

    @Test
    public void failsOnUnreadableResponses() {
        assertThrows(IllegalArgumentException.class, () -> Suggestion.parse("죄송합니다", List.of()));
        assertThrows(IllegalArgumentException.class, () -> Suggestion.parse("{}", List.of()));
    }
}
