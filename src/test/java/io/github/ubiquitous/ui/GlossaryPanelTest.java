package io.github.ubiquitous.ui;

import com.intellij.openapi.application.WriteAction;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.UIUtil;

public class GlossaryPanelTest extends BasePlatformTestCase {

    private static final String TEXT = "| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n| 주문 | Order |\n";

    public void test다른_문서가_바뀌어도_입력_중인_칸을_지킨다() throws Exception {
        PsiFile glossary = myFixture.addFileToProject("glossary.md", TEXT);
        JBTable table = UIUtil.findComponentOfType(new GlossaryPanel(getProject(), getTestRootDisposable()), JBTable.class);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        table.setRowSelectionInterval(1, 1);
        assertTrue(table.editCellAt(1, 0));

        myFixture.addFileToProject("메모.md", "메모");
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertTrue(table.isEditing());
        assertEquals(1, table.getSelectedRow());

        // 사전이 바뀌면 전처럼 새 내용을 보여 준다
        WriteAction.run(() -> glossary.getVirtualFile().setBinaryContent((TEXT + "| 쿠폰 | Coupon |\n").getBytes(glossary.getVirtualFile().getCharset())));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse(table.isEditing());
        assertEquals(3, table.getRowCount());
    }

    public void test용어를_고르면_상세를_보여_주고_고친_뒤에도_선택을_지킨다() throws Exception {
        PsiFile glossary = myFixture.addFileToProject("glossary.md", TEXT);
        GlossaryPanel panel = new GlossaryPanel(getProject(), getTestRootDisposable());
        JBTable table = UIUtil.findComponentOfType(panel, JBTable.class);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertNull(UIUtil.findComponentOfType(panel, TermDetailPanel.class));
        table.setRowSelectionInterval(1, 1);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertTrue(shown(panel), shown(panel).contains("주문"));
        // 앞에 행이 생기고 코드 이름이 그대로면 같은 용어를, 이름이 바뀌면 같은 줄을 계속 보여 준다
        WriteAction.run(() -> glossary.getVirtualFile().setBinaryContent(TEXT.replace("| 회원", "| 쿠폰 | Coupon |\n| 회원").getBytes(glossary.getVirtualFile().getCharset())));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(2, table.getSelectedRow());
        WriteAction.run(() -> glossary.getVirtualFile().setBinaryContent(TEXT.replace("| 회원", "| 쿠폰 | Coupon |\n| 회원").replace("Order", "Purchase").getBytes(glossary.getVirtualFile().getCharset())));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(2, table.getSelectedRow());
        assertTrue(shown(panel), shown(panel).contains("Purchase"));
        table.selectAll();
        assertTrue(shown(panel), shown(panel).contains("용어를 하나 고르면"));
    }

    private static String shown(GlossaryPanel panel) throws Exception {
        var page = UIUtil.findComponentOfType(UIUtil.findComponentOfType(panel, TermDetailPanel.class), javax.swing.JEditorPane.class);
        return page.getDocument().getText(0, page.getDocument().getLength());
    }

