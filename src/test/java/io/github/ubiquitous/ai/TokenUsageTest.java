package io.github.ubiquitous.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.concurrency.AppExecutorUtil;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.settings.AiSettings;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

public class TokenUsageTest extends BasePlatformTestCase {

    private static final NamingRequest REQUEST = new NamingRequest("method", "doIt", "", "JAVA", "A.java", "void doIt() {}", "");
    private String claudePath, codexPath;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        AiSettings.Data settings = AiSettings.getInstance().getState();
        claudePath = settings.claudePath;
        codexPath = settings.codexPath;
        UsageLog.getInstance().clear();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            AiSettings.Data settings = AiSettings.getInstance().getState();
            settings.provider = Provider.CLAUDE;
            settings.claudePath = claudePath;
            settings.codexPath = codexPath;
            ClaudeStandby.getInstance().stop();
            UsageLog.getInstance().clear();
        } finally {
            super.tearDown();
        }
    }

    public void testReadsValuesReportedByTheClis() {
        assertEquals(new TokenUsage(4199, 50, 52, 0), TokenUsage.claude(json("""
                {"usage":{"input_tokens":2,"cache_creation_input_tokens":4197,"cache_read_input_tokens":50,"output_tokens":52}}""")));
        // Includes what helper models used
        assertEquals(new TokenUsage(111, 5, 9, 0), TokenUsage.claude(json("""
                {"usage":{"input_tokens":1,"output_tokens":1},"modelUsage":{
                "a":{"inputTokens":1,"cacheCreationInputTokens":100,"cacheReadInputTokens":5,"outputTokens":7},
                "b":{"inputTokens":10,"outputTokens":2}}}""")));
        // input_tokens of Codex include the cache, so it is subtracted
        assertEquals(new TokenUsage(315, 24448, 122, 0), TokenUsage.codex(json("""
                {"usage":{"input_tokens":24763,"cached_input_tokens":24448,"output_tokens":122,"reasoning_output_tokens":0}}""")));
        for (String none : List.of("{}", "{\"usage\":null}", "{\"usage\":{}}", "{\"usage\":{\"input_tokens\":\"x\"}}")) {
            assertEquals(TokenUsage.UNKNOWN, TokenUsage.claude(json(none)));
            assertEquals(TokenUsage.UNKNOWN, TokenUsage.codex(json(none)));
        }
    }

    public void testEstimatesShowOnlyTwoDigits() {
        assertEquals("0", TokenUsage.rounded(0));
        assertEquals("87", TokenUsage.rounded(87));
        assertEquals("4,200", TokenUsage.rounded(4_197));
        assertEquals("100,000", TokenUsage.rounded(99_600));
        assertEquals(0, TokenUsage.estimate(""));
        assertTrue(TokenUsage.estimate("회원이 강의를 신청한다") > TokenUsage.estimate("enroll member"));
    }

    public void testAddsUpByDateAndFeatureAndDropsEntriesAfter30Days() {
        UsageLog log = new UsageLog();
        LocalDate today = LocalDate.of(2026, 3, 1);
        log.record(today.minusDays(30), UsageLog.Feature.NAMES, Provider.CLAUDE, new TokenUsage(1000, 0, 1, 0));
        log.record(today.minusDays(29), UsageLog.Feature.NAMES, Provider.CLAUDE, new TokenUsage(100, 0, 10, 0));
        log.record(today, UsageLog.Feature.NAMES, Provider.CLAUDE, new TokenUsage(20, 3, 2, 0));
        log.record(today, UsageLog.Feature.NAMES, Provider.CLAUDE, TokenUsage.UNKNOWN);
        log.record(today, UsageLog.Feature.RENAME, Provider.CODEX, new TokenUsage(7, 0, 1, 0));
        assertEquals(List.of(new UsageLog.Total(UsageLog.Feature.NAMES, Provider.CLAUDE, 2, new TokenUsage(20, 3, 2, 1)),
                new UsageLog.Total(UsageLog.Feature.RENAME, Provider.CODEX, 1, new TokenUsage(7, 0, 1, 0))), log.totals(today, 1));
        assertEquals(new TokenUsage(120, 3, 12, 1), log.totals(today, 30).getFirst().usage());

        // Remains after the IDE restarts
        var xml = com.intellij.util.xmlb.XmlSerializer.serialize(log.getState());
        UsageLog loaded = new UsageLog();
        loaded.loadState(com.intellij.util.xmlb.XmlSerializer.deserialize(xml, UsageLog.Data.class));
        assertEquals(log.totals(today, 30), loaded.totals(today, 30));
    }

    public void testRecordsTokensUsedByClaude() throws Exception {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = script("""
                read -r line
                echo '{"type":"result","structured_output":{"names":["enroll"]},"usage":{"input_tokens":300,"output_tokens":20}}'
                """);
        assertEquals(new TokenUsage(300, 0, 20, 0), ask());
        // Not counted when the AI was not called because the user is not signed in
        settings.claudePath =
                script("read -r line; echo '{\"type\":\"result\",\"is_error\":true,\"result\":\"Please run "
                + "/login\",\"usage\":{\"input_tokens\":0}}'");
        assertEquals(TokenUsage.NONE, ask());
        // When cancelled after sending, the amount used is unknown
        settings.claudePath = script("read -r line; sleep 20");
        EmptyProgressIndicator indicator = new EmptyProgressIndicator();
        AppExecutorUtil.getAppScheduledExecutorService().schedule(indicator::cancel, 500, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(TokenUsage.UNKNOWN, ask(indicator));
        assertEquals(List.of(new UsageLog.Total(UsageLog.Feature.NAMES, Provider.CLAUDE, 2, new TokenUsage(300, 0, 20, 1))),
                UsageLog.getInstance().totals(LocalDate.now(), 1));
    }

    /** modelUsage is the total of the whole conversation, so a follow-up must not be counted twice. */
    public void testCountsOnlyTheIncreaseOfAFollowUp() throws Exception {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = script("""
                read -r line
                echo '{"type":"result","structured_output":{"names":["enroll"]},"modelUsage":{"a":{"inputTokens":300,"outputTokens":20}}}'
                read -r line || exit
                echo '{"type":"result","structured_output":{"reasons":[],"newTerms":[]},"modelUsage":{"a":{"inputTokens":340,"cacheReadInputTokens":300,"outputTokens":90}}}'
                """);
        UsageLog.Meter meter = new UsageLog.Meter(UsageLog.Feature.NAMES);
        AppExecutorUtil.getAppExecutorService().submit(() -> {
            EmptyProgressIndicator indicator = new EmptyProgressIndicator();
            try (AiClient.Names answer = AiClient.names(REQUEST, new Glossary(List.of()), true, meter, indicator)) {
                assertTrue(answer.session().isAlive());
                AiClient.details(REQUEST, answer, answer.suggestion().names(), new Glossary(List.of()), meter, indicator);
            }
            // Closing without asking for reasons leaves no process behind
            AiClient.Names closed = AiClient.names(REQUEST, new Glossary(List.of()), true, new UsageLog.Meter(UsageLog.Feature.NAMES),
                    indicator);
            closed.close();
            for (int i = 0; i < 50 && closed.session().isAlive(); i++) Thread.sleep(100);
            assertFalse(closed.session().isAlive());
            return null;
        }).get();
        assertEquals(new TokenUsage(340, 300, 90, 0), meter.total());
    }

    public void testReadsTokensAndErrorsOfCodex() throws Exception {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CODEX;
        String answer = """
                while [ $# -gt 0 ]; do
                  [ "$1" = "--json" ] && json=1
                  [ "$1" = "--output-last-message" ] && out="$2"
                  shift
                done
                [ "$json" = 1 ] || exit 5
                """;
        settings.codexPath = script(answer + """
                echo '{"names":[{"name":"enroll","reason":"r","terms":[]}],"newTerms":[]}' > "$out"
                echo '{"type":"turn.completed","usage":{"input_tokens":500,"cached_input_tokens":200,"output_tokens":30}}'
                """);
        assertEquals(new TokenUsage(300, 200, 30, 0), ask());
        settings.codexPath = script(answer + "echo '{\"type\":\"turn.failed\",\"error\":{\"message\":\"not logged in\"}}'; exit 1\n");
        UsageLog.Meter meter = new UsageLog.Meter(UsageLog.Feature.NAMES);
        String message = AppExecutorUtil.getAppExecutorService().submit(() -> {
            try {
                AiClient.names(REQUEST, new Glossary(List.of()), meter, new EmptyProgressIndicator());
                return "";
            } catch (com.intellij.execution.ExecutionException e) {
                return e.getMessage();
            }
        }).get();
        assertTrue(message, message.contains("not logged in") && !message.contains("turn.failed"));
        assertEquals(TokenUsage.NONE, meter.total());
    }

    /** Reads token counts from a real response and checks that the estimate is not far off. */
    public void testLiveClaudeReportsTokens() throws Exception {
        checkEstimate(Provider.CLAUDE);
    }

    /** Codex adds far more to a request than Claude Code does. */
    public void testLiveCodexReportsTokens() throws Exception {
        checkEstimate(Provider.CODEX);
    }

    private static void checkEstimate(Provider provider) throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        AiSettings.getInstance().getState().provider = provider;
        StringBuilder candidates = new StringBuilder("<glossary>\n(no terms yet)\n</glossary>\n\n<candidates>\n");
        for (int i = 0; i < 60; i++) candidates.append("- Coupon").append(i).append(" (class, 3 files) : 결제 금액을 할인하는 권리 ").append(i)
            .append('\n');
        String prompt = candidates.append("</candidates>\nReturn at most 2 terms.\n").toString();
        AppExecutorUtil.getAppExecutorService().submit(() -> AiClient.discover(prompt, new EmptyProgressIndicator())).get();
        UsageLog.Total total = UsageLog.getInstance().totals(LocalDate.now(), 1).getFirst();
        long estimated = AiClient.estimateDiscover(prompt), actual = total.usage().input() + total.usage().cached();
        System.out.println("LIVE-TOKENS estimated " + estimated + " actual " + total.usage());
        assertEquals(UsageLog.Feature.DISCOVER, total.feature());
        assertEquals(0, total.usage().unknown());
        assertTrue(estimated + " / " + actual, estimated > actual * 0.7 && estimated < actual * 1.3);
    }

    private static TokenUsage ask() throws Exception {
        return ask(new EmptyProgressIndicator());
    }

    private static TokenUsage ask(EmptyProgressIndicator indicator) throws Exception {
        UsageLog.Meter meter = new UsageLog.Meter(UsageLog.Feature.NAMES);
        AppExecutorUtil.getAppExecutorService().submit(() -> {
            try {
                AiClient.names(REQUEST, new Glossary(List.of()), meter, indicator);
            } catch (com.intellij.execution.ExecutionException | com.intellij.openapi.progress.ProcessCanceledException ignored) {
                // Only the recorded amounts are checked here
            }
        }).get();
        return meter.total();
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static String script(String body) throws Exception {
        Path file = Files.createTempFile("cli", ".sh");
        Files.writeString(file, "#!/bin/sh\n" + body);
        assertTrue(file.toFile().setExecutable(true));
        return file.toString();
    }
}
