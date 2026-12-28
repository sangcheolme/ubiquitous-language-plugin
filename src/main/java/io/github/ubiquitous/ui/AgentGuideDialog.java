package io.github.ubiquitous.ui;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.glossary.AgentGuide;

import javax.swing.JComponent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shows the sentence to add to the instruction files and lets the user choose the files. */
public final class AgentGuideDialog extends DialogWrapper {

    private final Map<String, JBCheckBox> files = new LinkedHashMap<>();

    public AgentGuideDialog(Project project) {
        super(project);
        for (AgentGuide.Target target : AgentGuide.targets(project)) {
            String state = target.added() ? Texts.get("guide.added") : target.exists()
                    ? Texts.get("guide.append") : Texts.get("guide.create");
            JBCheckBox box = new JBCheckBox(target.file() + " (" + target.agents() + ") - " + state, target.recommended());
            box.setEnabled(!target.added());
            box.addActionListener(event -> update());
            files.put(target.file(), box);
        }
        setTitle(Texts.get("guide.title"));
        setOKButtonText(Texts.get("guide.ok"));
        init();
        update();
    }

    private void update() {
        setOKActionEnabled(!selectedFiles().isEmpty());
    }

    public List<String> selectedFiles() {
        return files.entrySet().stream().filter(entry -> entry.getValue().isEnabled() && entry.getValue().isSelected())
                .map(Map.Entry::getKey).toList();
    }

    @Override
    protected JComponent createCenterPanel() {
        JBTextArea text = new JBTextArea(AgentGuide.text().strip(), 5, 60);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setBorder(JBUI.Borders.empty(6));
        FormBuilder form = FormBuilder.createFormBuilder()
                .addLabeledComponent(Texts.get("guide.message"), new JBScrollPane(text), true);
        files.values().forEach(form::addComponent);
        return form.addTooltip(Texts.get("guide.hint"))
                .getPanel();
    }
}
