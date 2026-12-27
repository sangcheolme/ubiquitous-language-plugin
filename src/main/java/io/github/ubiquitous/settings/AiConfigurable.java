package io.github.ubiquitous.settings;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ui.Hint;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.Provider;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public final class AiConfigurable implements Configurable {

    /** code가 빈 문자열이면 자동이다. */
    private record Language(String code, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private ComboBox<Language> language;
    private ComboBox<Provider> provider;
    private JBCheckBox renameAi;
    private JBTextField claudePath, claudeModel, codexPath, codexModel;
    /** AI마다 그 AI를 골랐을 때만 보여 줄 줄. */
    private final Map<Provider, List<JComponent>> rows = new EnumMap<>(Provider.class);

    @Override
    public String getDisplayName() {
        return "Ubiquitous Language";
    }

    @Override
    public JComponent createComponent() {
        language = new ComboBox<>(new Language[]{new Language("", Texts.get("settings.language.auto")),
                new Language("ko", "한국어"), new Language("en", "English")});
        provider = new ComboBox<>(Provider.values());
        claudePath = field(Texts.get("settings.auto.path"));
        claudeModel = field(Texts.get("settings.auto.model"));
        codexPath = field(Texts.get("settings.auto.path"));
        codexModel = field(Texts.get("settings.auto.model"));
        renameAi = new JBCheckBox(Texts.get("settings.rename"));
        provider.addActionListener(event -> showProvider());
        FormBuilder form = FormBuilder.createFormBuilder()
                .addLabeledComponent(Texts.get("settings.provider"), provider)
                .addComponentToRightColumn(new Hint(Texts.get("settings.provider.hint"), 300), 1);
        rows.clear();
        row(form, Provider.CLAUDE, Texts.get("settings.model", "Claude"), claudeModel);
        row(form, Provider.CLAUDE, Texts.get("settings.executable", "Claude"), claudePath);
        row(form, Provider.CODEX, Texts.get("settings.model", "Codex"), codexModel);
        row(form, Provider.CODEX, Texts.get("settings.executable", "Codex"), codexPath);
        showProvider();
        return form.addComponent(renameAi)
                .addComponentToRightColumn(new Hint(Texts.get("settings.rename.hint"), 300), 1)
                .addSeparator()
                .addLabeledComponent(Texts.get("settings.language"), language)
                .addComponentToRightColumn(new Hint(Texts.get("settings.language.hint"), 300), 1)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
    }

    private void row(FormBuilder form, Provider owner, String text, JBTextField field) {
        JBLabel label = new JBLabel(text);
        form.addLabeledComponent(label, field);
        rows.computeIfAbsent(owner, key -> new ArrayList<>()).addAll(List.of(label, field));
    }

    /** 고른 AI의 설정만 보여 준다. 숨긴 값도 그대로 저장된다. */
    private void showProvider() {
        rows.forEach((owner, components) -> components.forEach(component -> component.setVisible(owner == provider.getItem())));
    }

    private static JBTextField field(String hint) {
        JBTextField field = new JBTextField();
        field.getEmptyText().setText(hint);
        return field;
    }

    @Override
    public boolean isModified() {
        AiSettings.Data data = AiSettings.getInstance().getState();
        return provider.getItem() != data.provider || !language.getItem().code.equals(data.language) || renameAi.isSelected() != data.renameAi
                || !claudePath.getText().equals(data.claudePath) || !claudeModel.getText().equals(data.claudeModel)
                || !codexPath.getText().equals(data.codexPath) || !codexModel.getText().equals(data.codexModel);
    }

    @Override
    public void apply() {
        AiSettings.Data data = AiSettings.getInstance().getState();
        data.provider = provider.getItem();
        if (!data.language.equals(language.getItem().code)) {
            data.language = language.getItem().code;
            // 고치던 내용을 물어볼 수 있으므로 설정 창을 닫은 뒤에 알린다
            ApplicationManager.getApplication().invokeLater(() -> ApplicationManager.getApplication().getMessageBus()
                    .syncPublisher(AiSettings.LANGUAGE).run(), ModalityState.nonModal());
        }
        if (data.renameAi != renameAi.isSelected()) data.renameAiAnswered = true;
        data.renameAi = renameAi.isSelected();
        data.claudePath = claudePath.getText();
        data.claudeModel = claudeModel.getText();
        data.codexPath = codexPath.getText();
        data.codexModel = codexModel.getText();
        ApplicationManager.getApplication().executeOnPooledThread(AiClient::warmUp);
    }

    @Override
    public void reset() {
        AiSettings.Data data = AiSettings.getInstance().getState();
        provider.setItem(data.provider);
        for (int i = 0; i < language.getItemCount(); i++) {
            if (language.getItemAt(i).code.equals(data.language)) language.setSelectedIndex(i);
        }
        renameAi.setSelected(data.renameAi);
        claudePath.setText(data.claudePath);
        claudeModel.setText(data.claudeModel);
        codexPath.setText(data.codexPath);
        codexModel.setText(data.codexModel);
    }
}
