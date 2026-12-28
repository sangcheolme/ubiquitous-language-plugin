package io.github.ubiquitous.settings;

import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TextComponentAccessor;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.dsl.builder.AlignX.FILL;
import com.intellij.ui.dsl.builder.BuilderKt;
import com.intellij.ui.dsl.builder.Cell;
import com.intellij.ui.dsl.builder.HyperlinkEventAction;
import com.intellij.ui.dsl.builder.Panel;
import com.intellij.ui.dsl.builder.Row;
import com.intellij.ui.dsl.builder.UtilsKt;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JTextField;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** Calls the IDE's Kotlin UI DSL from Java so that spacing, alignment and groups match the IDE's own settings pages. */
final class SettingsLayout {

    private SettingsLayout() {
    }

    static JComponent panel(Consumer<Panel> content) {
        return BuilderKt.panel(unit(content));
    }

    /** A group with a title and a line, and indented content. */
    static void group(Panel panel, String title, Consumer<Panel> content) {
        panel.group(title, true, unit(content));
    }

    /** An empty {@code label} aligns the row with the field above. */
    static Row row(Panel panel, String label, Consumer<Row> content) {
        return panel.row(label, unit(content));
    }

    static <T> Function1<T, Unit> unit(Consumer<T> action) {
        return value -> {
            action.accept(value);
            return Unit.INSTANCE;
        };
    }

    static <T extends JComponent> Cell<T> fill(Cell<T> cell) {
        return cell.resizableColumn().align(FILL.INSTANCE);
    }

    static void comment(Cell<?> cell, String text) {
        cell.comment(text, UtilsKt.DEFAULT_COMMENT_WIDTH, HyperlinkEventAction.HTML_HYPERLINK_INSTANCE);
    }

    /** The current state, in a muted color next to a button. */
    static void status(Row row, String text) {
        row.comment(text, UtilsKt.MAX_LINE_LENGTH_NO_WRAP, HyperlinkEventAction.HTML_HYPERLINK_INSTANCE);
    }

    /** A file field with a folder button. {@code shown} converts the chosen path to the text for the field. */
    static TextFieldWithBrowseButton fileField(@Nullable Project project, FileChooserDescriptor files, String empty,
            UnaryOperator<String> shown) {
        TextFieldWithBrowseButton field = new TextFieldWithBrowseButton();
        ((JBTextField) field.getTextField()).getEmptyText().setText(empty);
        field.addBrowseFolderListener(project, files, new TextComponentAccessor<>() {
            @Override
            public String getText(JTextField text) {
                return text.getText();
            }

            @Override
            public void setText(JTextField text, String path) {
                text.setText(shown.apply(path));
            }
        });
        return field;
    }
}
