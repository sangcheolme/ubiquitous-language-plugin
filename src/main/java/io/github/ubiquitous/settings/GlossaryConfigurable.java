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
 * Without NoAutomaticReset, coming back from choosing a table in the browser makes the IDE think the settings changed
 * outside, and its reset clears the chosen table.
 */
public final class GlossaryConfigurable implements Configurable, NoAutomaticReset {

    /**
     * A null {@code source} is the project's file or a source this plugin does not know. {@code id} is empty for the
     * file.
     */
    private record Choice(String id, String label, @Nullable GlossarySource source) {
        @Override
        public String toString() {
            return label;
        }
    }

    /** The id of this page in plugin.xml. */
    private static final String ID = "io.github.ubiquitous.settings.project";

    private final Project project;
    private ComboBox<Choice> source;
    /** The source when the page was opened, to tell whether the user chose another. */
    private String shown = "";
    private TextFieldWithBrowseButton path;
    /** The part redrawn for the selected source. */
    private JPanel content;
    /** The stored logins of the selected source, or null while they are being read. */
    private @Nullable Map<String, String> logins;
    /** A glossary table that was chosen but not applied yet. */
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

    /** Writes files inside the project as relative paths so that the team can share them. */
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

    /** A locked password store blocks, so the page is shown first and filled in later. */
    private void refreshLogins() {
        GlossarySource wanted = source.getItem().source;
        if (wanted == null) return;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            Map<String, String> saved = wanted.logins();
            ApplicationManager.getApplication().invokeLater(() -> {
                // Another source may have been selected in the meantime
                if (wanted != source.getItem().source || saved.equals(logins)) return;
                logins = saved;
                render();
            }, ModalityState.any());
        });
    }

    /** Shows only what the selected source needs. */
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
                            SettingsLayout.fill(row.cell(path)), Texts.get(file
                                    ? "settings.glossary.hint" : "settings.glossary.copy.hint"))));
        }));
        content.revalidate();
        content.repaint();
    }

    /** Logins are shared by projects, so they are saved at once without waiting for Apply. */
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
                row.button(Texts.get("settings.sign.in.more"), SettingsLayout.unit(event -> signIn(source))),
                Texts.get("settings.accounts.hint")));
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
        row.button(Texts.get(location == null ? "settings.table.choose" : "settings.table.change"),
                SettingsLayout.unit(event -> choose(source)));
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
        // The settings window checks for changes only on clicks in this page, so tell it that a table was chosen in
        // another window
        Settings settings = Settings.KEY.getData(DataManager.getInstance().getDataContext(content));
        if (settings != null) settings.checkModified(ID);
        // The user may have signed in while choosing a table
        refreshLogins();
    }

    @Override
    public boolean isModified() {
        return selection != null || !source.getItem().id.equals(shown)
                || !path.getText().equals(GlossarySettings.getInstance(project).getState().path);
    }

    @Override
    public void apply() throws ConfigurationException {
        String text = path.getText().strip();
        if (!text.isEmpty() && !text.toLowerCase(Locale.ROOT).endsWith(".md"))
            throw new ConfigurationException(Texts.get("error.not.markdown", text));
        Choice chosen = source.getItem();
        if (chosen.source != null && !chosen.id.equals(shown) && selection == null)
            throw new ConfigurationException(Texts.get("settings.table.required"));
        GlossarySettings.getInstance(project).getState().path = path.getText();
        GlossaryService.getInstance(project).refresh(false);
        // The source is written in the glossary file, so change the path first
        if (selection != null) SourceSync.connect(project, chosen.source, selection.location());
        else if (!chosen.id.equals(shown) && !chosen.id.equals(current())) SourceSync.change(project, null);
        // The user may have cancelled, or the file at the new path may name another source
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
