package io.github.ubiquitous.ai;

/** An AI CLI that the plugin can run. */
public enum Provider {
    CLAUDE("Claude Code", "claude"),
    CODEX("Codex", "codex");

    private final String label;
    private final String executable;

    Provider(String label, String executable) {
        this.label = label;
        this.executable = executable;
    }

    public String executable() {
        return executable;
    }

    @Override
    public String toString() {
        return label;
    }
}
