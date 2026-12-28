package io.github.ubiquitous.ui;

import com.intellij.util.ui.JBUI;

import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Dimension;

/** A hint that wraps to the width of the window. Long text does not widen the settings window. */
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

    /** The required height is known only once the width is set. */
    @Override
    public void setBounds(int x, int y, int width, int height) {
        boolean resized = width != getWidth();
        super.setBounds(x, y, width, height);
        if (resized) SwingUtilities.invokeLater(this::revalidate);
    }
}
