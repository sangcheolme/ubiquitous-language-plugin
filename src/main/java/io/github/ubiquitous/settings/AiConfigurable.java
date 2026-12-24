package io.github.ubiquitous.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.Provider;

import javax.swing.JComponent;
import javax.swing.JPanel;

public final class AiConfigurable implements Configurable {

    private ComboBox<Provider> provider;
    private JBCheckBox renameAi;
    private JBTextField claudePath, claudeModel, codexPath, codexModel;

    @Override
    public String getDisplayName() {
        return "Ubiquitous Language";
    }

    @Override
    public JComponent createComponent() {
        provider = new ComboBox<>(Provider.values());
        claudePath = field("비워 두면 자동으로 찾음");
        claudeModel = field("비워 두면 CLI 기본 모델");
        codexPath = field("비워 두면 자동으로 찾음");
        codexModel = field("비워 두면 CLI 기본 모델");
        renameAi = new JBCheckBox("Rename(⇧F6) 목록에서 AI 추천 받기");
        return FormBuilder.createFormBuilder()
                .addLabeledComponent("사용할 AI:", provider)
                .addTooltip("터미널에서 로그인한 계정을 그대로 사용한다. API 키는 쓰지 않는다.")
                .addComponent(renameAi)
                .addTooltip("켜면 Rename을 할 때마다 용어 사전과 대상 주변 코드를 AI로 보낸다.")
                .addSeparator()
                .addLabeledComponent("Claude 실행 파일:", claudePath)
                .addLabeledComponent("Claude 모델:", claudeModel)
                .addSeparator()
                .addLabeledComponent("Codex 실행 파일:", codexPath)
                .addLabeledComponent("Codex 모델:", codexModel)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
    }

    private static JBTextField field(String hint) {
        JBTextField field = new JBTextField();
        field.getEmptyText().setText(hint);
        return field;
    }

    @Override
    public boolean isModified() {
        AiSettings.Data data = AiSettings.getInstance().getState();
        return provider.getItem() != data.provider || renameAi.isSelected() != data.renameAi
                || !claudePath.getText().equals(data.claudePath) || !claudeModel.getText().equals(data.claudeModel)
                || !codexPath.getText().equals(data.codexPath) || !codexModel.getText().equals(data.codexModel);
    }

    @Override
    public void apply() {
        AiSettings.Data data = AiSettings.getInstance().getState();
        data.provider = provider.getItem();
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
        renameAi.setSelected(data.renameAi);
        claudePath.setText(data.claudePath);
        claudeModel.setText(data.claudeModel);
        codexPath.setText(data.codexPath);
        codexModel.setText(data.codexModel);
    }
}
