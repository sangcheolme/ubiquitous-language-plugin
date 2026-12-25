package io.github.ubiquitous.ui;

import com.intellij.util.ui.JBUI;

import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Dimension;

/** 창 폭에 맞춰 줄을 바꾸는 안내문. 글이 길어도 설정 창을 넓히지 않는다. */
public final class Hint extends JTextArea {

    private final int preferred;

    public Hint(String text, int preferred) {
        super(text);
        this.preferred = preferred;
        setLineWrap(true);
        setWrapStyleWord(true);
        setEditable(false);
        setFocusable(false);
        setOpaque(false);
        setBorder(JBUI.Borders.empty());
        setFont(JBUI.Fonts.smallFont());
        setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND);
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(JBUI.scale(preferred), super.getPreferredSize().height);
    }

    @Override
    public Dimension getMinimumSize() {
        return new Dimension(0, super.getPreferredSize().height);
    }

    /** 필요한 높이는 폭이 정해져야 알 수 있다. */
    @Override
    public void setBounds(int x, int y, int width, int height) {
        boolean resized = width != getWidth();
        super.setBounds(x, y, width, height);
        if (resized) SwingUtilities.invokeLater(this::revalidate);
    }
}
