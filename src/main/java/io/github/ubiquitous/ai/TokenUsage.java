package io.github.ubiquitous.ai;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.ubiquitous.Texts;

/**
 * CLI가 알려 준 토큰 수. input은 새로 읽은 입력, cached는 캐시에서 다시 읽은 입력이다.
 * unknown은 취소하거나 CLI가 알려 주지 않아 토큰 수를 모르는 요청의 수다.
 */
public record TokenUsage(long input, long cached, long output, int unknown) {

    public static final TokenUsage NONE = new TokenUsage(0, 0, 0, 0);
    public static final TokenUsage UNKNOWN = new TokenUsage(0, 0, 0, 1);

    /** 실제 Claude로 잰 값이다. 코드와 영어는 2.5글자가 1토큰, 한글은 1글자가 1.4토큰쯤이다. */
    private static final double ASCII_PER_TOKEN = 2.5, TOKENS_PER_OTHER = 1.4;

    public TokenUsage plus(TokenUsage other) {
        return new TokenUsage(input + other.input, cached + other.cached, output + other.output, unknown + other.unknown);
    }

    TokenUsage minus(TokenUsage other) {
        return new TokenUsage(input - other.input, cached - other.cached, output - other.output, unknown - other.unknown);
    }

    /** Claude Code의 result 이벤트. 보조 모델까지 합친 modelUsage가 있으면 그것을 쓴다. */
    static TokenUsage claude(JsonObject event) {
        if (event.get("modelUsage") instanceof JsonObject models && !models.isEmpty()) {
            TokenUsage total = NONE;
            for (String model : models.keySet()) {
                if (!(models.get(model) instanceof JsonObject usage)) continue;
                total = total.plus(new TokenUsage(number(usage, "inputTokens") + number(usage, "cacheCreationInputTokens"),
                        number(usage, "cacheReadInputTokens"), number(usage, "outputTokens"), 0));
            }
            if (!total.equals(NONE)) return total;
        }
        if (!(event.get("usage") instanceof JsonObject usage)) return UNKNOWN;
        return known(new TokenUsage(number(usage, "input_tokens") + number(usage, "cache_creation_input_tokens"),
                number(usage, "cache_read_input_tokens"), number(usage, "output_tokens"), 0));
    }

    /** Codex의 turn.completed 이벤트. input_tokens에는 캐시에서 읽은 것도 들어 있다. */
    static TokenUsage codex(JsonObject event) {
        if (!(event.get("usage") instanceof JsonObject usage)) return UNKNOWN;
        long cached = number(usage, "cached_input_tokens");
        return known(new TokenUsage(Math.max(0, number(usage, "input_tokens") - cached), cached, number(usage, "output_tokens"), 0));
    }

    private static TokenUsage known(TokenUsage usage) {
        return usage.equals(NONE) ? UNKNOWN : usage;
    }

    private static long number(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() ? value.getAsLong() : 0;
    }

    /** 보내기 전에 어림한 토큰 수. */
    public static long estimate(String text) {
        long ascii = text.chars().filter(c -> c < 128).count();
        return Math.round(ascii / ASCII_PER_TOKEN + (text.length() - ascii) * TOKENS_PER_OTHER);
    }

    /** 어림한 값이 정확해 보이지 않게 앞 두 자리만 남긴다. */
    public static String rounded(long tokens) {
        long unit = 1;
        while (tokens / unit >= 100) unit *= 10;
        return "%,d".formatted(Math.round((double) tokens / unit) * unit);
    }

    /** 화면에 보여 줄 한 줄. */
    public String text() {
        if (input == 0 && cached == 0 && output == 0) return Texts.get("tokens.unknown");
        String known = Texts.get(cached == 0 ? "tokens.known" : "tokens.cached", "%,d".formatted(input), "%,d".formatted(output), "%,d".formatted(cached));
        return unknown == 0 ? known : known + " " + Texts.get("tokens.partly");
    }
}
