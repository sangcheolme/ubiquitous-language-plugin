package io.github.ubiquitous.ui;

import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.UIUtil;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.settings.AiConfigurable;
import io.github.ubiquitous.settings.AiSettings;

import javax.swing.JComboBox;
import javax.swing.JComponent;
import java.util.concurrent.atomic.AtomicInteger;

public class GlossaryToolWindowTest extends BasePlatformTestCase {

    public void testOpenWindowsFollowALanguageChange() {
        String before = AiSettings.getInstance().getState().language;
        AiSettings.getInstance().getState().language = "ko";
        try {
            myFixture.addFileToProject("glossary.md", """
                    | 명칭 | 영문명 | 설명 |
                    |---|---|---|
                    | 회원 | Member | 가입한 사람 |
                    """);
            var toolWindow = new ToolWindowHeadlessManagerImpl.MockToolWindow(getProject());
            com.intellij.openapi.util.Disposer.register(getTestRootDisposable(), toolWindow.getDisposable());
            new GlossaryToolWindowFactory().createToolWindowContent(getProject(), toolWindow);
            assertEquals("상세", tab(panel(toolWindow)));

            choose(2);
            assertEquals("Details", tab(panel(toolWindow)));
            assertEquals(1, toolWindow.getContentManager().getContentCount());

            // Asks when there are unsaved edits, and keeps the window when the user wants to continue
            JComponent editing = panel(toolWindow);
            UIUtil.findComponentOfType(editing, JBTable.class).setRowSelectionInterval(0, 0);
            UIUtil.findComponentOfType(editing, TermDetailPanel.class).edit(GlossaryMarkdown.DESCRIPTION);
            UIUtil.findComponentOfType(editing, JBTextArea.class).setText("고치는 중");
            AtomicInteger asked = new AtomicInteger();
            TestDialogManager.setTestDialog(message -> {
                asked.incrementAndGet();
                return Messages.CANCEL;
            });
            choose(1);
            assertEquals(1, asked.get());
            assertSame(editing, panel(toolWindow));
            TestDialogManager.setTestDialog(message -> Messages.NO);
            choose(2);
            assertNotSame(editing, panel(toolWindow));
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
            AiSettings.getInstance().getState().language = before;
        }
    }

    private static JComponent panel(com.intellij.openapi.wm.ToolWindow toolWindow) {
        return toolWindow.getContentManager().getContent(0).getComponent();
    }

    private static String tab(JComponent panel) {
        // The details are attached when a term is first selected
        UIUtil.findComponentOfType(panel, JBTable.class).setRowSelectionInterval(0, 0);
        return UIUtil.findComponentOfType(panel, TermDetailPanel.class).getTitleAt(0);
    }

    /** Chooses and saves a language on the settings page. 0 is automatic, 1 Korean and 2 English. */
    private static void choose(int index) {
        AiConfigurable settings = new AiConfigurable();
        JComponent component = settings.createComponent();
        settings.reset();
        UIUtil.findComponentsOfType(component, JComboBox.class).stream()
                .filter(box -> String.valueOf(box.getItemAt(box.getItemCount() - 1)).equals("English")).findFirst().orElseThrow()
                .setSelectedIndex(index);
        settings.apply();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }
}
