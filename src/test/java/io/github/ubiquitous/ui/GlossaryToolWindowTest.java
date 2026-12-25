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

    public void test언어를_바꾸면_열린_창이_바로_바뀐다() {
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

            // 고치던 내용이 있으면 묻고, 계속 고치겠다고 하면 창을 그대로 둔다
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
        // 상세는 용어를 처음 고를 때 붙는다
        UIUtil.findComponentOfType(panel, JBTable.class).setRowSelectionInterval(0, 0);
        return UIUtil.findComponentOfType(panel, TermDetailPanel.class).getTitleAt(0);
    }

    /** 설정 화면에서 언어를 고르고 저장한다. 0은 자동, 1은 한국어, 2는 영어다. */
    private static void choose(int index) {
        AiConfigurable settings = new AiConfigurable();
        JComponent component = settings.createComponent();
        settings.reset();
        UIUtil.findComponentsOfType(component, JComboBox.class).stream()
                .filter(box -> String.valueOf(box.getItemAt(box.getItemCount() - 1)).equals("English")).findFirst().orElseThrow().setSelectedIndex(index);
        settings.apply();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }
}
