package io.github.ubiquitous.ui;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.glossary.Term;

import javax.imageio.ImageIO;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

public class SuggestionDialogTest extends BasePlatformTestCase {

    public void test새_용어는_직접_선택해야_추가된다() throws Exception {
        SuggestionDialog dialog = new SuggestionDialog(getProject(),
                new NamingRequest("method", "process", "", "JAVA", "A.java", "", ""), "Claude Code");
        try {
            assertFalse(dialog.isOKActionEnabled());
            assertNull(dialog.selectedName());
            dialog.showNames(new Suggestion(List.of(new Suggestion.Name("applyCoupon", "", List.of()),
                        new Suggestion.Name("discountCourse", "", List.of())), List.of()),
                    List.of(new Term("강의", "Course", "교육과정")), true);
            assertTrue(dialog.isOKActionEnabled());
            assertEquals("applyCoupon", dialog.selectedName());
            // 이유가 다른 순서로 도착해도 이름 순서와 선택은 바뀌지 않는다
            dialog.showDetails(new Suggestion(List.of(
                    new Suggestion.Name("discountCourse", "강의 할인을 나타낸다", List.of("강의")),
                    new Suggestion.Name("applyCoupon", "쿠폰을 적용하는 의도를 드러낸다", List.of("강의", "쿠폰"))),
                    List.of(new Suggestion.NewTerm("엔티티", "쿠폰", "Coupon", "결제 금액을 할인하는 권리", "할인 수단이 사전에 없다"))));
            assertEquals("applyCoupon", dialog.selectedName());
            assertTrue(dialog.selectedTerms().isEmpty());

            // 새 사전에는 분류 열이 있으므로 제안한 분류도 저장한다
            var rows = com.intellij.util.ReflectionUtil.getField(SuggestionDialog.class, dialog, javax.swing.table.DefaultTableModel.class, "terms");
            rows.setValueAt(true, 0, 0);
            assertEquals("- 쿠폰 = Coupon [엔티티] : 결제 금액을 할인하는 권리", dialog.selectedTerms().getFirst().toLine());
            rows.setValueAt(false, 0, 0);

            dialog.showUsage(new TokenUsage(3210, 0, 180, 0));
            Component panel = dialog.createCenterPanel();
            panel.setSize(panel.getPreferredSize());
            layout(panel);
            BufferedImage image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
            panel.printAll(image.getGraphics());
            ImageIO.write(image, "png", new File(System.getProperty("java.io.tmpdir"), "suggestion-dialog.png"));
        } finally {
            Disposer.dispose(dialog.getDisposable());
        }
    }

    private static void layout(Component component) {
        component.doLayout();
        if (component instanceof Container container) for (Component child : container.getComponents()) layout(child);
    }
}
