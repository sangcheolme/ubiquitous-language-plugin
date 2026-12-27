package io.github.ubiquitous.settings;

import com.intellij.openapi.ui.ComboBox;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import io.github.ubiquitous.ai.Provider;

import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

public class AiConfigurableTest extends BasePlatformTestCase {

    /** 긴 표나 안내문 때문에 설정 창 밖으로 넘치지 않아야 한다. */
    public void test사용량_표는_창_폭에_맞춰_바뀐다() throws Exception {
        String before = AiSettings.getInstance().getState().language;
        try {
            for (String language : new String[]{"ko", "en"}) {
                AiSettings.getInstance().getState().language = language;
                UsageConfigurable settings = new UsageConfigurable();
                JComponent panel = settings.createComponent();
                settings.reset();
                UsagePanel usage = UIUtil.findComponentOfType(panel, UsagePanel.class);
                assertTrue(language + " " + usage.getPreferredSize().width, usage.getPreferredSize().width <= JBUI.scale(400));
                System.out.println("SETTINGS " + language + " " + panel.getPreferredSize());

                size(panel, 520);
                int narrow = UIUtil.findComponentOfType(usage, JBTable.class).getWidth();
                assertTrue(language + " " + narrow, narrow <= 520);
                draw(panel, language + "-narrow");
                // 글꼴이 작은 컴퓨터에서도 줄이 바뀔 만큼 좁힌다
                size(panel, 300);
                int tall = UIUtil.findComponentOfType(usage, JTextArea.class).getHeight();
                size(panel, 900);
                assertTrue(UIUtil.findComponentOfType(usage, JBTable.class).getWidth() > narrow);
                assertTrue(UIUtil.findComponentOfType(usage, JTextArea.class).getHeight() < tall);
                draw(panel, language + "-wide");
            }
        } finally {
            AiSettings.getInstance().getState().language = before;
        }
    }

    public void test고른_AI의_설정만_보여_준다() {
        AiConfigurable settings = new AiConfigurable();
        JComponent panel = settings.createComponent();
        settings.reset();
        assertEquals(List.of("Claude 모델:", "Claude 실행 파일:"), shown(panel));
        ComboBox<?> provider = UIUtil.findComponentsOfType(panel, ComboBox.class).getFirst();
        provider.setSelectedItem(Provider.CODEX);
        assertEquals(List.of("Codex 모델:", "Codex 실행 파일:"), shown(panel));
        assertTrue(settings.isModified());
        settings.reset();
        assertEquals(List.of("Claude 모델:", "Claude 실행 파일:"), shown(panel));
        assertFalse(settings.isModified());
    }

    private static List<String> shown(JComponent panel) {
        return UIUtil.findComponentsOfType(panel, JBLabel.class).stream().filter(Component::isVisible).map(JBLabel::getText)
                .filter(text -> text.startsWith("Claude") || text.startsWith("Codex")).toList();
    }

    /** 줄이 바뀐 안내문의 높이는 폭이 정해진 뒤에 알 수 있어 한 번 더 배치한다. */
    private static void size(JComponent panel, int width) {
        for (int i = 0; i < 3; i++) {
            panel.setSize(width, 700);
            layout(panel);
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        }
    }

    private static void layout(Component component) {
        component.invalidate();
        component.doLayout();
        if (component instanceof Container container) for (Component child : container.getComponents()) layout(child);
    }

    private static void draw(JComponent panel, String name) throws Exception {
        BufferedImage image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
        panel.printAll(image.getGraphics());
        ImageIO.write(image, "png", new File(System.getProperty("java.io.tmpdir"), "settings-" + name + ".png"));
    }
}
