package io.github.ubiquitous.ui;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import io.github.ubiquitous.glossary.Term;

import javax.swing.JComponent;

final class AddTermDialog extends DialogWrapper {

    private final JBTextField korean = new JBTextField(30);
    private final JBTextField english = new JBTextField(30);
    private final JBTextField description = new JBTextField(30);

    AddTermDialog(Project project) {
        super(project);
        setTitle("용어 추가");
        init();
    }

    @Override
    protected JComponent createCenterPanel() {
        return FormBuilder.createFormBuilder()
                .addLabeledComponent("한국어:", korean)
                .addLabeledComponent("영어:", english)
                .addLabeledComponent("설명:", description)
                .getPanel();
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return korean;
    }

    @Override
    protected ValidationInfo doValidate() {
        if (korean.getText().isBlank()) return new ValidationInfo("한국어 용어를 입력하세요.", korean);
        if (english.getText().isBlank()) return new ValidationInfo("영어 표기를 입력하세요.", english);
        return null;
    }

    Term term() {
        return new Term(korean.getText().strip(), english.getText().strip(), description.getText().strip());
    }
}
