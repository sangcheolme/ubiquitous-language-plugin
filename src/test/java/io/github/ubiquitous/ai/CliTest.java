package io.github.ubiquitous.ai;

import junit.framework.TestCase;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class CliTest extends TestCase {

    public void testKeepsTheOriginalPathWhateverPathIsCalled() {
        Map<String, String> windows = new HashMap<>(Map.of("Path", "C:\\Windows"));
        Cli.prepend(windows, "C:\\npm", true);
        assertEquals(Map.of("Path", "C:\\npm" + File.pathSeparator + "C:\\Windows"), windows);
        // On other operating systems, names in different case are different variables
        Map<String, String> mac = new HashMap<>(Map.of("Path", "x", "PATH", "/usr/bin"));
        Cli.prepend(mac, "/opt", false);
        assertEquals(Map.of("Path", "x", "PATH", "/opt" + File.pathSeparator + "/usr/bin"), mac);
        Map<String, String> empty = new HashMap<>();
        Cli.prepend(empty, "/opt", true);
        assertEquals(Map.of("PATH", "/opt"), empty);
    }

    public void testLooksInsideTheChatGptAppLast() {
        String app = "/Applications/ChatGPT.app/Contents/Resources/codex-cli/bin";
        List<String> codex = Cli.directories(Provider.CODEX, "/a" + File.pathSeparator + "/b", "/home", true);
        assertEquals(List.of("/a", "/b", "/opt/homebrew/bin", "/usr/local/bin", "/home/.local/bin", app, "/home" + app), codex);
        // Only Codex is in that app, and only on macOS is it at that path
        assertFalse(Cli.directories(Provider.CLAUDE, null, "/home", true).contains(app));
        assertFalse(Cli.directories(Provider.CODEX, null, "/home", false).contains(app));
    }

    public void testReportsAnApiKey() {
        assertEquals("ANTHROPIC_API_KEY", Cli.apiKey(Provider.CLAUDE, Map.of("ANTHROPIC_API_KEY", "x", "OPENAI_API_KEY", "y")));
        assertNull(Cli.apiKey(Provider.CODEX, Map.of("ANTHROPIC_API_KEY", "x", "OPENAI_API_KEY", " ")));
    }
}
