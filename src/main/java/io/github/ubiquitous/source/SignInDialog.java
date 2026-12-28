package io.github.ubiquitous.source;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.BrowserLink;
import com.intellij.ui.components.JBPasswordField;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ui.Hint;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JTextField;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Asks for an API token instead of a browser sign-in. The token is hidden while typing. */
public final class SignInDialog extends DialogWrapper {

    /** With {@code secret}, the typed text is hidden. */
    public record Field(String label, String value, boolean secret) {
    }

    private static @Nullable Function<List<Field>, List<String>> answer;

    private final List<Field> fields;
    private final List<JTextField> inputs = new ArrayList<>();
    private final String hint, link;

    private SignInDialog(@Nullable Project project, @Nullable Component parent, String title, String hint, String link,
            List<Field> fields) {
        super(project, parent, false, IdeModalityType.IDE);
        this.fields = fields;
        this.hint = hint;
        this.link = link;
        for (Field field : fields) {
            if (field.secret) inputs.add(new JBPasswordField());
            else inputs.add(new JBTextField(field.value, 32));
        }
        setTitle(title);
        setOKButtonText(Texts.get("settings.sign.in"));
        setCancelButtonText(Texts.get("button.cancel"));
        init();
    }

    /** {@code link} is the web page for creating a token. Returns null when cancelled. Call this on the EDT. */
    public static @Nullable List<String> ask(@Nullable Project project, @Nullable Component parent, String title, String hint,
            String link, List<Field> fields) {
        if (answer != null) return answer.apply(fields);
        SignInDialog dialog = new SignInDialog(project, parent, title, hint, link, fields);
        return dialog.showAndGet() ? dialog.values() : null;
    }

    /** Answers without opening a window in tests. */
    public static void answerForTest(@Nullable Function<List<Field>, List<String>> function) {
        answer = function;
    }

    private List<String> values() {
        return inputs.stream().map(input -> input instanceof JBPasswordField secret ? new String(secret.getPassword()) : input.getText())
                .map(String::strip).toList();
    }

    @Override
    protected JComponent createCenterPanel() {
        FormBuilder form = FormBuilder.createFormBuilder();
        for (int i = 0; i < fields.size(); i++) form.addLabeledComponent(fields.get(i).label, inputs.get(i));
        return form.addComponentToRightColumn(new BrowserLink(Texts.get("token.create"), link))
                .addComponentToRightColumn(new Hint(hint, 360)).getPanel();
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return inputs.stream().filter(input -> input.getText().isEmpty()).findFirst().orElse(inputs.getFirst());
    }

    @Override
    protected ValidationInfo doValidate() {
        List<String> values = values();
        for (int i = 0; i < values.size(); i++) {
            if (values.get(i).isEmpty()) return new ValidationInfo(Texts.get("token.required"), inputs.get(i));
            // Tokens consist of ASCII letters, digits and symbols. Typing with a Korean keyboard or copying the text
            // around the token adds others
            if (fields.get(i).secret && !values.get(i).chars().allMatch(c -> c > ' ' && c < 127))
                return new ValidationInfo(Texts.get("token.invalid"), inputs.get(i));
        }
        return null;
    }
}
