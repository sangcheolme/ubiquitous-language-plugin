package io.github.ubiquitous.settings;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.dsl.builder.Panel;
import com.intellij.ui.dsl.builder.Row;
import com.intellij.ui.dsl.builder.TopGap;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.Provider;

import javax.swing.JComponent;
import javax.swing.JLabel;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** The settings page for the AI, its suggestions and the UI language. */
public final class AiConfigurable implements Configurable {

    /** An empty {@code code} means automatic. */
    private record Language(String code, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private ComboBox<Language> language;
    private ComboBox<Provider> provider;
    private JBCheckBox renameAi, extractAi, standby;
    private TextFieldWithBrowseButton claudePath, codexPath;
    private JBTextField claudeModel, codexModel;
    /** Rows shown only while their AI is selected. */
    private final Map<Provider, List<Row>> rows = new EnumMap<>(Provider.class);

    @Override
    public String getDisplayName() {
        return "Ubiquitous Language";
    }

    @Override
    public JComponent createComponent() {
        language = new ComboBox<>(new Language[]{new Language("", Texts.get("settings.language.auto")),
                new Language("ko", "한국어"), new Language("en", "English")});
        provider = new ComboBox<>(Provider.values());
        claudePath = SettingsLayout.fileField(null, FileChooserDescriptorFactory.singleFile(), Texts.get("settings.auto.path"),
                path -> path);
        claudeModel = field(Texts.get("settings.auto.model"));
        codexPath = SettingsLayout.fileField(null, FileChooserDescriptorFactory.singleFile(), Texts.get("settings.auto.path"),
                path -> path);
        codexModel = field(Texts.get("settings.auto.model"));
        renameAi = new JBCheckBox(Texts.get("settings.rename"));
        extractAi = new JBCheckBox(Texts.get("settings.extract"));
        standby = new JBCheckBox(Texts.get("settings.standby"));
        provider.addActionListener(event -> showProvider());
        rows.clear();
        JComponent panel = SettingsLayout.panel(page -> {
            SettingsLayout.group(page, "AI", group -> {
                SettingsLayout.row(group, Texts.get("settings.provider"),
                        row -> SettingsLayout.comment(row.cell(provider), Texts.get("settings.provider.hint")));
                rows(group, Provider.CLAUDE, claudeModel, claudePath);
                rows(group, Provider.CODEX, codexModel, codexPath);
                Row ahead = group.row((JLabel) null, SettingsLayout.unit(row ->
                        SettingsLayout.comment(row.cell(standby), Texts.get("settings.standby.hint"))));
                rows.put(Provider.CLAUDE, Stream.concat(rows.get(Provider.CLAUDE).stream(), Stream.of(ahead)).toList());
                group.row((JLabel) null, SettingsLayout.unit(row ->
                        SettingsLayout.comment(row.cell(renameAi), Texts.get("settings.rename.hint"))))
                        .topGap(TopGap.SMALL);
                group.row((JLabel) null, SettingsLayout.unit(row ->
                        SettingsLayout.comment(row.cell(extractAi), Texts.get("settings.extract.hint"))));
            });
            SettingsLayout.group(page, Texts.get("settings.display"), group -> SettingsLayout.row(group, Texts.get("settings.language"),
                    row -> SettingsLayout.comment(row.cell(language), Texts.get("settings.language.hint"))));
        });
        showProvider();
        return panel;
    }

    private void rows(Panel group, Provider owner, JBTextField model, TextFieldWithBrowseButton path) {
        String key = AiClient.apiKey(owner);
        rows.put(owner, List.of(SettingsLayout.row(group, Texts.get("settings.model"), row -> row.cell(model)),
                SettingsLayout.row(group, Texts.get("settings.executable"), row -> {
                    var cell = SettingsLayout.fill(row.cell(path));
                    if (key != null) SettingsLayout.comment(cell, Texts.get("settings.api.key", key));
                })));
    }

    /** Shows only the settings of the selected AI. Hidden values are saved as well. */
    private void showProvider() {
        rows.forEach((owner, each) -> each.forEach(row -> row.visible(owner == provider.getItem())));
    }

    private static JBTextField field(String hint) {
        JBTextField field = new JBTextField(25);
        field.getEmptyText().setText(hint);
        return field;
    }

    @Override
    public boolean isModified() {
        AiSettings.Data data = AiSettings.getInstance().getState();
        return provider.getItem() != data.provider || !language.getItem().code.equals(data.language)
                || renameAi.isSelected() != data.renameAi || extractAi.isSelected() != data.extractAi
                || standby.isSelected() != data.standby
                || !claudePath.getText().equals(data.claudePath) || !claudeModel.getText().equals(data.claudeModel)
                || !codexPath.getText().equals(data.codexPath) || !codexModel.getText().equals(data.codexModel);
    }

    @Override
    public void apply() {
        AiSettings.Data data = AiSettings.getInstance().getState();
        data.provider = provider.getItem();
        if (!data.language.equals(language.getItem().code)) {
            data.language = language.getItem().code;
            // This may ask about unsaved edits, so report it after the settings window closes
            ApplicationManager.getApplication().invokeLater(() -> ApplicationManager.getApplication().getMessageBus()
                    .syncPublisher(AiSettings.LANGUAGE).run(), ModalityState.nonModal());
        }
        data.standby = standby.isSelected();
        if (data.renameAi != renameAi.isSelected()) {
            data.renameAiAnswered = true;
            // The text below the checkbox says what is sent
            if (renameAi.isSelected()) data.agree();
        }
        data.renameAi = renameAi.isSelected();
        if (data.extractAi != extractAi.isSelected()) {
            data.extractAiAnswered = true;
            if (extractAi.isSelected()) data.agree();
        }
        data.extractAi = extractAi.isSelected();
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
        extractAi.setSelected(data.extractAi);
        standby.setSelected(data.standby);
        claudePath.setText(data.claudePath);
        claudeModel.setText(data.claudeModel);
        codexPath.setText(data.codexPath);
        codexModel.setText(data.codexModel);
    }
}