    public void test등록자와_수정자를_이력에서_찾는다() {
        String head = "| 한국어 | 영어 | 설명 |\n|---|---|---|\n";
        var history = io.github.ubiquitous.history.GlossaryHistory.of(java.util.List.of(
                version(head + "| 강의 | Course | <상품> |\n| 쿠폰 | Coupon | |\n", null, "", ""),
                version(head + "| 강의 | Course | <상품> |\n", 2, "이기획", "뜻을 다듬는다"),
                version(head + "| 강의 | Course | 상품 |\n", 1, "김개발", "추가한다")), true, "main");
        var terms = history.terms();
        java.util.List<String> columns = java.util.List.of("@term", "@code", "@description");
        String course = TermDetailPanel.detail(terms.getFirst(), columns, java.util.List.of("한국어", "영어", "설명"), history.of(0), null);
        assertTrue(course, course.contains("&lt;상품&gt;") && course.indexOf("김개발") < course.indexOf("이기획") && course.contains("김개발"));
        String coupon = TermDetailPanel.detail(terms.getLast(), columns, java.util.List.of("한국어", "영어", "설명"), history.of(1), null);
        assertTrue(coupon, coupon.contains("커밋 전") && !coupon.contains("이기획"));
        String changes = HistoryView.details(history.of(0).getFirst());
        assertTrue(changes, changes.contains("설명: 상품 → &lt;상품&gt;") && changes.contains("뜻을 다듬는다"));
        // 커밋한 적이 없으면 커밋 전으로, 버전 관리를 쓰지 않으면 상세에는 아무 말 없이 값만 보여 준다
        var fresh = io.github.ubiquitous.history.GlossaryHistory.of(java.util.List.of(version(head + "| 강의 | Course | |\n", null, "", "")), true, "main");
        assertFalse(fresh.committed());
        String uncommitted = TermDetailPanel.detail(fresh.terms().getFirst(), columns, java.util.List.of("한국어", "영어", "설명"), fresh.of(0), null);
        assertTrue(uncommitted, uncommitted.contains("등록자") && uncommitted.contains("커밋 전"));
        String none = TermDetailPanel.detail(fresh.terms().getFirst(), columns, java.util.List.of("한국어", "영어", "설명"), null, "이유");
        assertFalse(none, none.contains("이유") || none.contains("등록자"));
        assertEquals(-1, history.id(new io.github.ubiquitous.glossary.Term("없음", "None", "")));
    }

    private static io.github.ubiquitous.history.TermHistory.Version version(String text, Integer date, String author, String message) {
        return new io.github.ubiquitous.history.TermHistory.Version(text, date == null ? null : new java.util.Date(date * 86_400_000L), author, message);
    }

    public void test코드에_없는_용어만_보여_준다() {
        myFixture.addFileToProject("glossary.md", TEXT);
        GlossaryPanel panel = new GlossaryPanel(getProject(), getTestRootDisposable());
        JBTable table = UIUtil.findComponentOfType(panel, JBTable.class);
        panel.showUnused(io.github.ubiquitous.glossary.GlossaryService.getInstance(getProject()).terms().subList(1, 2));
        assertEquals(1, table.getRowCount());
        assertEquals("주문", table.getValueAt(0, 0));
        panel.showUnused(java.util.List.of());
        assertEquals(1, table.getRowCount());
        panel.showUnused(null);
        assertEquals(2, table.getRowCount());
    }

    private static final String LONG_TEXT = "| 한국어 | 영어 | 설명 |\n|---|---|---|\n| 회원 | Member | 첫 줄<br>둘째 줄 |\n| 주문 | Order | |\n";

    private static javax.swing.text.JTextComponent area(GlossaryPanel panel) {
        return UIUtil.findComponentOfType(panel, com.intellij.ui.components.JBTextArea.class);
    }

