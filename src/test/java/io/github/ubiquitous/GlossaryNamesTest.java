package io.github.ubiquitous;

import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.Term;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

public class GlossaryNamesTest {

    private static final List<Term> TERMS = List.of(
            new Term("협력사", "Party", "", "거래처, Customer, business partner", 0),
            new Term("권한", "Permission", "", "", 0),
            new Term("권한 그룹", "PermissionGroup", "", "역할, Role", 0),
            new Term("직원 ID", "employee.id", "", "", 0),
            new Term("재직", "ACTIVE", "", "", 0));

    private static void check(String name, String... expected) {
        assertEquals(List.of(expected), new Glossary(TERMS).names().suggest(name));
    }

    @Test
    public void 비권장_표현을_표기법에_맞춰_바꾼다() {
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
        check("customers");
        check("findParty");
        check("재직");
        check("_");
    }

    @Test
    public void AI가_지은_이름은_확실한_비권장_표현만_바꾼다() {
        var names = new Glossary(List.of(
                new Term("협력사", "Party", "", "Customer", 0),
                new Term("수강", "Enrollment", "", "Apply, Registration", 0),
                new Term("강의", "Course", "", "Class", 0),
                new Term("반", "Class", "", "", 0),
                new Term("주문", "Order", "", "Request", 0),
                new Term("문의", "Inquiry", "", "Request", 0))).names();
        assertEquals("findParty", names.correct("findCustomer", "method"));
        assertEquals("cancelEnrollment", names.correct("cancelRegistration", "method"));
        assertEquals("applyCoupon", names.correct("applyCoupon", "method"));
        assertEquals("openClass", names.correct("openClass", "method"));
        assertEquals("sendRequest", names.correct("sendRequest", "method"));
        assertEquals("PartyService", names.correct("CustomerService", "class"));
        assertEquals("getURLParser", names.correct("getURLParser", "method"));
    }
}
