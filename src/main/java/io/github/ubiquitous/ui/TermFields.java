package io.github.ubiquitous.ui;

import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;

import javax.swing.JComponent;
import javax.swing.text.JTextComponent;
import java.awt.KeyboardFocusManager;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 열마다 알맞은 입력란. 분류는 고르거나 새로 적고, 설명처럼 길어질 수 있는 열은 여러 줄로 적는다. */
final class TermFields {

    private final Map<String, JComponent> fields = new LinkedHashMap<>();

    /** types는 사전에서 이미 쓰는 분류다. */
    TermFields(List<String> columns, List<String> types) {
        for (String column : columns) {
            fields.put(column, column.equals(GlossaryMarkdown.TYPE) ? typeField(types)
                    : GlossaryMarkdown.isMultiline(column) ? area(column.equals(GlossaryMarkdown.DESCRIPTION) ? 4 : 1) : new JBTextField(30));
        }
    }

    private static ComboBox<String> typeField(List<String> types) {
        Set<String> known = new LinkedHashSet<>(types);
        if (types.isEmpty()) known.addAll(List.of(Texts.get("term.types").split(",")));
        else if (known.stream().noneMatch(GlossaryMarkdown::isVerb)) known.add(Texts.get("term.type.verb"));
        ComboBox<String> field = new ComboBox<>(known.toArray(String[]::new));
        field.setEditable(true);
        field.setSelectedItem("");
        return field;
    }

    private static JBTextArea area(int rows) {
        JBTextArea area = new JBTextArea(rows, 30);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFont(JBUI.Fonts.label());
        area.setBorder(JBUI.Borders.compound(JBUI.Borders.customLine(JBColor.border()), JBUI.Borders.empty(4, 6)));
        // Tab은 글자로 넣지 않고 다음 입력란으로 옮긴다
        area.setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, null);
        area.setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, null);
        return area;
    }

    Set<String> columns() {
        return fields.keySet();
    }

    JComponent get(String column) {
        return fields.get(column);
    }

    String text(String column) {
        return switch (fields.get(column)) {
            case null -> "";
            case ComboBox<?> type -> Objects.toString(type.getEditor().getItem(), "").strip();
            case JTextComponent field -> field.getText().strip();
            default -> throw new IllegalStateException(column);
        };
    }

    void set(String column, String text) {
        switch (fields.get(column)) {
            case ComboBox<?> type -> type.setSelectedItem(text);
            case JTextComponent field -> {
                field.setText(text);
                field.setCaretPosition(0);
            }
            default -> throw new IllegalStateException(column);
        }
    }
}
