package io.github.ubiquitous.ui;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.NamingRules;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;

/** The team's naming rules, one per line. */
final class RulesDialog extends DialogWrapper {

    private final String before;
    private final JBTextArea area;

    RulesDialog(Project project, String rules) {
        super(project);
        before = rules;
        area = new JBTextArea(rules, 10, 60);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(JBUI.Borders.empty(4, 6));
        setTitle(Texts.get("rules.title"));
        setCancelButtonText(Texts.get("button.cancel"));
        init();
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        panel.add(new JBScrollPane(area), BorderLayout.CENTER);
        panel.add(new Hint(Texts.get("rules.hint"), 460), BorderLayout.SOUTH);
        return panel;
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return area;
    }

    /** List marks added when saving must be counted too, or the rules would be cut when sent. */
    @Override
    protected ValidationInfo doValidate() {
        int length = NamingRules.toList(area.getText()).length();
        return length <= NamingRules.MAX ? null
                : new ValidationInfo(Texts.get("rules.long", "%,d".formatted(NamingRules.MAX), "%,d".formatted(length)), area);
    }

    boolean changed() {
        return !text().equals(before);
    }

    String text() {
        return area.getText().strip();
    }
}
