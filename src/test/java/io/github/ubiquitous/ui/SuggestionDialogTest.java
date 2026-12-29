package io.github.ubiquitous.ui;

import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.NamedColorUtil;
import com.intellij.util.ui.UIUtil;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;

import javax.imageio.ImageIO;
import javax.swing.JLabel;
import javax.swing.JTable;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.FontMetrics;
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
        // The order of names and the selection stay even if reasons arrive in another order
        dialog.showDetails(new Suggestion(List.of(
                new Suggestion.Name("calculateMarginRate", "원래 이름의 의미를 그대로 옮겼다", List.of("마진율")),
                new Suggestion.Name("calculateProfitMarginRate", "손익과 마진율 용어를 함께 반영했다", List.of("손익", "마진율", "없는 말"))),
                List.of(new Suggestion.NewTerm("속성", "마진율", "ProfitMarginRate", "매출 대비 손익의 비율", "사전에 없다"))));
        dialog.showUsage(new TokenUsage(11111, 1731, 1041, 0));
        panel.setSize(panel.getPreferredSize());
        layout(panel);
    }

    public void testKeepsTheSelectedNameWhenReasonsArrive() throws Exception {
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

    public void testShowsTermsTheAiListedByCodeName() {
        dialog.showNames(new Suggestion(List.of(new Suggestion.Name("rescheduleReservation", "", List.of()),
                        new Suggestion.Name("changeVisit", "", List.of())), List.of()),
                List.of(new Term("예약 변경", "Reschedule", ""), new Term("예약", "Reservation", "")), true);
        dialog.showDetails(new Suggestion(List.of(
                new Suggestion.Name("rescheduleReservation", "", List.of("Reschedule", "reservation", "예약", "Unknown")),
                new Suggestion.Name("changeVisit", "", List.of("Visit"))),
                List.of(new Suggestion.NewTerm("", "방문", "Visit", "", ""))));
        assertEquals("예약 변경, 예약", names.getValueAt(0, 1));
        assertEquals("+방문", names.getValueAt(1, 1));
    }

    public void testSavesATermOnlyWhenItsButtonIsPressed() throws Exception {
        showAll();
        assertTrue(GlossaryService.getInstance(getProject()).glossary().terms().isEmpty());
        assertEquals("- 마진율 = ProfitMarginRate [속성] : 매출 대비 손익의 비율", dialog.missingTerms().getFirst().toLine());
        int button = terms.getColumnCount() - 1;

        // With a required value missing, does not save and keeps it editable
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

    public void testCanMatchTheSpellingOfANameAndATerm() throws Exception {
        showAll();
        ActionLink align = UIUtil.findComponentsOfType((javax.swing.JComponent) panel, ActionLink.class).getFirst();
        assertFalse(align.isVisible());
        names.setRowSelectionInterval(1, 1);
        assertTrue(align.isVisible());
        // A term added after only the name was applied also gets the spelling used in the code
        assertEquals("MarginRate", dialog.missingTerms().getFirst().code());
        align.doClick();
        assertEquals("MarginRate", terms.getValueAt(0, 1));
        assertFalse(align.isVisible());
    }

    public void testGraysOutTermsTheSelectedNameDoesNotUse() throws Exception {
        dialog.showNames(new Suggestion(List.of(new Suggestion.Name("calculateSettlementAmount", "", List.of("정산")),
                new Suggestion.Name("calculatePayoutAmount", "", List.of())), List.of(
                new Suggestion.NewTerm("", "정산", "Settlement", "", ""), new Suggestion.NewTerm("", "지급", "Payout", "", ""))),
                List.of(), false);
        assertFalse(isGray(0));
        assertTrue(isGray(1));
        panel.setSize(panel.getPreferredSize());
        layout(panel);
        BufferedImage image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
        panel.printAll(image.getGraphics());
        ImageIO.write(image, "png", new File(System.getProperty("java.io.tmpdir"), "suggestion-dialog-gray.png"));

        // The AI did not list 지급 for this name, but the name uses it
        names.setRowSelectionInterval(1, 1);
        assertEquals("+지급", names.getValueAt(1, 1));
        assertEquals(List.of("지급"), dialog.missingTerms().stream().map(Term::word).toList());
        assertTrue(isGray(0));
        assertFalse(isGray(1));
        assertTrue(terms.isCellEditable(0, 0));

        // An edited English name counts at once
        terms.setValueAt("Payment", 1, 1);
        terms.setValueAt("Amount", 0, 1);
        assertFalse(isGray(0));
        assertEquals("+정산", names.getValueAt(1, 1));

        // Words that only start alike are not the same term
        terms.setValueAt("Payo", 1, 1);
        assertTrue(isGray(1));
    }

    private boolean isGray(int row) {
        Component cell = terms.prepareRenderer(terms.getCellRenderer(row, 0), row, 0);
        return NamedColorUtil.getInactiveTextColor().equals(cell.getForeground());
    }

    private void press(int column) {
        Rectangle cell = terms.getCellRect(0, column, false);
        for (int id : new int[]{MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED}) {
            terms.dispatchEvent(new MouseEvent(terms, id, System.currentTimeMillis(), 0, (int) cell.getCenterX(),
                    (int) cell.getCenterY(), 1, false, MouseEvent.BUTTON1));
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    private static void layout(Component component) {
        component.doLayout();
        if (component instanceof Container container) for (Component child : container.getComponents()) layout(child);
    }

    public void testATermInAReadOnlyFileCanBeAddedAgain() throws Exception {
        VirtualFile file = myFixture.addFileToProject("glossary.md", "| 용어 | 코드 |\n|---|---|\n| 회원 | Member |\n").getVirtualFile();
        showAll();
        int button = terms.getColumnCount() - 1;
        WriteAction.run(() -> file.setWritable(false));
        try {
            press(button);
            assertEquals("사전에 추가", terms.getValueAt(0, button));
            assertTrue(UIUtil.findComponentsOfType((javax.swing.JComponent) panel, JLabel.class).stream()
                    .anyMatch(label -> label.getText() != null && label.getText().contains("읽기 전용")));
        } finally {
            WriteAction.run(() -> file.setWritable(true));
        }
        press(button);
        assertEquals("추가됨", terms.getValueAt(0, button));
        assertEquals(2, GlossaryService.getInstance(getProject()).glossary().terms().size());
    }

    public void testEndsCutTextWithDots() {
        List<String> words = List.of("Enrollment", "Member", "Course", "Instructor");
        dialog.showNames(new Suggestion(List.of(new Suggestion.Name("enroll", "", words), new Suggestion.Name("find", "", List.of("Member"))),
                List.of()), words.stream().map(word -> new Term(word, word, "")).toList(), false);
        // Fonts differ between systems, so derive the column width from the font. Try several sizes to stand in for them.
        Font font = names.getFont();
        for (float size : new float[]{font.getSize2D() * 0.7f, font.getSize2D(), font.getSize2D() * 1.6f}) {
            names.setFont(font.deriveFont(size));
            FontMetrics metrics = names.getFontMetrics(names.getFont());
            int all = metrics.stringWidth("Enrollment, Member, Course, Instructor");
            names.getColumnModel().getColumn(1).setWidth(all);
            SimpleColoredComponent cell = cell(0);
            assertTrue(cell.toString(), cell.toString().startsWith("Enrollment, Member") && cell.toString().endsWith("…"));
            assertEquals("Enrollment, Member, Course, Instructor", cell.getToolTipText());
            assertTrue(cell.toString(), metrics.stringWidth(cell.toString()) <= all);
            cell = cell(1);
            assertEquals("Member", cell.toString());
            assertNull(cell.getToolTipText());

            names.getColumnModel().getColumn(1).setWidth(all * 2);
            assertEquals("Enrollment, Member, Course, Instructor", cell(0).toString());
        }
    }

    private SimpleColoredComponent cell(int row) {
        return (SimpleColoredComponent) names.prepareRenderer(names.getCellRenderer(row, 1), row, 1);
    }
}
