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

/** IDE의 설정 화면과 간격, 정렬, 묶음이 같도록 IDE가 쓰는 Kotlin UI DSL을 Java에서 부른다. */
final class SettingsLayout {

    private SettingsLayout() {
    }

    static JComponent panel(Consumer<Panel> content) {
        return BuilderKt.panel(unit(content));
    }

    /** 제목과 선으로 묶고 안쪽을 들여 쓴다. */
    static void group(Panel panel, String title, Consumer<Panel> content) {
        panel.group(title, true, unit(content));
    }

    /** label이 빈 문자열이면 위 줄의 입력란에 맞춘다. */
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

    /** 버튼 옆에 흐리게 적는 지금 상태. */
    static void status(Row row, String text) {
        row.comment(text, UtilsKt.MAX_LINE_LENGTH_NO_WRAP, HyperlinkEventAction.HTML_HYPERLINK_INSTANCE);
    }

    /** 폴더 아이콘으로도 고를 수 있는 파일 입력란. shown은 고른 경로를 입력란에 적을 모양으로 바꾼다. */
    static TextFieldWithBrowseButton fileField(@Nullable Project project, FileChooserDescriptor files, String empty, UnaryOperator<String> shown) {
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
