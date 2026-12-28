package io.github.ubiquitous.source.notion;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/** One column of a Notion database, and the rules for converting its values to text. */
record NotionProperty(String name, String kind) {

    /**
     * Kinds that can be shown as text. Formulas and edit times change when other cells are edited, and relations hold
     * only ids, so they are not read.
     */
    private static final Set<String> READABLE = Set.of("title", "rich_text", "select", "multi_select", "status", "url", "email",
            "phone_number", "number", "checkbox", "date", "people", "unique_id");
    /** The number of characters allowed in one piece of text. */
    private static final int CHUNK = 2000;

    boolean readable() {
        return READABLE.contains(kind);
    }

    /** {@code value} is the property value in a row. */
    static String text(@Nullable JsonObject value) {
        if (value == null) return "";
        String kind = value.get("type").getAsString();
        JsonElement content = value.get(kind);
        if (content == null || content.isJsonNull()) return "";
        return switch (kind) {
            case "title", "rich_text" -> join(content, "plain_text", "");
            case "multi_select", "people" -> join(content, "name", ", ");
            case "select", "status" -> string(content.getAsJsonObject(), "name");
            case "date" -> string(content.getAsJsonObject(), "start");
            case "unique_id" -> (string(content.getAsJsonObject(), "prefix") + "-" + string(content.getAsJsonObject(), "number"))
                    .replaceFirst("^-", "");
            default -> content.getAsString();
        };
    }

    private static String join(JsonElement array, String key, String separator) {
        return StreamSupport.stream(array.getAsJsonArray().spliterator(), false)
                .map(item -> string(item.getAsJsonObject(), key)).filter(text -> !text.isEmpty()).collect(Collectors.joining(separator));
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    /** The value to save to Notion, or null for a kind that cannot be edited as text. */
    @Nullable JsonObject value(String text) {
        JsonElement content = switch (kind) {
            case "title", "rich_text" -> {
                JsonArray parts = new JsonArray();
                for (int start = 0; start < text.length(); ) {
                    int end = Math.min(text.length(), start + CHUNK);
                    // Do not cut an emoji made of two chars in the middle
                    if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
                    parts.add(part(text.substring(start, end)));
                    start = end;
                }
                yield parts;
            }
            case "multi_select" -> {
                JsonArray options = new JsonArray();
                for (String name : List.of(text.split(","))) if (!name.isBlank()) options.add(option(name.strip()));
                yield options;
            }
            case "select", "status" -> text.isEmpty() ? JsonNull.INSTANCE : option(text);
            case "url", "email", "phone_number" -> text.isEmpty() ? JsonNull.INSTANCE : new JsonPrimitive(text);
            default -> null;
        };
        return content == null ? null : wrap(kind, content);
    }

    /** A value that restores what was read, including formatting and links. */
    static JsonObject restore(JsonObject value) {
        String kind = value.get("type").getAsString();
        JsonElement content = value.get(kind);
        if (kind.equals("title") || kind.equals("rich_text")) {
            JsonArray parts = new JsonArray();
            for (JsonElement element : content.getAsJsonArray()) {
                JsonObject read = element.getAsJsonObject(), part = part(string(read, "plain_text"));
                if (read.has("text") && read.get("text").isJsonObject()) part.add("text", read.get("text"));
                if (read.has("annotations")) part.add("annotations", read.get("annotations"));
                parts.add(part);
            }
            return wrap(kind, parts);
        }
        if (kind.equals("multi_select")) {
            JsonArray options = new JsonArray();
            for (JsonElement option : content.getAsJsonArray()) options.add(option(string(option.getAsJsonObject(), "name")));
            return wrap(kind, options);
        }
        return wrap(kind, content.isJsonObject() ? option(string(content.getAsJsonObject(), "name")) : content);
    }

    private static JsonObject part(String text) {
        JsonObject content = new JsonObject(), part = new JsonObject();
        content.addProperty("content", text);
        part.addProperty("type", "text");
        part.add("text", content);
        return part;
    }

    private static JsonObject option(String name) {
        JsonObject option = new JsonObject();
        option.addProperty("name", name);
        return option;
    }

    static JsonObject wrap(String key, JsonElement value) {
        JsonObject object = new JsonObject();
        object.add(key, value);
        return object;
    }
}
