package io.github.ubiquitous.ui;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;

import javax.swing.JComponent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 용어 표의 열마다 입력란을 보여 준다. 한국어와 영어만 필수다. */
final class TermDialog extends DialogWrapper {

    private final Map<String, JBTextField> fields = new LinkedHashMap<>();

    TermDialog(Project project, List<String> columns) {
        super(project);
        for (String column : columns) fields.put(column, new JBTextField(30));
        setTitle("용어 추가");
        init();
    }

    @Override
    protected JComponent createCenterPanel() {
        FormBuilder form = FormBuilder.createFormBuilder();
        fields.forEach((column, field) -> form.addLabeledComponent(column + ":", field));
        return form.getPanel();
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return fields.get(GlossaryMarkdown.KOREAN);
    }

    @Override
    protected ValidationInfo doValidate() {
        for (String column : List.of(GlossaryMarkdown.KOREAN, GlossaryMarkdown.ENGLISH)) {
            if (text(column).isEmpty()) return new ValidationInfo(column + " 표기를 입력하세요.", fields.get(column));
        }
        return null;
    }

    Term term() {
        Map<String, String> extras = new LinkedHashMap<>();
        fields.keySet().forEach(column -> extras.put(column, text(column)));
        return new Term(text(GlossaryMarkdown.KOREAN), text(GlossaryMarkdown.ENGLISH),
                text(GlossaryMarkdown.DESCRIPTION), text(GlossaryMarkdown.AVOID), -1, extras);
    }

    private String text(String column) {
        JBTextField field = fields.get(column);
        return field == null ? "" : field.getText().strip();
    }
}
