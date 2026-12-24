package io.github.ubiquitous.settings;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.project.Project;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;

import javax.swing.JComponent;
import javax.swing.JPanel;

public final class GlossaryConfigurable implements Configurable {

    private final Project project;
    private JBTextField path;

    public GlossaryConfigurable(Project project) {
        this.project = project;
    }

    @Override
    public String getDisplayName() {
        return Texts.get("settings.glossary.title");
    }

    @Override
    public JComponent createComponent() {
        path = new JBTextField();
        path.getEmptyText().setText(Texts.get("settings.glossary.auto"));
        return FormBuilder.createFormBuilder()
                .addLabeledComponent(Texts.get("settings.glossary.path"), path)
                .addTooltip(Texts.get("settings.glossary.hint"))
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
    }

    @Override
    public boolean isModified() {
        return !path.getText().equals(GlossarySettings.getInstance(project).getState().path);
    }

    @Override
    public void apply() {
        GlossarySettings.getInstance(project).getState().path = path.getText();
    }

    @Override
    public void reset() {
        path.setText(GlossarySettings.getInstance(project).getState().path);
    }
}
