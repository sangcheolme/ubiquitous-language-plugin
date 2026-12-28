package io.github.ubiquitous.ai;

import io.github.ubiquitous.glossary.NameTerms;
import io.github.ubiquitous.glossary.Term;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class SuggestionSynonymTest {

    @Test
    public void namesDifferingOnlyInTheVerbAreEqual() {
        assertEquals(Suggestion.withoutSynonym("calculateMarginRate"), Suggestion.withoutSynonym("computeMarginRate"));
        assertEquals(Suggestion.withoutSynonym("delete_coupon"), Suggestion.withoutSynonym("remove_coupon"));
        assertNotEquals(Suggestion.withoutSynonym("findMember"), Suggestion.withoutSynonym("getMember"));
        assertNotEquals(Suggestion.withoutSynonym("calculateMargin"), Suggestion.withoutSynonym("computeMarginRate"));
        assertEquals("Order", Suggestion.withoutSynonym("Order"));
        assertEquals("makerName", Suggestion.withoutSynonym("makerName"));
    }

    @Test
    public void findsTheSharedPartOfANameAndACodeName() {
        assertEquals("MarginRate", NameTerms.common("calculateMarginRate", "ProfitMarginRate"));
        assertEquals("ProfitMargin", NameTerms.common("calculate_profit_margin", "ProfitMarginRate"));
        assertEquals("", NameTerms.common("applyDiscount", "Coupon"));
        assertEquals("", NameTerms.common("calculateMarginPercent", "MarginRate"));
        assertTrue(NameTerms.uses("settleMonth", new Term("정산", "Settlement", "")));
        assertTrue(NameTerms.uses("payOrder", new Term("결제", "Payment", "")));
        assertFalse(NameTerms.uses("calculateMarginPercent", new Term("마진율", "MarginRate", "")));
        assertTrue(NameTerms.uses("findCoupons", new Term("쿠폰", "Coupon", "")));
        assertFalse(NameTerms.uses("calculateMarginRate", new Term("마진율", "ProfitMarginRate", "")));
    }
}
