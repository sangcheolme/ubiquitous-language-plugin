package io.github.ubiquitous;

import io.github.ubiquitous.discover.Vocabulary;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.NameTerms;
import io.github.ubiquitous.glossary.Term;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

public class GlossaryNamesTest {

    /** In a glossary with English terms, English names are replaced too. */
    private static final List<Term> TERMS = List.of(
            new Term("거래처", "Party", ""),
            new Term("Customer", "Party", ""),
            new Term("business partner", "Party", ""),
            new Term("권한", "Permission", ""),
            new Term("권한 그룹", "PermissionGroup", ""),
            new Term("Role", "PermissionGroup", ""),
            new Term("직원 ID", "employee.id", ""),
            new Term("재직", "ACTIVE", ""));

    private static void check(String name, String... expected) {
        assertEquals(List.of(expected), new Glossary(TERMS).names().suggest(name));
    }

    @Test
    public void findsWordsThatNoTermCovers() {
        check(List.of("Coupon"), "applyCouponToParties", true);
        check(List.of("NoShowPenalty", "Vet"), "calcNoShowPenaltyByVet", true);
        check(List.of(), "findPermissionGroupById", true);
        // Only a method starts with a verb
        check(List.of("Coupon"), "couponId", false);
        check(List.of(), "party_role_2", false);
    }

    @Test
    public void takesOtherFormsOfATermAsKnown() {
        List<Term> terms = List.of(new Term("수강신청", "Enrollment", ""), new Term("정산", "Settlement", ""), new Term("취소", "Cancellation", ""),
                new Term("예약", "Reservation", ""), new Term("계약", "Contract", ""), new Term("설정", "Setting", ""));
        for (String name : List.of("isMemberEnrolled", "findEnrolling", "markSettled", "listCancelled", "isCanceled", "findReserved",
                "listContracted")) {
            List<String> unknown = NameTerms.unknown(name, true, terms, word -> word.equals("member"));
            assertEquals(name, List.of(), unknown);
        }
        assertEquals(List.of("Contact"), NameTerms.unknown("findContact", true, terms, word -> false));
        assertEquals(List.of("Settler"), NameTerms.unknown("findSettler", true, terms, word -> false));
    }

    private static void check(List<String> expected, String name, boolean method) {
        assertEquals(name, expected, NameTerms.unknown(name, method, TERMS,
                word -> Vocabulary.technical(word) || word.matches("[0-9]+")));
    }

    @Test
    public void replacesTermsWithCodeNamesInTheSameStyle() {
        check("findCustomer", "findParty");
        check("CustomerService", "PartyService");
        check("customer_role_id", "party_permission_group_id");
        check("MAX_CUSTOMER", "MAX_PARTY");
        check("businessPartnerName", "partyName");
    }

    @Test
    public void replacesLongerKoreanTermsFirst() {
        check("find거래처", "findParty");
        check("권한그룹", "permissionGroup");
    }

    @Test
    public void doesNotChangePartsOfWordsOrCorrectNames() {
        check("customerless");
        check("findParty");
        check("재직");
        check("_");
    }

    @Test
    public void keepsTheSpellingOfUnrelatedParts() {
        check("customerID", "partyID");
        check("parseURLCustomer", "parseURLParty");
        check("CUSTOMER_V2", "PARTY_V2");
        check("_customer", "_party");
        check("findCustomer_v2", "findParty_v2");
    }

    @Test
    public void replacesPluralsWithPlurals() {
        check("findCustomers", "findParties");
        check("CUSTOMERS", "PARTIES");
        check("permissions");
        check("customs");
        // orders is already a correct code name before it could mean another term
        assertEquals(List.of(), new Glossary(List.of(new Term("주문", "Order", ""),
                new Term("Order", "Purchase", ""))).names().suggest("orders"));
    }

    @Test
    public void keepsAcronymsAndSpacesOfCodeNames() {
        var names = new Glossary(List.of(new Term("token", "APIKey", ""),
                new Term("LineItem", "Order Product", ""))).names();
        assertEquals(List.of("authAPIKey"), names.suggest("authToken"));
        assertEquals(List.of("apiKeys"), names.suggest("tokens"));
        assertEquals(List.of("API_KEY"), names.suggest("TOKEN"));
        assertEquals(List.of("orderProduct"), names.suggest("lineItem"));
    }

    @Test
    public void replacesOnlyCertainTermsInAiNames() {
        var names = new Glossary(List.of(
                new Term("Customer", "Party", ""),
                new Term("Apply", "Enrollment", ""),
                new Term("Registration", "Enrollment", ""),
                new Term("Class", "Course", ""),
                new Term("반", "Class", ""),
                new Term("Request", "Order", ""),
                new Term("request", "Inquiry", ""))).names();
        assertEquals("findParty", names.correct("findCustomer", "method"));
        assertEquals("cancelEnrollment", names.correct("cancelRegistration", "method"));
        assertEquals("applyCoupon", names.correct("applyCoupon", "method"));
        assertEquals("openClass", names.correct("openClass", "method"));
        assertEquals("sendRequest", names.correct("sendRequest", "method"));
        assertEquals("PartyService", names.correct("CustomerService", "class"));
        assertEquals("getURLParser", names.correct("getURLParser", "method"));
    }
}
