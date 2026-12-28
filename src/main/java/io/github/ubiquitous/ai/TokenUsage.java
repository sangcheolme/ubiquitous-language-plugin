package io.github.ubiquitous.ai;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.ubiquitous.Texts;

/**
 * Token counts reported by the CLI. {@code input} is newly read input and {@code cached} is input read from the cache.
 * {@code unknown} counts the requests whose tokens are not known because they were cancelled or the CLI did not report
 * them.
 */
public record TokenUsage(long input, long cached, long output, int unknown) {

    public static final TokenUsage NONE = new TokenUsage(0, 0, 0, 0);
    public static final TokenUsage UNKNOWN = new TokenUsage(0, 0, 0, 1);

    /**
     * Measured with Claude: 2.5 characters of code or English make one token, and one Korean character is about 1.4
     * tokens.
     */
    private static final double ASCII_PER_TOKEN = 2.5, TOKENS_PER_OTHER = 1.4;

    public TokenUsage plus(TokenUsage other) {
        return new TokenUsage(input + other.input, cached + other.cached, output + other.output, unknown + other.unknown);
    }

    TokenUsage minus(TokenUsage other) {
        return new TokenUsage(input - other.input, cached - other.cached, output - other.output, unknown - other.unknown);
    }

    /** A result event of Claude Code. Uses {@code modelUsage}, which includes helper models, when present. */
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

    /** A turn.completed event of Codex. Its input_tokens include those read from the cache. */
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

    /** A token estimate made before sending. */
    public static long estimate(String text) {
        long ascii = text.chars().filter(c -> c < 128).count();
        return Math.round(ascii / ASCII_PER_TOKEN + (text.length() - ascii) * TOKENS_PER_OTHER);
    }

    /** Keeps only the first two digits so that an estimate does not look exact. */
    public static String rounded(long tokens) {
        long unit = 1;
        while (tokens / unit >= 100) unit *= 10;
        return "%,d".formatted(Math.round((double) tokens / unit) * unit);
    }

    /** One line to show to the user. */
    public String text() {
        if (input == 0 && cached == 0 && output == 0) return Texts.get("tokens.unknown");
        String known = Texts.get(cached == 0 ? "tokens.known" : "tokens.cached", "%,d".formatted(input), "%,d".formatted(output),
                "%,d".formatted(cached));
        return unknown == 0 ? known : known + " " + Texts.get("tokens.partly");
    }
}
