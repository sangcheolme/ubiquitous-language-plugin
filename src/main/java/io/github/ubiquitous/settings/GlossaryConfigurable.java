package io.github.ubiquitous.settings;

import com.intellij.ide.DataManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.NoAutomaticReset;
import com.intellij.openapi.options.ex.Settings;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.dsl.builder.BottomGap;
import com.intellij.ui.dsl.builder.Panel;
import com.intellij.ui.dsl.builder.Row;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.SourceLink;
import io.github.ubiquitous.source.SourceSync;
import org.jetbrains.annotations.Nullable;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * NoAutomaticReset이 없으면 표를 고르러 브라우저에 다녀왔을 때 IDE가 밖에서 설정이 바뀐 줄 알고 reset을 불러
 * 고른 표를 지운다.
 */
public final class GlossaryConfigurable implements Configurable, NoAutomaticReset {

    /** source가 null이면 프로젝트의 파일이거나, 이 플러그인이 모르는 원본이다. id는 파일일 때 빈 문자열이다. */
    private record Choice(String id, String label, @Nullable GlossarySource source) {
        @Override
        public String toString() {
            return label;
        }
    }

    /** plugin.xml에 적은 이 화면의 id. */
    private static final String ID = "io.github.ubiquitous.settings.project";

    private final Project project;
    private ComboBox<Choice> source;
    /** 화면을 열 때의 원본. 사용자가 원본을 골랐는지 구별한다. */
    private String shown = "";
    private TextFieldWithBrowseButton path;
    /** 고른 원본에 따라 다시 그리는 부분. */
    private JPanel content;
    /** 고른 원본에 저장해 둔 로그인. 아직 읽는 중이면 null이다. */
    private @Nullable Map<String, String> logins;
    /** 고르고 아직 적용하지 않은 용어 표. */
    private SourceSync.@Nullable Selection selection;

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
        path = SettingsLayout.fileField(project, FileChooserDescriptorFactory.singleFile().withExtensionFilter("md"),
                Texts.get("settings.glossary.auto"), this::relative);
        content = new JPanel(new BorderLayout());
        source.addActionListener(event -> {
            selection = null;
            showChosen();
        });
        return SettingsLayout.panel(panel -> {
            SettingsLayout.row(panel, Texts.get("settings.glossary.source"), row -> row.cell(source)).bottomGap(BottomGap.MEDIUM);
            panel.row((JLabel) null, SettingsLayout.unit(row -> SettingsLayout.fill(row.cell(content))));
        });
    }

    /** 팀원과 함께 쓸 수 있게 프로젝트 안의 파일은 상대 경로로 적는다. */
    private String relative(String chosen) {
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        String inside = root == null ? null : FileUtil.getRelativePath(root.getPath(), FileUtil.toSystemIndependentName(chosen), '/');
        return inside == null || inside.startsWith("../") ? chosen : inside;
    }

    private void showChosen() {
        logins = null;
        render();
        refreshLogins();
    }

    /** 암호 저장소가 잠겨 있으면 기다리므로 화면을 먼저 보여 주고 채운다. */
    private void refreshLogins() {
        GlossarySource wanted = source.getItem().source;
        if (wanted == null) return;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            Map<String, String> saved = wanted.logins();
            ApplicationManager.getApplication().invokeLater(() -> {
                // 읽는 사이에 다른 원본을 골랐을 수 있다
                if (wanted != source.getItem().source || saved.equals(logins)) return;
                logins = saved;
                render();
            }, ModalityState.any());
        });
    }

    /** 고른 원본에 필요한 것만 보여 준다. */
    private void render() {
        Choice chosen = source.getItem();
        content.removeAll();
        content.add(SettingsLayout.panel(panel -> {
            if (chosen.source != null) SettingsLayout.group(panel, Texts.get("settings.connection", chosen.label), group -> {
                accounts(group, chosen.source);
                SettingsLayout.row(group, Texts.get("settings.table"), row -> table(row, chosen.source));
            });
            boolean file = chosen.id.isEmpty();
            SettingsLayout.group(panel, Texts.get(file ? "source.file" : "settings.glossary.copy"), group ->
                    SettingsLayout.row(group, Texts.get("settings.glossary.path"), row -> SettingsLayout.comment(
                            SettingsLayout.fill(row.cell(path)), Texts.get(file ? "settings.glossary.hint" : "settings.glossary.copy.hint"))));
        }));
        content.revalidate();
        content.repaint();
    }

    /** 로그인은 여러 프로젝트가 함께 쓰므로 Apply를 기다리지 않고 바로 저장한다. */
    private void accounts(Panel group, GlossarySource source) {
        String label = Texts.get("settings.accounts");
        if (logins == null || logins.isEmpty()) {
            SettingsLayout.row(group, label, row -> {
                row.button(Texts.get("settings.sign.in.open"), SettingsLayout.unit(event -> signIn(source)));
                SettingsLayout.status(row, logins == null ? "" : Texts.get("settings.signed.out"));
            });
            return;
        }
        for (Map.Entry<String, String> login : logins.entrySet()) {
            SettingsLayout.row(group, label, row -> {
                row.label(login.getValue());
                row.link(Texts.get("settings.sign.out"), SettingsLayout.unit(event -> signOut(source, login.getKey())));
            });
            label = "";
        }
        if (source.manyLogins()) SettingsLayout.row(group, "", row -> SettingsLayout.comment(
                row.button(Texts.get("settings.sign.in.more"), SettingsLayout.unit(event -> signIn(source))), Texts.get("settings.accounts.hint")));
    }

    private void signIn(GlossarySource source) {
        try {
            source.signIn(content);
        } catch (IOException e) {
            Messages.showErrorDialog(content, e.getMessage(), source.name());
        }
        refreshLogins();
    }

    private void signOut(GlossarySource source, String login) {
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            source.signOut(login);
            refreshLogins();
        });
    }

    private void table(Row row, GlossarySource source) {
        GlossaryService glossary = GlossaryService.getInstance(project);
        SourceLink link = glossary.link();
        boolean linked = link != null && link.sourceId().equals(source.id());
        String location = selection != null ? selection.location() : linked ? link.location() : null;
        if (location != null && !source.accepts(location)) {
            row.button(Texts.get("settings.table.choose"), SettingsLayout.unit(event -> choose(source)));
            SettingsLayout.status(row, Texts.get("source.bad.location", source.name(), location));
            return;
        }
        row.button(Texts.get(location == null ? "settings.table.choose" : "settings.table.change"), SettingsLayout.unit(event -> choose(source)));
        if (location == null) {
            SettingsLayout.status(row, Texts.get("settings.table.none"));
            return;
        }
        row.label(Texts.get("settings.table.terms", selection != null ? selection.terms() : glossary.terms().size()));
        row.browserLink(Texts.get("source.open"), source.url(location));
    }

    private void choose(GlossarySource source) {
        SourceSync.Selection chosen = SourceSync.choose(project, source);
        if (chosen != null) selection = chosen;
        render();
        // 설정 창은 이 화면을 누를 때만 바뀌었는지 보므로, 다른 창에서 표를 골랐다고 알린다
        Settings settings = Settings.KEY.getData(DataManager.getInstance().getDataContext(content));
        if (settings != null) settings.checkModified(ID);
        // 표를 고르며 로그인했을 수 있다
        refreshLogins();
    }

    @Override
    public boolean isModified() {
        return selection != null || !source.getItem().id.equals(shown) || !path.getText().equals(GlossarySettings.getInstance(project).getState().path);
    }

    @Override
    public void apply() throws ConfigurationException {
        String text = path.getText().strip();
        if (!text.isEmpty() && !text.toLowerCase(Locale.ROOT).endsWith(".md")) throw new ConfigurationException(Texts.get("error.not.markdown", text));
        Choice chosen = source.getItem();
        if (chosen.source != null && !chosen.id.equals(shown) && selection == null) throw new ConfigurationException(Texts.get("settings.table.required"));
        GlossarySettings.getInstance(project).getState().path = path.getText();
        GlossaryService.getInstance(project).refresh(false);
        // 원본은 용어 사전 파일에 적혀 있으므로 경로를 먼저 바꾼다
        if (selection != null) SourceSync.connect(project, chosen.source, selection.location());
        else if (!chosen.id.equals(shown) && !chosen.id.equals(current())) SourceSync.change(project, null);
        // 취소했거나 바뀐 경로의 파일에 다른 원본이 적혀 있을 수 있다
        showSource();
        project.getMessageBus().syncPublisher(GlossarySettings.CHANGED).run();
    }

    @Override
    public void reset() {
        path.setText(GlossarySettings.getInstance(project).getState().path);
        showSource();
    }

    private String current() {
        SourceLink link = GlossaryService.getInstance(project).link();
        return link == null ? "" : link.sourceId();
    }

    private void showSource() {
        shown = current();
        List<Choice> choices = new ArrayList<>(List.of(new Choice("", Texts.get("source.file"), null)));
        for (GlossarySource each : GlossarySource.available(shown)) choices.add(new Choice(each.id(), each.name(), each));
        if (choices.stream().noneMatch(choice -> choice.id.equals(shown))) choices.add(new Choice(shown, shown, null));
        source.setModel(new DefaultComboBoxModel<>(choices.toArray(Choice[]::new)));
        for (Choice choice : choices) if (choice.id.equals(shown)) source.setItem(choice);
        selection = null;
        showChosen();
    }
}
