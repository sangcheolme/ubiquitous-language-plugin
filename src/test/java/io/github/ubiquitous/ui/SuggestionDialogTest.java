package io.github.ubiquitous.ui;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.UIUtil;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;

import javax.imageio.ImageIO;
import javax.swing.JTable;
import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

public class SuggestionDialogTest extends BasePlatformTestCase {

    private SuggestionDialog dialog;
    private Component panel;
    private JTable names, terms;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        dialog = new SuggestionDialog(getProject(), new NamingRequest("method", "마진율_계산", "", "JAVA", "A.java", "", ""), "Claude Code");
        panel = dialog.createCenterPanel();
        List<JTable> tables = UIUtil.findComponentsOfType((javax.swing.JComponent) panel, JTable.class);
        names = tables.get(0);
        terms = tables.get(1);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            Disposer.dispose(dialog.getDisposable());
        } finally {
            super.tearDown();
        }
    }

    private void showAll() throws Exception {
        dialog.showNames(new Suggestion(List.of(new Suggestion.Name("calculateProfitMarginRate", "", List.of()),
                new Suggestion.Name("calculateMarginRate", "", List.of())), List.of()), List.of(new Term("손익", "Profit", "")), true);
        // 이유가 다른 순서로 도착해도 이름 순서와 선택은 바뀌지 않는다
        dialog.showDetails(new Suggestion(List.of(
                new Suggestion.Name("calculateMarginRate", "원래 이름의 의미를 그대로 옮겼다", List.of("마진율")),
                new Suggestion.Name("calculateProfitMarginRate", "손익과 마진율 용어를 함께 반영했다", List.of("손익", "마진율", "없는 말"))),
                List.of(new Suggestion.NewTerm("속성", "마진율", "ProfitMarginRate", "매출 대비 손익의 비율", "사전에 없다"))));
        dialog.showUsage(new TokenUsage(11111, 1731, 1041, 0));
        panel.setSize(panel.getPreferredSize());
        layout(panel);
    }

    public void test이유가_도착해도_고른_이름은_그대로다() throws Exception {
        assertFalse(dialog.isOKActionEnabled());
        assertNull(dialog.selectedName());
        showAll();
        assertTrue(dialog.isOKActionEnabled());
        assertEquals("calculateProfitMarginRate", dialog.selectedName());
        assertEquals("손익, +마진율", names.getValueAt(0, 1));
        assertEquals("원래 이름의 의미를 그대로 옮겼다", names.getValueAt(1, 2));
        BufferedImage image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
        panel.printAll(image.getGraphics());
        ImageIO.write(image, "png", new File(System.getProperty("java.io.tmpdir"), "suggestion-dialog.png"));
    }

    public void test용어는_줄의_버튼을_눌러야_저장된다() throws Exception {
        showAll();
        assertTrue(GlossaryService.getInstance(getProject()).glossary().terms().isEmpty());
        assertEquals("- 마진율 = ProfitMarginRate [속성] : 매출 대비 손익의 비율", dialog.missingTerms().getFirst().toLine());
        int button = terms.getColumnCount() - 1;

        // 필수 값이 비어 있으면 저장하지 않고 고칠 수 있게 둔다
        terms.setValueAt("", 0, 1);
        press(button);
        assertTrue(terms.isCellEditable(0, 1));
        assertTrue(GlossaryService.getInstance(getProject()).glossary().terms().isEmpty());

        terms.setValueAt("ProfitMarginRate", 0, 1);
        press(button);
        press(button);
        assertEquals(List.of("마진율"), GlossaryService.getInstance(getProject()).glossary().terms().stream().map(Term::word).toList());
        assertFalse(terms.isCellEditable(0, 1));
        assertEquals("손익, 마진율", names.getValueAt(0, 1));
        assertTrue(dialog.missingTerms().isEmpty());
        assertEquals("calculateProfitMarginRate", dialog.selectedName());
    }

    public void test이름과_용어의_철자가_다르면_맞출_수_있다() throws Exception {
        showAll();
        ActionLink align = UIUtil.findComponentsOfType((javax.swing.JComponent) panel, ActionLink.class).getFirst();
        assertFalse(align.isVisible());
        names.setRowSelectionInterval(1, 1);
        assertTrue(align.isVisible());
        // 이름만 바꾸고 나중에 추가할 때도 코드에 쓴 철자로 추가한다
        assertEquals("MarginRate", dialog.missingTerms().getFirst().code());
        align.doClick();
        assertEquals("MarginRate", terms.getValueAt(0, 1));
        assertFalse(align.isVisible());
    }

    private void press(int column) {
        Rectangle cell = terms.getCellRect(0, column, false);
        for (int id : new int[]{MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED}) {
            terms.dispatchEvent(new MouseEvent(terms, id, System.currentTimeMillis(), 0, (int) cell.getCenterX(), (int) cell.getCenterY(), 1, false, MouseEvent.BUTTON1));
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    private static void layout(Component component) {
        component.doLayout();
        if (component instanceof Container container) for (Component child : container.getComponents()) layout(child);
    }
}
