package io.github.ubiquitous.settings;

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
        return "용어 사전 파일";
    }

    @Override
    public JComponent createComponent() {
        path = new JBTextField();
        path.getEmptyText().setText("비워 두면 프로젝트 루트와 docs 폴더에서 찾음");
        return FormBuilder.createFormBuilder()
                .addLabeledComponent("파일 경로:", path)
                .addTooltip("프로젝트 기준 상대 경로 또는 절대 경로. 예: docs/용어사전.md")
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
