package io.github.ubiquitous.ui;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;

import javax.swing.JComponent;
import java.util.Objects;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** 용어 표의 열마다 입력란을 보여 준다. 용어와 코드 이름만 필수이고, 영어로 적은 용어는 코드 이름도 비워 둘 수 있다. */
final class TermDialog extends DialogWrapper {

    private final Map<String, JBTextField> fields = new LinkedHashMap<>();
    private final UnaryOperator<String> titles;
    /** 이미 쓰는 분류를 고르되, 새 분류도 적을 수 있다. */
    private final ComboBox<String> type;

    /** titles는 열을 화면에 보여 줄 제목으로 바꾼다. */
    TermDialog(Project project, List<String> columns, UnaryOperator<String> titles, List<String> types) {
        super(project);
        this.titles = titles;
        for (String column : columns) fields.put(column, new JBTextField(30));
        Set<String> known = new LinkedHashSet<>(types);
        if (types.isEmpty()) known.addAll(List.of(Texts.get("term.types").split(",")));
        else if (known.stream().noneMatch(GlossaryMarkdown::isVerb)) known.add(Texts.get("term.type.verb"));
        type = new ComboBox<>(known.toArray(String[]::new));
        type.setEditable(true);
        type.setSelectedItem("");
        setTitle(Texts.get("panel.add"));
        init();
    }

    @Override
    protected JComponent createCenterPanel() {
        FormBuilder form = FormBuilder.createFormBuilder();
        fields.forEach((column, field) -> {
            boolean isType = column.equals(GlossaryMarkdown.TYPE);
            form.addLabeledComponent(titles.apply(column) + ":", isType ? type : field);
            if (isType) form.addTooltip(Texts.get("term.type.hint"));
        });
        return form.getPanel();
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
        fields.keySet().forEach(column -> {
            if (!GlossaryMarkdown.ROLES.contains(column)) extras.put(column, text(column));
        });
        return new Term(text(GlossaryMarkdown.TERM), text(GlossaryMarkdown.CODE),
                text(GlossaryMarkdown.DESCRIPTION), -1, extras);
    }

    private String text(String column) {
        if (column.equals(GlossaryMarkdown.TYPE)) return Objects.toString(type.getEditor().getItem(), "").strip();
        JBTextField field = fields.get(column);
        return field == null ? "" : field.getText().strip();
    }
}