    private static void click(GlossaryPanel panel, String text) {
        UIUtil.findComponentsOfType(panel, javax.swing.JButton.class).stream().filter(button -> text.equals(button.getText())).findFirst().orElseThrow().doClick();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    public void test상세에서_여러_줄_설명을_고친다() throws Exception {
        var glossary = myFixture.addFileToProject("glossary.md", LONG_TEXT).getVirtualFile();
        GlossaryPanel panel = new GlossaryPanel(getProject(), getTestRootDisposable());
        JBTable table = UIUtil.findComponentOfType(panel, JBTable.class);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        // 표에서는 한 줄로 보여 주고, 줄바꿈을 잃지 않도록 칸에서는 고치지 않는다
        assertEquals("첫 줄 둘째 줄", table.getValueAt(0, 2));
        assertFalse(table.isCellEditable(0, 2));
        assertTrue(table.isCellEditable(1, 2));
        table.setRowSelectionInterval(0, 0);
        TermDetailPanel detail = UIUtil.findComponentOfType(panel, TermDetailPanel.class);
        detail.edit("@description");
        assertEquals("첫 줄\n둘째 줄", area(panel).getText());
        area(panel).setText("첫 줄\n\n셋째 줄");
        // 고치는 동안 다른 줄이 바뀌거나 검색해도 입력을 지킨다
        WriteAction.run(() -> glossary.setBinaryContent(LONG_TEXT.replace("| 회원", "| 쿠폰 | Coupon | |\n| 회원").getBytes(glossary.getCharset())));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        UIUtil.findComponentOfType(panel, com.intellij.ui.SearchTextField.class).setText("쿠폰");
        assertEquals("첫 줄\n\n셋째 줄", area(panel).getText());
        UIUtil.findComponentOfType(panel, com.intellij.ui.SearchTextField.class).setText("");
        click(panel, "저장");
        String saved = new String(glossary.contentsToByteArray(), glossary.getCharset());
        assertTrue(saved, saved.contains("| 회원 | Member | 첫 줄<br><br>셋째 줄 |\n| 주문"));
        assertNull(area(panel));
    }

    public void test고치던_중에_다른_용어를_고르면_묻는다() throws Exception {
        var glossary = myFixture.addFileToProject("glossary.md", LONG_TEXT).getVirtualFile();
        GlossaryPanel panel = new GlossaryPanel(getProject(), getTestRootDisposable());
        JBTable table = UIUtil.findComponentOfType(panel, JBTable.class);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        int[] answer = {com.intellij.openapi.ui.Messages.CANCEL}, asked = {0};
        com.intellij.openapi.ui.TestDialogManager.setTestDialog(message -> { asked[0]++; return answer[0]; }, getTestRootDisposable());
        table.setRowSelectionInterval(0, 0);
        UIUtil.findComponentOfType(panel, TermDetailPanel.class).edit("@description");
        // 고친 것이 없으면 묻지 않는다
        table.setRowSelectionInterval(1, 1);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(0, asked[0]);
        assertNull(area(panel));
        table.setRowSelectionInterval(0, 0);
        UIUtil.findComponentOfType(panel, TermDetailPanel.class).edit("@description");
        area(panel).setText("새 설명");
        table.setRowSelectionInterval(1, 1);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(1, asked[0]);
        assertEquals("새 설명", area(panel).getText());
        assertEquals(0, table.getSelectedRow());
        answer[0] = com.intellij.openapi.ui.Messages.YES;
        table.setRowSelectionInterval(1, 1);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(2, asked[0]);
        assertTrue(new String(glossary.contentsToByteArray(), glossary.getCharset()).contains("| 회원 | Member | 새 설명 |"));
        assertEquals(1, table.getSelectedRow());
        assertTrue(shown(panel), shown(panel).contains("Order"));
    }

    public void test같은_칸이_밖에서_바뀌면_덮어쓰지_않는다() throws Exception {
        var glossary = myFixture.addFileToProject("glossary.md", LONG_TEXT).getVirtualFile();
        GlossaryPanel panel = new GlossaryPanel(getProject(), getTestRootDisposable());
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        java.util.List<String> errors = new java.util.ArrayList<>();
        com.intellij.openapi.ui.TestDialogManager.setTestDialog(message -> { errors.add(message); return 0; }, getTestRootDisposable());
        UIUtil.findComponentOfType(panel, JBTable.class).setRowSelectionInterval(0, 0);
        UIUtil.findComponentOfType(panel, TermDetailPanel.class).edit("@description");
        area(panel).setText("내 설명");
        WriteAction.run(() -> glossary.setBinaryContent(LONG_TEXT.replace("둘째", "남이 고친").getBytes(glossary.getCharset())));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        click(panel, "저장");
        assertEquals(errors.toString(), 1, errors.size());
        assertEquals("내 설명", area(panel).getText());
        assertTrue(new String(glossary.contentsToByteArray(), glossary.getCharset()).contains("남이 고친"));
    }

    public void test긴_이름_규칙은_저장하지_않는다() {
        for (int length : new int[]{1998, 1999}) {
            RulesDialog dialog = new RulesDialog(getProject(), "a".repeat(length));
            // 저장할 때 붙는 "- "까지 센다
            assertEquals(length > 1998, dialog.doValidate() != null);
            com.intellij.openapi.util.Disposer.dispose(dialog.getDisposable());
        }
    }
}
