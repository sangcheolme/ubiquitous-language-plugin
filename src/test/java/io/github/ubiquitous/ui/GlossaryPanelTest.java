package io.github.ubiquitous.ui;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl;
import com.intellij.openapi.application.WriteAction;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.UIUtil;

public class GlossaryPanelTest extends BasePlatformTestCase {

    private static final String TEXT = "| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n| 주문 | Order |\n";

    public void testKeepsTheEditedCellWhenAnotherDocumentChanges() throws Exception {
        PsiFile glossary = myFixture.addFileToProject("glossary.md", TEXT);
        JBTable table = UIUtil.findComponentOfType(new GlossaryPanel(getProject(), getTestRootDisposable()), JBTable.class);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        table.setRowSelectionInterval(1, 1);
        assertTrue(table.editCellAt(1, 0));

        myFixture.addFileToProject("메모.md", "메모");
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertTrue(table.isEditing());
        assertEquals(1, table.getSelectedRow());

        // When the glossary changes, shows the new content as before
        WriteAction.run(() -> glossary.getVirtualFile()
                .setBinaryContent((TEXT + "| 쿠폰 | Coupon |\n").getBytes(glossary.getVirtualFile().getCharset())));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse(table.isEditing());
        assertEquals(3, table.getRowCount());
    }

