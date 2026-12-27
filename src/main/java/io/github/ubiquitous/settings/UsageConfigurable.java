package io.github.ubiquitous.settings;

import com.intellij.openapi.options.Configurable;
import io.github.ubiquitous.Texts;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;

/** 토큰 사용량을 보여 주는 설정 화면. 저장할 값은 없다. */
public final class UsageConfigurable implements Configurable {

    private UsagePanel usage;

    @Override
    public String getDisplayName() {
        return Texts.get("tokens.title");
    }

    @Override
    public JComponent createComponent() {
        usage = new UsagePanel();
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(usage, BorderLayout.NORTH);
        return panel;
    }

    @Override
    public boolean isModified() {
        return false;
    }

    @Override
    public void apply() {
    }

    @Override
    public void reset() {
        usage.refresh();
    }
}
