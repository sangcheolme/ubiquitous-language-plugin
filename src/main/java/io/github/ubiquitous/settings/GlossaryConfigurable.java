package io.github.ubiquitous.settings;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryService;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.SourceLink;
import io.github.ubiquitous.source.SourceSync;
import io.github.ubiquitous.ui.Hint;
import org.jetbrains.annotations.Nullable;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.util.ArrayList;
import java.util.List;

public final class GlossaryConfigurable implements Configurable {

    /** source가 null이면 프로젝트의 파일이거나, 이 플러그인이 모르는 원본이다. id는 파일일 때 빈 문자열이다. */
    private record Choice(String id, String label, @Nullable GlossarySource source) {
        @Override
        public String toString() {
            return label;
        }
    }

    private final Project project;
    private ComboBox<Choice> source;
    /** 화면을 열 때의 원본. 사용자가 원본을 골랐는지 구별한다. */
    private String shown = "";
    private JBTextField path;
    private AccountsPanel accounts;

    public GlossaryConfigurable(Project project) {
        this.project = project;
    }

    @Override
    public String getDisplayName() {
        return Texts.get("settings.glossary.title");
    }

    @Override
    public JComponent createComponent() {
        source = new ComboBox<>();
        path = new JBTextField();
        path.getEmptyText().setText(Texts.get("settings.glossary.auto"));
        accounts = new AccountsPanel();
        return FormBuilder.createFormBuilder()
                .addLabeledComponent(Texts.get("settings.glossary.source"), source)
                .addComponentToRightColumn(new Hint(Texts.get("settings.glossary.source.hint"), 300), 1)
                .addLabeledComponent(Texts.get("settings.glossary.path"), path)
                .addComponentToRightColumn(new Hint(Texts.get("settings.glossary.hint"), 300), 1)
                .addSeparator()
                .addComponent(accounts)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
    }

    @Override
    public boolean isModified() {
        return !source.getItem().id.equals(shown) || !path.getText().equals(GlossarySettings.getInstance(project).getState().path);
    }

    @Override
    public void apply() throws ConfigurationException {
        String text = path.getText().strip();
        if (!text.isEmpty() && !text.toLowerCase().endsWith(".md")) throw new ConfigurationException(Texts.get("error.not.markdown", text));
        GlossarySettings.getInstance(project).getState().path = path.getText();
        GlossaryService.getInstance(project).refresh(false);
        // 원본은 용어 사전 파일에 적혀 있으므로 경로를 먼저 바꾼다
        Choice chosen = source.getItem();
        if (!chosen.id.equals(shown) && !chosen.id.equals(current())) SourceSync.change(project, chosen.source);
        // 취소했거나 바뀐 경로의 파일에 다른 원본이 적혀 있을 수 있다
        showSource();
        accounts.refresh();
        project.getMessageBus().syncPublisher(GlossarySettings.CHANGED).run();
    }

    @Override
    public void reset() {
        path.setText(GlossarySettings.getInstance(project).getState().path);
        showSource();
        accounts.refresh();
    }

    private String current() {
        SourceLink link = GlossaryService.getInstance(project).link();
        return link == null ? "" : link.sourceId();
    }

    private void showSource() {
        shown = current();
        List<Choice> choices = new ArrayList<>(List.of(new Choice("", Texts.get("source.file"), null)));
        for (GlossarySource each : GlossarySource.EP.getExtensionList()) choices.add(new Choice(each.id(), each.name(), each));
        if (choices.stream().noneMatch(choice -> choice.id.equals(shown))) choices.add(new Choice(shown, shown, null));
        source.setModel(new DefaultComboBoxModel<>(choices.toArray(Choice[]::new)));
        for (Choice choice : choices) if (choice.id.equals(shown)) source.setItem(choice);
    }
}
