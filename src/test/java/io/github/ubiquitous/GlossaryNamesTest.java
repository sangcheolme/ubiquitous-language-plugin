package io.github.ubiquitous;

import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.Term;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

public class GlossaryNamesTest {

    /** 용어를 영어로 적은 사전에서는 영어 이름도 바꾼다. */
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
    public void 용어를_표기법에_맞춰_코드_이름으로_바꾼다() {
        check("findCustomer", "findParty");
        check("CustomerService", "PartyService");
        check("customer_role_id", "party_permission_group_id");
        check("MAX_CUSTOMER", "MAX_PARTY");
        check("businessPartnerName", "partyName");
    }

    @Test
    public void 한국어_용어는_긴_것부터_바꾼다() {
        check("find거래처", "findParty");
        check("권한그룹", "permissionGroup");
    }

    @Test
    public void 단어의_일부나_이미_맞는_이름은_바꾸지_않는다() {
        check("customerless");
        check("findParty");
        check("재직");
        check("_");
    }

    @Test
    public void 바꿀_단어가_아닌_부분의_표기는_그대로_둔다() {
        check("customerID", "partyID");
        check("parseURLCustomer", "parseURLParty");
        check("CUSTOMER_V2", "PARTY_V2");
        check("_customer", "_party");
        check("findCustomer_v2", "findParty_v2");
    }

    @Test
    public void 복수형은_복수형으로_바꾼다() {
        check("findCustomers", "findParties");
        check("CUSTOMERS", "PARTIES");
        check("permissions");
        check("customs");
        // orders는 다른 용어를 뜻하기 전에 이미 올바른 코드 이름이다
        assertEquals(List.of(), new Glossary(List.of(new Term("주문", "Order", ""),
                new Term("Order", "Purchase", ""))).names().suggest("orders"));
    }

    @Test
    public void 코드_이름의_약어와_공백을_지킨다() {
        var names = new Glossary(List.of(new Term("token", "APIKey", ""),
                new Term("LineItem", "Order Product", ""))).names();
        assertEquals(List.of("authAPIKey"), names.suggest("authToken"));
        assertEquals(List.of("apiKeys"), names.suggest("tokens"));
        assertEquals(List.of("API_KEY"), names.suggest("TOKEN"));
        assertEquals(List.of("orderProduct"), names.suggest("lineItem"));
    }

    @Test
    public void AI가_지은_이름은_확실한_용어만_바꾼다() {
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
