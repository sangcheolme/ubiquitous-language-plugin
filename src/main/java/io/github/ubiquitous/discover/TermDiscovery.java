package io.github.ubiquitous.discover;

import com.intellij.execution.ExecutionException;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.ui.DialogBuilder;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.NotNull;

import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 프로젝트의 코드에서 용어를 찾아 사전 초안을 만든다. 후보를 모으고, 보낼 내용을 확인받고, AI의 초안에서 사용자가 고른다. */
public final class TermDiscovery {

    /** AI에 보내는 후보의 수. 많으면 답이 오래 걸리고 사람이 확인하기도 어렵다. */
    private static final int MAX_CANDIDATES = 150;
    /** 이미 있는 용어는 겹치지 않게 알려 주는 용도라 일부만 보낸다. 나머지는 답을 받은 뒤에 거른다. */
    private static final int MAX_GLOSSARY = 200;
    private static final Set<String> CODE = Set.of("java", "kt", "kts", "scala", "groovy", "ts", "tsx", "js", "jsx", "vue", "svelte",
            "py", "go", "rb", "php", "cs", "swift", "rs", "dart", "sql");

    private TermDiscovery() {
    }

    /** EDT에서 호출한다. 용어를 추가했으면 added를 부른다. */
    public static void start(Project project, Runnable added) {
        new Task.Backgroundable(project, Texts.get("discover.scanning"), true) {
            private Vocabulary vocabulary;
            private List<Term> terms;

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
                if (confirm(project, vocabulary.files(), all.size(), candidates.size(), prompt)) draft(project, candidates, terms, prompt, added);
            }
        }.queue();
    }

    /** 테스트 코드의 이름은 업무 용어가 아니라 상황을 설명하는 경우가 많아 뺀다. */
    static Vocabulary scan(Project project) {
        Vocabulary vocabulary = new Vocabulary();
        ProjectFileIndex index = ProjectFileIndex.getInstance(project);
        ProjectFiles.read(project, file -> file.getExtension() != null && CODE.contains(file.getExtension().toLowerCase())
                        && !index.isInTestSourceContent(file) && !index.isInGeneratedSources(file),
                (file, text) -> vocabulary.add(ProjectFiles.path(project, file), text));
        return vocabulary;
    }

    static Set<String> known(List<Term> terms) {
        Set<String> known = new HashSet<>();
        for (Term term : terms) {
            known.add(term.code().toLowerCase());
            if (!term.abbreviation().isEmpty()) known.add(term.abbreviation().toLowerCase());
        }
        return known;
    }

    static String prompt(List<Vocabulary.Candidate> candidates, List<Term> terms) {
        StringBuilder prompt = new StringBuilder("<glossary>\n");
        if (terms.isEmpty()) prompt.append("(no terms yet)\n");
        for (Term term : terms.subList(0, Math.min(MAX_GLOSSARY, terms.size()))) prompt.append(term.toLine()).append('\n');
        prompt.append("</glossary>\n\n<candidates>\n");
        for (Vocabulary.Candidate candidate : candidates) prompt.append(candidate.toLine()).append('\n');
        return prompt.append("</candidates>\n").toString();
    }

    /** 주석에 민감한 내용이 있을 수 있으므로 보낼 내용을 그대로 보여 준다. */
    private static boolean confirm(Project project, int files, int found, int sent, String prompt) {
        JBTextArea text = new JBTextArea(prompt);
        text.setEditable(false);
        text.setFont(JBUI.Fonts.label());
        text.setCaretPosition(0);
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        String message = Texts.get("discover.confirm", files, found, sent, AiSettings.getInstance().getState().provider);
        panel.add(new JBLabel("<html>" + message.replace("\n", "<br>") + "</html>"), BorderLayout.NORTH);
        panel.add(new JBScrollPane(text), BorderLayout.CENTER);
        panel.setPreferredSize(JBUI.size(720, 420));
        DialogBuilder dialog = new DialogBuilder(project).title(Texts.get("discover.title")).centerPanel(panel);
        dialog.addOkAction().setText(Texts.get("discover.send"));
        dialog.addCancelAction();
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
        }.queue();
    }

    static List<Draft> ask(List<Vocabulary.Candidate> candidates, List<Term> terms, String prompt, ProgressIndicator indicator) throws ExecutionException {
        try {
            return Draft.parse(AiClient.discover(prompt, indicator), candidates, terms);
        } catch (IllegalArgumentException e) {
            throw new ExecutionException(e.getMessage(), e);
        }
    }

    private static void review(Project project, List<Draft> drafts, Runnable added) {
        DraftDialog dialog = new DraftDialog(project, drafts);
        // 저장하지 못했을 때 고르고 고친 내용이 사라지지 않게 창을 닫기 전에 저장한다
        if (!dialog.showAndGet()) return;
        added.run();
        inform(project, Texts.get("discover.added", dialog.selected().size()), NotificationType.INFORMATION);
    }

    private static void inform(Project project, String message, NotificationType type) {
        ApplicationManager.getApplication().invokeLater(() -> NotificationGroupManager.getInstance()
                .getNotificationGroup("Ubiquitous Language").createNotification(message, type).notify(project), project.getDisposed());
    }

    /** 고른 용어를 사전에 저장한다. 그사이 추가된 용어와 겹치면 저장하지 않는다. */
    static void save(Project project, List<Term> selected) throws IOException {
        GlossaryService glossary = GlossaryService.getInstance(project);
        glossary.refresh(false);
        Set<String> words = new HashSet<>(), codes = known(glossary.terms());
        for (Term term : glossary.terms()) words.add(term.word().toLowerCase());
        for (Term term : selected) {
            if (!words.add(term.word().toLowerCase()) | !codes.add(term.code().toLowerCase())) {
                throw new IOException(Texts.get("discover.duplicate", term.word(), term.code()));
            }
        }
        glossary.add(selected);
    }
}
