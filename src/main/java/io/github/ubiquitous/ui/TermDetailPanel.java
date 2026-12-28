package io.github.ubiquitous.ui;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.IdeFocusManager;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.history.GlossaryHistory;
import io.github.ubiquitous.history.TermHistory.Change;
import io.github.ubiquitous.history.TermHistory.Kind;
import io.github.ubiquitous.source.SourceLink;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.event.HyperlinkEvent;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Rectangle;
import java.awt.event.ActionListener;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/** Shows all values of the term selected in the table, and who added and edited it when. */
final class TermDetailPanel extends JBTabbedPane {

    /**
     * A commit does not change the glossary file, so when the history is older than this it is checked again on
     * selecting a term.
     */
    private static final long FRESH_MILLIS = 10_000;
    /** The columns shown at the top of the details without a title. */
    private static final Set<String> HEAD =
            Set.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, GlossaryMarkdown.TYPE, GlossaryMarkdown.DESCRIPTION);

    private final Project project;
    private final GlossaryService glossary;
    private final JEditorPane detail = HistoryView.page(), reason = HistoryView.page();
    private final HistoryView changes;
    /** Shows the table when there is a history, or the reason when there is none. */
    private final JPanel historyPage = new JPanel(new BorderLayout());
    /** Returns true when saved. */
    private final BiPredicate<Term, Map<String, String>> saver;
    /** Selects a term in the table again when the user has to return to the one being edited. */
    private final Consumer<Term> selector;
    private final JPanel page = new JPanel(new BorderLayout());
    private final JPanel viewButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT)),
            editButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    private final JBScrollPane view = scroll(detail);
    /** Set only while editing. {@link #editing} is the term as it was when editing started. */
    private @Nullable TermFields fields;
    private @Nullable Term editing;
    private boolean asking, saving;
    private @Nullable Term term;
    private @Nullable GlossaryHistory history;
    private @Nullable String problem;
    private long readAt;
    private boolean reading;

    TermDetailPanel(Project project, BiPredicate<Term, Map<String, String>> saver, Consumer<Term> selector) {
        this.project = project;
        this.saver = saver;
        this.selector = selector;
        glossary = GlossaryService.getInstance(project);
        changes = new HistoryView(project, false);
        detail.addHyperlinkListener(event -> {
            if (event.getEventType() == HyperlinkEvent.EventType.ACTIVATED) HistoryView.openCommit(project, event.getDescription());
        });
        setTabComponentInsets(JBUI.emptyInsets());
        viewButtons.add(new ActionLink(Texts.get("detail.edit"), (ActionListener) event -> edit(GlossaryMarkdown.DESCRIPTION)));
        JButton save = new JButton(Texts.get("agent.save")), cancel = new JButton(Texts.get("panel.cancel"));
        save.addActionListener(event -> saveLater());
        cancel.addActionListener(event -> close());
        editButtons.add(cancel);
        editButtons.add(save);
        page.registerKeyboardAction(event -> saveLater(), KeyStroke.getKeyStroke(KeyEvent.VK_ENTER,
                SystemInfo.isMac ? InputEvent.META_DOWN_MASK : InputEvent.CTRL_DOWN_MASK), JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        addTab(Texts.get("detail.tab"), page);
        close();
        addTab(Texts.get("detail.history"), historyPage);
    }

    /** Wraps instead of overflowing sideways in a narrow window. */
    private static final class Form extends JPanel implements Scrollable {

        private Form() {
            super(new VerticalLayout(JBUI.scale(4)));
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return JBUI.scale(16);
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return visible.height;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    private static JBScrollPane scroll(JEditorPane page) {
        JBScrollPane scroll = new JBScrollPane(page);
        scroll.setBorder(JBUI.Borders.empty());
        return scroll;
    }

    /**
     * A null {@code term} means that no term or several are selected. With {@code same}, the table was only filled
     * again, so edits are kept. If another term is selected while editing, asks whether to save.
     */
    void show(@Nullable Term term, boolean same) {
        if (fields != null && same && term != null) {
            rebase(term);
            return;
        }
        if (fields != null && !changes().isEmpty()) {
            if (!same && term != null && !term.equals(editing) && !asking) {
                asking = true;
                ApplicationManager.getApplication().invokeLater(() -> ask(term), project.getDisposed());
            }
            return;
        }
        boolean changed = !Objects.equals(this.term, term);
        this.term = term;
        if (changed || fields != null && !same) close();
        if (changed) render();
        if (term != null) read(false);
    }

    private void ask(Term next) {
        Term before = editing;
        try {
            if (fields == null || before == null) return;
            int answer = Messages.showYesNoCancelDialog(project, Texts.get("detail.unsaved", before.word()), Texts.get("command.edit"),
                    Texts.get("agent.save"), Texts.get("detail.discard"), Texts.get("detail.keep"), Messages.getQuestionIcon());
            if (answer == Messages.NO) close();
            else if (answer != Messages.YES || !send()) {
                selector.accept(before);
                return;
            }
        } finally {
            asking = false;
        }
        selector.accept(next);
        show(next, false);
    }

    boolean canClose() {
        if (fields == null || editing == null || changes().isEmpty()) return true;
        int answer = Messages.showYesNoCancelDialog(project, Texts.get("detail.unsaved", editing.word()), Texts.get("command.edit"),
                Texts.get("agent.save"), Texts.get("detail.discard"), Texts.get("detail.keep"), Messages.getQuestionIcon());
        return answer == Messages.NO || answer == Messages.YES && send();
    }

    /**
     * If the glossary changed while editing, only untouched fields get the new values. If the same field was edited,
     * the user is told when saving.
     */
    private void rebase(Term now) {
        Map<String, String> mine = changes();
        if (now.equals(editing) || mine.keySet().stream().anyMatch(column -> !now.get(column).equals(editing.get(column)))) return;
        for (String column : fields.columns()) if (!mine.containsKey(column)) fields.set(column, now.get(column));
        editing = term = now;
        render();
    }

    /** Turns the selected term into input fields and starts editing at {@code column}. */
    void edit(String column) {
        if (term == null) return;
        setSelectedIndex(0);
        if (fields == null) {
            editing = term;
            fields = new TermFields(glossary.columns(), glossary.types());
            Form form = new Form();
            form.setBorder(JBUI.Borders.empty(4, 8, 8, 8));
            for (String name : fields.columns()) {
                fields.set(name, editing.get(name));
                JBLabel label = new JBLabel(glossary.title(name));
                label.setForeground(UIUtil.getContextHelpForeground());
                label.setLabelFor(fields.get(name));
                form.add(label);
                form.add(fields.get(name));
            }
            // The number of lines is known only once the width is set, so adjust the height once more
            form.addComponentListener(new ComponentAdapter() {
                @Override
                public void componentResized(ComponentEvent event) {
                    ApplicationManager.getApplication().invokeLater(form::revalidate, ModalityState.any());
                }
            });
            JBScrollPane scroll = new JBScrollPane(form);
            scroll.setBorder(JBUI.Borders.empty());
            fill(scroll, editButtons);
        }
        JComponent field = fields.get(column);
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!field.isShowing()) return;
            field.scrollRectToVisible(new Rectangle(field.getSize()));
            IdeFocusManager.getInstance(project).requestFocus(field, true);
        }, project.getDisposed());
    }

    /** The fields that differ from their first value. Differences in spacing from copying a value are ignored. */
    private Map<String, String> changes() {
        Map<String, String> changes = new LinkedHashMap<>();
        for (String column : fields.columns()) {
            String text = fields.text(column);
            if (!text.equals(editing.get(column).strip())) changes.put(column, text);
        }
        return changes;
    }

    /** Swing buttons are called without the IDE's write lock, so save when files can be changed. */
    private void saveLater() {
        ApplicationManager.getApplication().invokeLater(this::save, project.getDisposed());
    }

    private void save() {
        if (fields == null || asking) return;
        Map<String, String> changes = changes();
        if (changes.isEmpty()) close();
        else send();
    }

    private boolean send() {
        saving = true;
        try {
            return saver.test(editing, changes());
        } finally {
            saving = false;
        }
    }

    /** Call this before the table is read again. If the edit was made in the table, edits in the details stay. */
    void saved() {
        if (saving) close();
    }

    /** Closes the input fields and returns to the reading view. */
    private void close() {
        boolean focused = fields != null && UIUtil.isFocusAncestor(page);
        fields = null;
        editing = null;
        fill(view, viewButtons);
        viewButtons.setVisible(term != null);
        // Otherwise the focus moves to the search field
        if (focused) detail.requestFocusInWindow();
    }

    private void fill(JComponent center, JPanel buttons) {
        page.removeAll();
        page.add(center, BorderLayout.CENTER);
        page.add(buttons, BorderLayout.SOUTH);
        page.revalidate();
        page.repaint();
    }

    /** Reads again when the user presses refresh, even right after reading. */
    void refresh() {
        if (term != null) read(true);
    }

    private void read(boolean now) {
        // If a branch switch changed the glossary, read again even when the selected term is the same
        boolean known = history != null && term != null && history.id(term) >= 0 && history.terms().equals(glossary.terms());
        if (reading || !now && (known || problem != null) && System.currentTimeMillis() - readAt < FRESH_MILLIS) return;
        reading = true;
        GlossaryHistory last = history;
        new Task.Backgroundable(project, Texts.get("history.reading"), true) {
            private GlossaryHistory read;
            private String error;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    read = GlossaryHistory.read(project, last, indicator);
                } catch (IOException e) {
                    error = e.getMessage();
                }
            }

            @Override
            public void onFinished() {
                reading = false;
                readAt = System.currentTimeMillis();
                if (read == null && error == null) error = Texts.get("detail.canceled");
                boolean changed = read != history || !Objects.equals(error, problem);
                history = read;
                problem = error;
                if (changed) render();
                // If the glossary changed while reading, read once more
                if (read != null && term != null && read.id(term) < 0 && glossary.terms().contains(term)) {
                    ApplicationManager.getApplication().invokeLater(() -> read(true), project.getDisposed());
                }
            }
        }.queue();
    }

    private void render() {
        SourceLink link = glossary.link();
        int id = history == null || term == null ? -1 : history.id(term);
        List<Change> own = id < 0 ? null : history.of(id);
        String note = history == null ? "" : history.note(link == null ? null : GlossaryPanel.sourceName(link));
        fill(detail, term == null ? hint(Texts.get("detail.empty"))
                : detail(term, glossary.columns(), glossary.columns().stream().map(glossary::title).toList(), own, problem,
                        link == null ? null : GlossaryPanel.sourceName(link)));
        JComponent shown = changes;
        if (own == null) {
            fill(reason, hint(term == null ? Texts.get("detail.empty") : problem == null ? Texts.get("detail.reading") : problem));
            shown = scroll(reason);
        } else {
            changes.show(own, note);
        }
        if (shown == changes && changes.getParent() == historyPage) return;
        historyPage.removeAll();
        historyPage.add(shown, BorderLayout.CENTER);
        historyPage.revalidate();
        historyPage.repaint();
    }

    private static void fill(JEditorPane page, String body) {
        page.setText("<html><body>" + body + "</body></html>");
        page.setCaretPosition(0);
    }

    /**
     * With a null {@code own}, the history is being read or could not be read because of {@code problem}. The reason is
     * shown only in the history tab. {@code source} is the name of the source, or null when the file is the source.
     */
    static String detail(Term term, List<String> columns, List<String> titles, @Nullable List<Change> own,
                         @Nullable String problem, @Nullable String source) {
        String type = term.get(GlossaryMarkdown.TYPE);
        StringBuilder html = new StringBuilder("<font size=+1><b>").append(escape(term.word())).append("</b></font>&nbsp; ")
                .append(escape(term.codeInNames())).append(type.isEmpty() ? "" : gray(" · " + escape(type)));
        if (!term.description().isEmpty()) html.append("<div style='margin-top:6'>").append(escape(term.description())).append("</div>");
        StringBuilder values = new StringBuilder(), authors = new StringBuilder();
        for (int i = 0; i < columns.size(); i++) {
            // The other columns are shown above
            if (!HEAD.contains(columns.get(i))) row(values, titles.get(i), escape(term.get(columns.get(i))));
        }
        if (own != null) {
            Change added = own.stream().filter(change -> change.kind() == Kind.ADDED).reduce((first, last) -> last).orElse(null);
            Change edited = own.stream().filter(change -> change.kind() == Kind.EDITED).findFirst().orElse(null);
            row(authors, Texts.get("detail.added.by"), gray(added == null ? Texts.get("detail.older") : author(added)));
            if (edited != null) row(authors, Texts.get("detail.edited.by"), gray(author(edited)));
        }
        for (StringBuilder rows : List.of(values, authors)) {
            if (!rows.isEmpty()) html.append("<table style='margin-top:8' cellpadding=0 cellspacing=2>").append(rows).append("</table>");
        }
        if (own != null && source != null) html.append(hint(Texts.get("detail.source", source)));
        if (own == null && problem == null) html.append(hint(Texts.get("detail.reading")));
        return html.toString();
    }

    /** Leaves out empty values, so that the ones that say something stand out. */
    private static void row(StringBuilder html, String title, String value) {
        if (value.isEmpty()) return;
        html.append("<tr><td valign=top nowrap>").append(gray(escape(title))).append("&nbsp;&nbsp;&nbsp;</td><td valign=top>")
                .append(value).append("</td></tr>");
    }

    /** Who and when. Clicking the revision shows the commit that made the change. */
    private static String author(Change change) {
        if (change.version().date() == null) return Texts.get("history.uncommitted");
        return escape(change.version().author() + " · " + HistoryView.date(change)) + "&nbsp;&nbsp;" + HistoryView.link(change.version());
    }

    private static String hint(String text) {
        return text.isBlank() ? "" : "<p>" + gray(escape(text.strip())) + "</p>";
    }

    static String gray(String html) {
        return "<font color=#" + ColorUtil.toHex(UIUtil.getContextHelpForeground()) + ">" + html + "</font>";
    }

    static String escape(String text) {
        return StringUtil.escapeXmlEntities(text).replace("\n", "<br>");
    }
}
