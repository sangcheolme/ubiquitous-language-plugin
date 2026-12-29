package io.github.ubiquitous.discover;

import io.github.ubiquitous.Notices;
import com.intellij.execution.ExecutionException;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogBuilder;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Key;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.NotNull;

import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Finds terms in the project's code and drafts a glossary. It collects candidates, has the user confirm what will be
 * sent, and lets the user pick from the AI's drafts.
 */
public final class TermDiscovery {

    /** The number of candidates sent to the AI. More would take long to answer and be hard for a person to review. */
    private static final int MAX_CANDIDATES = 150;
    /**
     * Existing terms are sent only to avoid duplicates, so a part is enough. The rest are filtered out after the
     * answer.
     */
    private static final int MAX_GLOSSARY = 200;

    /** Set while terms are being looked for, so that the same names are not sent twice. */
    private static final Key<Boolean> RUNNING = Key.create("UbiquitousLanguage.Discovery");

    private TermDiscovery() {
    }

    /** Call this on the EDT. Runs {@code added} when terms were added. */
    public static void start(Project project, Runnable added) {
        if (project.getUserData(RUNNING) != null) {
            inform(project, Texts.get("discover.already"), NotificationType.INFORMATION);
            return;
        }
        project.putUserData(RUNNING, true);
        new Task.Backgroundable(project, Texts.get("discover.scanning"), true) {
            private Vocabulary vocabulary;
            private List<Term> terms;
            private boolean drafting;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                vocabulary = scan(project);
                terms = GlossaryService.getInstance(project).terms();
            }

            @Override
            public void onSuccess() {
                List<Vocabulary.Candidate> all = vocabulary.candidates(known(terms));
                if (all.isEmpty()) {
                    Messages.showInfoMessage(project, Texts.get("discover.nothing"), Texts.get("discover.title"));
                    return;
                }
                List<Vocabulary.Candidate> candidates = all.subList(0, Math.min(MAX_CANDIDATES, all.size()));
                String prompt = prompt(candidates, terms);
                if (!confirm(project, vocabulary.files(), all.size(), candidates.size(), prompt)) return;
                drafting = true;
                draft(project, candidates, terms, prompt, added);
            }

            @Override
            public void onFinished() {
                if (!drafting) project.putUserData(RUNNING, null);
            }
        }.queue();
    }

    /** Leaves out test code, whose names usually describe a situation, not a business term. */
    static Vocabulary scan(Project project) {
        Vocabulary vocabulary = new Vocabulary();
        ProjectFiles.readCode(project, (file, text) -> vocabulary.add(ProjectFiles.path(project, file), text));
        return vocabulary;
    }

    static Set<String> known(List<Term> terms) {
        Set<String> known = new HashSet<>();
        for (Term term : terms) {
            known.add(term.code().toLowerCase(Locale.ROOT));
            if (!term.abbreviation().isEmpty()) known.add(term.abbreviation().toLowerCase(Locale.ROOT));
        }
        return known;
    }

    static String prompt(List<Vocabulary.Candidate> candidates, List<Term> terms) {
        StringBuilder prompt = new StringBuilder("<glossary>\n");
        if (terms.isEmpty()) prompt.append("(no terms yet)\n");
        for (Term term : terms.subList(0, Math.min(MAX_GLOSSARY, terms.size()))) prompt.append(term.toLine(300)).append('\n');
        prompt.append("</glossary>\n\n<candidates>\n");
        for (Vocabulary.Candidate candidate : candidates) prompt.append(candidate.toLine()).append('\n');
        return prompt.append("</candidates>\n").toString();
    }

    /** Comments may hold sensitive content, so the text to send is shown as it is. */
    private static boolean confirm(Project project, int files, int found, int sent, String prompt) {
        JBTextArea text = new JBTextArea(prompt);
        text.setEditable(false);
        text.setFont(JBUI.Fonts.label());
        text.setCaretPosition(0);
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        String message = Texts.get("discover.confirm", files, found, sent, AiSettings.getInstance().getState().provider)
                + "\n" + Texts.get("tokens.estimate", TokenUsage.rounded(AiClient.estimateDiscover(prompt)));
        panel.add(new JBLabel("<html>" + message.replace("\n", "<br>") + "</html>"), BorderLayout.NORTH);
        panel.add(new JBScrollPane(text), BorderLayout.CENTER);
        panel.setPreferredSize(JBUI.size(720, 420));
        DialogBuilder dialog = new DialogBuilder(project).title(Texts.get("discover.title")).centerPanel(panel);
        dialog.addOkAction().setText(Texts.get("discover.send"));
        dialog.addCancelAction().setText(Texts.get("button.cancel"));
        return dialog.showAndGet();
    }

    private static void draft(Project project, List<Vocabulary.Candidate> candidates, List<Term> terms, String prompt, Runnable added) {
        new Task.Backgroundable(project, Texts.get("discover.running", AiSettings.getInstance().getState().provider), true) {
            private List<Draft> drafts;
            private String error;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                indicator.setIndeterminate(true);
                try {
                    drafts = ask(candidates, terms, prompt, indicator);
                } catch (ExecutionException e) {
                    error = e.getMessage();
                }
            }

            @Override
            public void onSuccess() {
                if (error != null) {
                    inform(project, error, NotificationType.ERROR);
                } else if (drafts.isEmpty()) {
                    inform(project, Texts.get("discover.nothing"), NotificationType.INFORMATION);
                } else {
                    review(project, drafts, added);
                }
            }

            @Override
            public void onFinished() {
                project.putUserData(RUNNING, null);
            }
        }.queue();
    }

    static List<Draft> ask(List<Vocabulary.Candidate> candidates, List<Term> terms, String prompt,
            ProgressIndicator indicator) throws ExecutionException {
        try {
            return Draft.parse(AiClient.discover(prompt, indicator), candidates, terms);
        } catch (IllegalArgumentException e) {
            throw new ExecutionException(e.getMessage(), e);
        }
    }

    private static void review(Project project, List<Draft> drafts, Runnable added) {
        DraftDialog dialog = new DraftDialog(project, drafts);
        // Save before closing the dialog so that the user's choices and edits are not lost if saving fails
        if (!dialog.showAndGet()) return;
        added.run();
        inform(project, Texts.get("discover.added", dialog.selected().size()), NotificationType.INFORMATION);
    }

    private static void inform(Project project, String message, NotificationType type) {
        ApplicationManager.getApplication().invokeLater(() -> Notices.create(message, type).notify(project), project.getDisposed());
    }

    /** Saves the chosen terms to the glossary. Saves nothing if one of them was added in the meantime. */
    static void save(Project project, List<Term> selected) throws IOException {
        GlossaryService glossary = GlossaryService.getInstance(project);
        glossary.refresh(false);
        Set<String> words = new HashSet<>(), codes = known(glossary.terms());
        for (Term term : glossary.terms()) words.add(term.word().toLowerCase(Locale.ROOT));
        for (Term term : selected) {
            if (!words.add(term.word().toLowerCase(Locale.ROOT)) | !codes.add(term.code().toLowerCase(Locale.ROOT))) {
                throw new IOException(Texts.get("discover.duplicate", term.word(), term.code()));
            }
        }
        glossary.add(selected);
    }
}
