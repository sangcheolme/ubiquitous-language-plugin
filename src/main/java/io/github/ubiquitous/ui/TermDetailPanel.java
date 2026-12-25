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
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.HTMLEditorKitBuilder;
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
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/** 표에서 고른 용어의 모든 값과 누가 언제 등록하고 고쳤는지 보여 준다. */
final class TermDetailPanel extends JBTabbedPane {

    /** 커밋해도 사전 파일은 바뀌지 않으므로, 이보다 오래되었으면 용어를 고를 때 다시 확인한다. */
    private static final long FRESH_MILLIS = 10_000;

    private final Project project;
    private final GlossaryService glossary;
    private final JEditorPane detail = page(), changes = page();
    /** 저장하면 true를 돌려준다. */
    private final BiPredicate<Term, Map<String, String>> saver;
    /** 고치던 용어로 돌아가야 할 때 표에서 다시 고른다. */
    private final Consumer<Term> selector;
    private final JPanel page = new JPanel(new BorderLayout());
    private final JPanel viewButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT)), editButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    private final JBScrollPane view = scroll(detail);
    /** 고치는 중일 때만 있다. editing은 고치기 시작할 때의 용어다. */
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
        addTab(Texts.get("detail.history"), scroll(changes));
    }

    /** 창이 좁아도 입력란이 가로로 넘치지 않고 줄을 바꾸게 한다. */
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

    private static JEditorPane page() {
        JEditorPane page = new JEditorPane();
        page.setEditorKit(new HTMLEditorKitBuilder().withWordWrapViewFactory().build());
        page.setEditable(false);
        page.setOpaque(false);
        page.setBorder(JBUI.Borders.empty(8));
        return page;
    }

    private static JBScrollPane scroll(JEditorPane page) {
        JBScrollPane scroll = new JBScrollPane(page);
        scroll.setBorder(JBUI.Borders.empty());
        return scroll;
    }

    /**
     * term이 null이면 고른 용어가 없거나 여러 개다. same이면 표를 다시 채운 것이라, 고치던 내용을 그대로 둔다.
     * 고치던 중에 다른 용어를 골랐으면 저장할지 묻는다.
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

    /** 고치는 동안 사전이 바뀌었으면, 손대지 않은 칸에만 새 값을 넣는다. 같은 칸을 고쳤으면 저장할 때 알린다. */
    private void rebase(Term now) {
        Map<String, String> mine = changes();
        if (now.equals(editing) || mine.keySet().stream().anyMatch(column -> !now.get(column).equals(editing.get(column)))) return;
        for (String column : fields.columns()) if (!mine.containsKey(column)) fields.set(column, now.get(column));
        editing = term = now;
        render();
    }

    /** 고른 용어를 입력란으로 바꿔 보여 주고 column부터 고치게 한다. */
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
            // 너비가 정해져야 줄 수를 알 수 있으므로 높이를 한 번 더 맞춘다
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

    /** 처음 값과 달라진 칸. 값을 그대로 옮겨 적으며 생긴 공백 차이는 뺀다. */
    private Map<String, String> changes() {
        Map<String, String> changes = new LinkedHashMap<>();
        for (String column : fields.columns()) {
            String text = fields.text(column);
            if (!text.equals(editing.get(column).strip())) changes.put(column, text);
        }
        return changes;
    }

    /** Swing 버튼은 IDE의 쓰기 잠금 없이 불리므로, 파일을 고칠 수 있는 때에 저장한다. */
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

    /** 표를 다시 읽기 전에 부른다. 표에서 바로 고친 것이면 상세에서 고치던 내용은 그대로 둔다. */
    void saved() {
        if (saving) close();
    }

    /** 입력란을 닫고 읽는 화면으로 돌아간다. */
    private void close() {
        boolean focused = fields != null && UIUtil.isFocusAncestor(page);
        fields = null;
        editing = null;
        fill(view, viewButtons);
        viewButtons.setVisible(term != null);
        // 그대로 두면 포커스가 검색란으로 옮겨 간다
        if (focused) detail.requestFocusInWindow();
    }

    private void fill(JComponent center, JPanel buttons) {
        page.removeAll();
        page.add(center, BorderLayout.CENTER);
        page.add(buttons, BorderLayout.SOUTH);
        page.revalidate();
        page.repaint();
    }

    /** 새로고침을 눌렀으면 방금 읽었어도 다시 읽는다. */
    void refresh() {
        if (term != null) read(true);
    }

    private void read(boolean now) {
        boolean known = history != null && term != null && history.id(term) >= 0;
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
                // 읽는 동안 사전이 바뀌었으면 한 번 더 읽는다
                if (read != null && term != null && read.id(term) < 0 && glossary.terms().contains(term)) {
                    ApplicationManager.getApplication().invokeLater(() -> read(true), project.getDisposed());
                }
            }
        }.queue();
    }

    private void render() {
        SourceLink link = glossary.link();
        String note = link == null ? "" : Texts.get("history.note.source", GlossaryPanel.sourceName(link));
        int id = history == null || term == null ? -1 : history.id(term);
        List<Change> own = id < 0 ? null : history.of(id);
        fill(detail, term == null ? hint(Texts.get("detail.empty"))
                : detail(term, glossary.columns(), glossary.columns().stream().map(glossary::title).toList(), own, problem) + (own == null || !history.committed() ? "" : hint(note)));
        fill(changes, term == null ? hint(Texts.get("detail.empty"))
                : own == null ? hint(problem == null ? Texts.get("detail.reading") : problem)
                : !history.committed() ? changes(own) + hint(Texts.get("detail.uncommitted"))
                : changes(own) + hint(history.complete() ? note : note + "\n" + Texts.get("history.note.limit", GlossaryHistory.LIMIT)));
    }

    private static void fill(JEditorPane page, String body) {
        page.setText("<html><body>" + body + "</body></html>");
        page.setCaretPosition(0);
    }

    /** own이 null이면 이력을 읽는 중이거나, problem 때문에 읽지 못했다. 읽지 못한 이유는 수정 이력 탭에만 적는다. */
    static String detail(Term term, List<String> columns, List<String> titles, @Nullable List<Change> own, @Nullable String problem) {
        StringBuilder html = new StringBuilder("<b>").append(escape(term.word())).append("</b> = ").append(escape(term.codeInNames())).append("<br><br><table>");
        for (int i = 0; i < columns.size(); i++) {
            String column = columns.get(i);
            if (!column.equals(GlossaryMarkdown.TERM) && !column.equals(GlossaryMarkdown.CODE)) row(html, titles.get(i), term.get(column));
        }
        if (own != null) {
            Change added = own.stream().filter(change -> change.kind() == Kind.ADDED).reduce((first, last) -> last).orElse(null);
            Change edited = own.stream().filter(change -> change.kind() == Kind.EDITED).findFirst().orElse(null);
            row(html, Texts.get("detail.added.by"), added == null ? Texts.get("detail.older") : author(added));
            row(html, Texts.get("detail.added.at"), added == null || added.version().date() == null ? "" : date(added));
            row(html, Texts.get("detail.edited.by"), edited == null ? "" : author(edited));
            row(html, Texts.get("detail.edited.at"), edited == null || edited.version().date() == null ? "" : date(edited));
        }
        html.append("</table>");
        if (own == null && problem == null) html.append(hint(Texts.get("detail.reading")));
        return html.toString();
    }

    private static void row(StringBuilder html, String title, String value) {
        html.append("<tr><td valign=top nowrap>").append(gray(escape(title))).append("&nbsp;&nbsp;</td><td valign=top>")
                .append(value.isEmpty() ? gray("-") : escape(value)).append("</td></tr>");
    }

    static String changes(List<Change> own) {
        if (own.isEmpty()) return hint(Texts.get("history.none"));
        StringBuilder html = new StringBuilder();
        for (Change change : own) {
            String author = change.version().date() == null ? "" : " · " + change.version().author();
            html.append("<p>").append(gray(escape(date(change) + author))).append("<br>")
                    .append(escape(HistoryDialog.summary(change, "\n")));
            String message = change.version().message();
            if (!message.isEmpty()) html.append("<br>").append(gray(escape(message)));
            html.append("</p><br>");
        }
        return html.toString();
    }

    private static String date(Change change) {
        return change.version().date() == null ? Texts.get("history.uncommitted") : DateFormatUtil.formatDateTime(change.version().date());
    }

    private static String author(Change change) {
        return change.version().date() == null ? Texts.get("history.uncommitted") : change.version().author();
    }

    private static String hint(String text) {
        return text.isBlank() ? "" : "<p>" + gray(escape(text.strip())) + "</p>";
    }

    private static String gray(String html) {
        return "<font color=#" + ColorUtil.toHex(UIUtil.getContextHelpForeground()) + ">" + html + "</font>";
    }

    private static String escape(String text) {
        return StringUtil.escapeXmlEntities(text).replace("\n", "<br>");
    }
}