    public void testShowsDetailsAndKeepsTheSelectionAfterEditing() throws Exception {
        PsiFile glossary = myFixture.addFileToProject("glossary.md", TEXT);
        GlossaryPanel panel = new GlossaryPanel(getProject(), getTestRootDisposable());
        JBTable table = UIUtil.findComponentOfType(panel, JBTable.class);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertNull(UIUtil.findComponentOfType(panel, TermDetailPanel.class));
        table.setRowSelectionInterval(1, 1);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertTrue(shown(panel), shown(panel).contains("주문"));
        // If a row appears above, keeps showing the same term when the code name is unchanged, or the same line when
        // the name changed
        WriteAction.run(() -> glossary.getVirtualFile()
                .setBinaryContent(TEXT.replace("| 회원", "| 쿠폰 | Coupon |\n| 회원").getBytes(glossary.getVirtualFile().getCharset())));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(2, table.getSelectedRow());
        WriteAction.run(() -> glossary.getVirtualFile()
                .setBinaryContent(TEXT.replace("| 회원", "| 쿠폰 | Coupon |\n| 회원").replace("Order", "Purchase")
                .getBytes(glossary.getVirtualFile().getCharset())));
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

    public void testFindsWhoAddedAndEditedATermInTheHistory() {
        String head = "| 한국어 | 영어 | 설명 |\n|---|---|---|\n";
        var history = io.github.ubiquitous.history.GlossaryHistory.of(java.util.List.of(
                version(head + "| 강의 | Course | <상품> |\n| 쿠폰 | Coupon | |\n", null, "", ""),
                version(head + "| 강의 | Course | <상품> |\n", 2, "이기획", "뜻을 다듬는다"),
                version(head + "| 강의 | Course | 상품 |\n", 1, "김개발", "추가한다")), true, "main");
        var terms = history.terms();
        java.util.List<String> columns = java.util.List.of("@term", "@code", "@description");
        String course = TermDetailPanel.detail(terms.getFirst(), columns, java.util.List.of("한국어", "영어", "설명"), history.of(0), null, null);
        String linked = TermDetailPanel.detail(terms.getFirst(), columns, java.util.List.of("한국어", "영어", "설명"), history.of(0), null, "Notion");
        assertTrue(linked, linked.contains(TermDetailPanel.escape(Texts.get("detail.source", "Notion"))));
        assertFalse(course, course.contains("Notion"));
        assertTrue(course, course.contains("&lt;상품&gt;") && course.indexOf("김개발") < course.indexOf("이기획") && course.contains("김개발"));
        String coupon = TermDetailPanel.detail(terms.getLast(), columns, java.util.List.of("한국어", "영어", "설명"), history.of(1), null, null);
        assertTrue(coupon, coupon.contains("커밋 전") && !coupon.contains("이기획"));
        // Nothing is shown for an empty value or a term that was never edited
        assertFalse(coupon, coupon.contains("설명") || coupon.contains("수정자"));
        String changes = HistoryView.details(history.of(0).getFirst());
        assertTrue(changes, changes.contains("설명: 상품 → &lt;상품&gt;") && changes.contains("뜻을 다듬는다"));
        // Without a commit it says so; without version control the details show only the values
        var fresh = io.github.ubiquitous.history.GlossaryHistory.of(java.util.List.of(version(head + "| 강의 | Course | |\n", null, "",
                "")), true, "main");
        assertFalse(fresh.committed());
        String uncommitted = TermDetailPanel.detail(fresh.terms().getFirst(), columns, java.util.List.of("한국어", "영어", "설명"), fresh.of(0),
                null, null);
        assertTrue(uncommitted, uncommitted.contains("등록자") && uncommitted.contains("커밋 전"));
        String none = TermDetailPanel.detail(fresh.terms().getFirst(), columns, java.util.List.of("한국어", "영어", "설명"), null, "이유", null);
        assertFalse(none, none.contains("이유") || none.contains("등록자"));
        assertEquals(-1, history.id(new io.github.ubiquitous.glossary.Term("없음", "None", "")));
    }

    private static io.github.ubiquitous.history.TermHistory.Version version(String text, Integer date, String author, String message) {
        return new io.github.ubiquitous.history.TermHistory.Version(text, date == null ? null : new java.util.Date(date * 86_400_000L),
                author, message);
    }

    public void testShowsOnlyTermsMissingFromTheCode() {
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
        UIUtil.findComponentsOfType(panel, javax.swing.JButton.class).stream().filter(button -> text.equals(button.getText())).findFirst()
                .orElseThrow().doClick();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    public void testEditsAMultilineDescriptionInTheDetails() throws Exception {
        var glossary = myFixture.addFileToProject("glossary.md", LONG_TEXT).getVirtualFile();
        GlossaryPanel panel = new GlossaryPanel(getProject(), getTestRootDisposable());
        JBTable table = UIUtil.findComponentOfType(panel, JBTable.class);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        // Shown as one line in the table, and not editable in the cell so that line breaks are not lost
        assertEquals("첫 줄 둘째 줄", table.getValueAt(0, 2));
        assertFalse(table.isCellEditable(0, 2));
        assertTrue(table.isCellEditable(1, 2));
        table.setRowSelectionInterval(0, 0);
        TermDetailPanel detail = UIUtil.findComponentOfType(panel, TermDetailPanel.class);
        detail.edit("@description");
        assertEquals("첫 줄\n둘째 줄", area(panel).getText());
        area(panel).setText("첫 줄\n\n셋째 줄");
        // Input survives when another row changes or the user searches
        WriteAction.run(() -> glossary.setBinaryContent(LONG_TEXT.replace("| 회원", "| 쿠폰 | Coupon | |\n| 회원")
                .getBytes(glossary.getCharset())));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        UIUtil.findComponentOfType(panel, com.intellij.ui.SearchTextField.class).setText("쿠폰");
        assertEquals("첫 줄\n\n셋째 줄", area(panel).getText());
        UIUtil.findComponentOfType(panel, com.intellij.ui.SearchTextField.class).setText("");
        click(panel, "저장");
        String saved = new String(glossary.contentsToByteArray(), glossary.getCharset());
        assertTrue(saved, saved.contains("| 회원 | Member | 첫 줄<br><br>셋째 줄 |\n| 주문"));
        assertNull(area(panel));
    }

    public void testAsksWhenAnotherTermIsSelectedWhileEditing() throws Exception {
        var glossary = myFixture.addFileToProject("glossary.md", LONG_TEXT).getVirtualFile();
        GlossaryPanel panel = new GlossaryPanel(getProject(), getTestRootDisposable());
        JBTable table = UIUtil.findComponentOfType(panel, JBTable.class);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        int[] answer = {com.intellij.openapi.ui.Messages.CANCEL}, asked = {0};
        com.intellij.openapi.ui.TestDialogManager.setTestDialog(message -> { asked[0]++; return answer[0]; }, getTestRootDisposable());
        table.setRowSelectionInterval(0, 0);
        UIUtil.findComponentOfType(panel, TermDetailPanel.class).edit("@description");
        // Does not ask when nothing was edited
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

    public void testDoesNotOverwriteAFieldChangedOutside() throws Exception {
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

    public void testDoesNotSaveRulesThatAreTooLong() {
        for (int length : new int[]{1998, 1999}) {
            RulesDialog dialog = new RulesDialog(getProject(), "a".repeat(length));
            // Counts the "- " added when saving too
            assertEquals(length > 1998, dialog.doValidate() != null);
            com.intellij.openapi.util.Disposer.dispose(dialog.getDisposable());
        }
    }

    public void testKeepsTheSearchFieldInANarrowWindow() {
        myFixture.addFileToProject("glossary.md", TEXT);
        GlossaryPanel panel = new GlossaryPanel(getProject(), getTestRootDisposable());
        ActionToolbarImpl toolbar = UIUtil.findComponentOfType(panel, ActionToolbarImpl.class);
        PlatformTestUtil.waitForFuture(toolbar.updateActionsAsync());
        panel.setSize(250, 500);
        for (int i = 0; i < 3; i++) {
            layout(panel);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        }
        assertTrue(UIUtil.findComponentOfType(panel, SearchTextField.class).getWidth() > 200);
        assertTrue(toolbar.getWidth() <= 250);
    }

    private static void layout(java.awt.Component component) {
        component.doLayout();
        if (component instanceof java.awt.Container container) for (var child : container.getComponents()) layout(child);
    }
}
