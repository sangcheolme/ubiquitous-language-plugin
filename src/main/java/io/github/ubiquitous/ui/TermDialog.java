package io.github.ubiquitous.ui;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;

import javax.swing.JComponent;
import javax.swing.JTextArea;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** 용어 표의 열마다 입력란을 보여 준다. 용어와 코드 이름만 필수이고, 영어로 적은 용어는 코드 이름도 비워 둘 수 있다. */
final class TermDialog extends DialogWrapper {

    private final TermFields fields;
    private final UnaryOperator<String> titles;

    /** titles는 열을 화면에 보여 줄 제목으로 바꾼다. */
    TermDialog(Project project, List<String> columns, UnaryOperator<String> titles, List<String> types) {
        super(project);
        this.titles = titles;
        fields = new TermFields(columns, types);
        setTitle(Texts.get("panel.add"));
        setCancelButtonText(Texts.get("button.cancel"));
        init();
    }

    @Override
    protected JComponent createCenterPanel() {
        FormBuilder form = FormBuilder.createFormBuilder();
        for (String column : fields.columns()) {
            JComponent field = fields.get(column);
            form.addLabeledComponent(titles.apply(column) + ":", field instanceof JTextArea ? scroll(field) : field);
            if (column.equals(GlossaryMarkdown.TYPE)) form.addTooltip(Texts.get("term.type.hint"));
        }
        return form.getPanel();
    }

    /** 긴 설명을 적어도 창이 커지지 않게 한다. */
    private static JBScrollPane scroll(JComponent field) {
        field.setBorder(JBUI.Borders.empty(4, 6));
        return new JBScrollPane(field);
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return fields.get(GlossaryMarkdown.TERM);
    }

    @Override
    protected ValidationInfo doValidate() {
        Term term = term();
        String missing = term.word().isEmpty() ? GlossaryMarkdown.TERM : term.code().isEmpty() ? GlossaryMarkdown.CODE : null;
        return missing == null ? null : new ValidationInfo(Texts.get("term.required", titles.apply(missing)), fields.get(missing));
    }

    Term term() {
        Map<String, String> extras = new LinkedHashMap<>();
        fields.columns().forEach(column -> {
            if (!GlossaryMarkdown.ROLES.contains(column)) extras.put(column, fields.text(column));
        });
        return new Term(fields.text(GlossaryMarkdown.TERM), fields.text(GlossaryMarkdown.CODE),
                fields.text(GlossaryMarkdown.DESCRIPTION), -1, extras);
    }
}
