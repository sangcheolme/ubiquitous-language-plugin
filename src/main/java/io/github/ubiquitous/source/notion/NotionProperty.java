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

/** 노션 데이터베이스의 열 하나와, 그 열의 값을 글자로 바꾸는 규칙. */
record NotionProperty(String name, String kind) {

    /** 글자로 보여 줄 수 있는 종류. 다른 칸을 고치면 바뀌는 수식과 수정 시각, 번호만 들어 있는 관계형은 가져오지 않는다. */
    private static final Set<String> READABLE = Set.of("title", "rich_text", "select", "multi_select", "status", "url", "email",
            "phone_number", "number", "checkbox", "date", "people", "unique_id");
    /** 글 한 조각에 적을 수 있는 글자 수. */
    private static final int CHUNK = 2000;

    boolean readable() {
        return READABLE.contains(kind);
    }

    /** value는 행에 들어 있는 속성 값이다. */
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
            case "unique_id" -> (string(content.getAsJsonObject(), "prefix") + "-" + string(content.getAsJsonObject(), "number")).replaceFirst("^-", "");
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

    /** 노션에 저장할 값. 글자로 고칠 수 없는 종류이면 null이다. */
    @Nullable JsonObject value(String text) {
        JsonElement content = switch (kind) {
            case "title", "rich_text" -> {
                JsonArray parts = new JsonArray();
                for (int start = 0; start < text.length(); ) {
                    int end = Math.min(text.length(), start + CHUNK);
                    // 두 글자로 이루어진 이모지를 가운데서 자르지 않는다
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

    /** 읽은 값을 그대로 되돌리는 값. 글자의 꾸밈과 링크도 남긴다. */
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
