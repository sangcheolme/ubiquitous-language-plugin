package io.github.ubiquitous.ai;

import junit.framework.TestCase;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

public class CliTest extends TestCase {

    public void testPATH의_이름이_달라도_원래_경로를_잃지_않는다() {
        Map<String, String> windows = new HashMap<>(Map.of("Path", "C:\\Windows"));
        Cli.prepend(windows, "C:\\npm", true);
        assertEquals(Map.of("Path", "C:\\npm" + File.pathSeparator + "C:\\Windows"), windows);
        // 다른 운영체제는 대소문자가 다르면 다른 변수다
        Map<String, String> mac = new HashMap<>(Map.of("Path", "x", "PATH", "/usr/bin"));
        Cli.prepend(mac, "/opt", false);
        assertEquals(Map.of("Path", "x", "PATH", "/opt" + File.pathSeparator + "/usr/bin"), mac);
        Map<String, String> empty = new HashMap<>();
        Cli.prepend(empty, "/opt", true);
        assertEquals(Map.of("PATH", "/opt"), empty);
    }

    public void testAPI_키가_있으면_알린다() {
        assertEquals("ANTHROPIC_API_KEY", Cli.apiKey(Provider.CLAUDE, Map.of("ANTHROPIC_API_KEY", "x", "OPENAI_API_KEY", "y")));
        assertNull(Cli.apiKey(Provider.CODEX, Map.of("ANTHROPIC_API_KEY", "x", "OPENAI_API_KEY", " ")));
    }
}
