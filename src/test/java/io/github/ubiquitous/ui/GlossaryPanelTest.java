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
}
