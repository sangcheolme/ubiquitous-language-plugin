package io.github.ubiquitous;

import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.glossary.Term;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class SuggestionTest {

    @Test
    public void 이미_있는_용어와_중복을_걸러낸다() {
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
    public void 해석할_수_없는_응답은_실패한다() {
        assertThrows(IllegalArgumentException.class, () -> Suggestion.parse("죄송합니다", List.of()));
        assertThrows(IllegalArgumentException.class, () -> Suggestion.parse("{}", List.of()));
    }
}
