package io.github.ubiquitous.settings;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ui.Hint;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBPasswordField;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.Provider;
import io.github.ubiquitous.source.google.GoogleClient;

import javax.swing.JComponent;
import javax.swing.JPanel;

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
    private JBCheckBox renameAi, googleOwn;
    private JPanel googleFields;
    private AccountsPanel accounts;
    private UsagePanel usage;
    private JBTextField claudePath, claudeModel, codexPath, codexModel, googleClientId;
    /** 저장된 값은 보여 주지 않는다. 적으면 새 값으로 바꾼다. */
    private JBPasswordField googleSecret;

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
        googleClientId = field("");
        googleSecret = new JBPasswordField();
        googleSecret.getEmptyText().setText(Texts.get("settings.google.secret.hint"));
        googleOwn = new JBCheckBox(Texts.get("settings.google.own"));
        googleFields = FormBuilder.createFormBuilder()
                .addLabeledComponent(Texts.get("settings.google.id"), googleClientId)
                .addLabeledComponent(Texts.get("settings.google.secret"), googleSecret)
                .getPanel();
        googleOwn.addActionListener(event -> googleFields.setVisible(googleOwn.isSelected()));
        accounts = new AccountsPanel();
        renameAi = new JBCheckBox(Texts.get("settings.rename"));
        usage = new UsagePanel();
        return FormBuilder.createFormBuilder()
                .addLabeledComponent(Texts.get("settings.provider"), provider)
                .addComponentToRightColumn(new Hint(Texts.get("settings.provider.hint"), 300), 1)
                .addComponent(renameAi)
                .addComponentToRightColumn(new Hint(Texts.get("settings.rename.hint"), 300), 1)
                .addSeparator()
                .addComponent(usage)
                .addSeparator()
                .addLabeledComponent(Texts.get("settings.executable", "Claude"), claudePath)
                .addLabeledComponent(Texts.get("settings.model", "Claude"), claudeModel)
                .addSeparator()
                .addLabeledComponent(Texts.get("settings.executable", "Codex"), codexPath)
                .addLabeledComponent(Texts.get("settings.model", "Codex"), codexModel)
                .addSeparator()
                .addComponent(accounts)
                .addComponent(googleOwn)
                .addComponent(googleFields)
                .addComponentToRightColumn(new Hint(Texts.get(GoogleClient.getInstance().hasBundledApp()
                        ? "settings.google.hint" : "settings.google.missing"), 300), 1)
                .addSeparator()
                .addLabeledComponent(Texts.get("settings.language"), language)
                .addComponentToRightColumn(new Hint(Texts.get("settings.language.hint"), 300), 1)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
    }

    private static JBTextField field(String hint) {
        JBTextField field = new JBTextField();
        field.getEmptyText().setText(hint);
        return field;
    }

    private String ownId() {
        return googleOwn.isSelected() ? googleClientId.getText().strip() : "";
    }

    @Override
    public boolean isModified() {
        AiSettings.Data data = AiSettings.getInstance().getState();
        return provider.getItem() != data.provider || !language.getItem().code.equals(data.language) || renameAi.isSelected() != data.renameAi
                || !claudePath.getText().equals(data.claudePath) || !claudeModel.getText().equals(data.claudeModel)
                || !codexPath.getText().equals(data.codexPath) || !codexModel.getText().equals(data.codexModel)
                || !ownId().equals(data.googleClientId) || googleOwn.isSelected() && googleSecret.getPassword().length > 0;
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
        String before = data.googleClientId, id = ownId(), secret = new String(googleSecret.getPassword()).strip();
        data.googleClientId = id;
        googleSecret.setText("");
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            // 다른 클라이언트로 받은 로그인은 쓸 수 없다
            if (!before.equals(id)) {
                GoogleClient.getInstance().signOut();
                GoogleClient.saveSecret(before, null);
            }
            if (!id.isEmpty() && !secret.isEmpty()) GoogleClient.saveSecret(id, secret);
            accounts.refresh();
            AiClient.warmUp();
        });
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
        googleClientId.setText(data.googleClientId);
        googleOwn.setSelected(!data.googleClientId.isEmpty());
        googleFields.setVisible(googleOwn.isSelected());
        accounts.refresh();
        usage.refresh();
        googleSecret.setText("");
    }
}
