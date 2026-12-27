package io.github.ubiquitous.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.ui.Hint;

import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.ActionListener;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** 용어 사전의 원본으로 쓸 수 있는 서비스마다 로그인 상태를 보여 주고 로그인과 로그아웃을 하게 한다. */
final class AccountsPanel extends JPanel {

    private record Row(JBLabel status, ActionLink signIn, ActionLink signOut) {
    }

    private final Map<GlossarySource, Row> rows = new LinkedHashMap<>();

    AccountsPanel() {
        super(new BorderLayout());
        FormBuilder form = FormBuilder.createFormBuilder();
        for (GlossarySource source : GlossarySource.EP.getExtensionList()) {
            Row row = new Row(new JBLabel(" "),
                    new ActionLink(Texts.get("settings.sign.in"), (ActionListener) event -> signIn(source)),
                    new ActionLink(Texts.get("settings.sign.out"), (ActionListener) event -> signOut(source)));
            row.signIn.setVisible(false);
            row.signOut.setVisible(false);
            JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            row.status.setBorder(JBUI.Borders.emptyRight(12));
            line.add(row.status);
            line.add(row.signIn);
            line.add(row.signOut);
            form.addLabeledComponent(source.name() + ":", line);
            rows.put(source, row);
        }
        form.addComponentToRightColumn(new Hint(Texts.get("settings.accounts.hint"), 300), 1);
        add(form.getPanel(), BorderLayout.CENTER);
    }

    private void signIn(GlossarySource source) {
        AtomicReference<IOException> failure = new AtomicReference<>();
        ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
            try {
                source.signIn(ProgressManager.getInstance().getProgressIndicator());
            } catch (IOException e) {
                failure.set(e);
            }
        }, Texts.get("settings.sign.in.waiting"), true, null, this);
        if (failure.get() != null) Messages.showErrorDialog(this, failure.get().getMessage(), source.name());
        refresh();
    }

    private void signOut(GlossarySource source) {
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            source.signOut();
            show(source, source.ready());
        });
    }

    /** 암호 저장소가 잠겨 있으면 기다리므로 화면을 먼저 보여 주고 채운다. */
    void refresh() {
        for (GlossarySource source : rows.keySet()) {
            ApplicationManager.getApplication().executeOnPooledThread(() -> show(source, source.ready()));
        }
    }

    private void show(GlossarySource source, boolean signedIn) {
        ApplicationManager.getApplication().invokeLater(() -> {
            Row row = rows.get(source);
            row.status.setText(Texts.get(signedIn ? "settings.signed.in" : "settings.signed.out"));
            row.signIn.setVisible(!signedIn);
            row.signOut.setVisible(signedIn);
        }, ModalityState.any());
    }
}
