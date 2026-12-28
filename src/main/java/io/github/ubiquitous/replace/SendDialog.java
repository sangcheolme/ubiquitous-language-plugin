package io.github.ubiquitous.replace;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.CheckBoxList;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.settings.AiSettings;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Asks whether to apply a changed term with the AI. Whole files are sent, so every file is listed and can be left out.
 * Files that seem to hold a password are at the top and not selected.
 */
final class SendDialog extends DialogWrapper {

    private final TermChange change;
    private final Map<String, ProjectCopy.Source> sources;
    private final Set<String> sensitive;
    /** Files with the old term that are never sent. */
    private final List<String> secret;
    private final CheckBoxList<String> files = new CheckBoxList<>();
    private final JBLabel message = new JBLabel();

    SendDialog(Project project, TermChange change, Map<String, ProjectCopy.Source> sources, Set<String> sensitive, List<String> secret) {
        super(project);
        this.change = change;
        this.sources = sources;
        this.sensitive = sensitive;
        this.secret = secret;
        // Then other settings files, because the check can miss a password
        List<String> paths = sources.keySet().stream().sorted(Comparator.comparing((String path) -> sensitive.contains(path) ? 0
                : ProjectFiles.isSettings(sources.get(path).file().getName()) ? 1 : 2)).toList();
        for (String path : paths) {
            boolean flagged = sensitive.contains(path);
            files.addItem(path, flagged ? path + "  " + Texts.get("replace.sensitive.mark") : path, !flagged);
        }
        files.setCheckBoxListListener((index, value) -> update());
        setTitle(Texts.get("replace.title"));
        setOKButtonText(Texts.get("replace.yes"));
        setCancelButtonText(Texts.get("replace.no"));
        init();
        update();
    }

    private void update() {
        Map<String, ProjectCopy.Source> selected = selected();
        String text = Texts.get("replace.question", change.from(), change.to(), sources.size()) + "\n"
                + Texts.get("replace.sends", selected.size(),
                TokenUsage.rounded(selected.values().stream().mapToLong(source -> TokenUsage.estimate(source.text())).sum()),
                AiSettings.getInstance().getState().provider)
                + (sensitive.isEmpty() ? "" : "\n" + Texts.get("replace.sensitive", sensitive.size()))
                + (secret.isEmpty() ? "" : "\n" + Texts.get("replace.secret", secret.size(), String.join(", ",
                secret.subList(0, Math.min(3, secret.size()))) + (secret.size() > 3 ? " …" : "")));
        message.setText("<html>" + StringUtil.escapeXmlEntities(text).replace("\n", "<br>") + "</html>");
        setOKActionEnabled(!selected.isEmpty());
    }

    /** Files that keep the old term because the AI does not get them. */
    List<String> unsent() {
        List<String> unsent = new ArrayList<>(sources.keySet());
        unsent.removeAll(selected().keySet());
        unsent.addAll(secret);
        return unsent;
    }

    /** The chosen files in their original order. */
    Map<String, ProjectCopy.Source> selected() {
        Map<String, ProjectCopy.Source> selected = new LinkedHashMap<>();
        sources.forEach((path, source) -> {
            if (files.isItemSelected(path)) selected.put(path, source);
        });
        return selected;
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        panel.add(message, BorderLayout.NORTH);
        panel.add(new JBScrollPane(files), BorderLayout.CENTER);
        panel.setPreferredSize(JBUI.size(600, 320));
        return panel;
    }
}
