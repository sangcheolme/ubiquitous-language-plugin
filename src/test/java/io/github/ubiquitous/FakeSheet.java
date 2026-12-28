package io.github.ubiquitous;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Imitates batchUpdate of Google Sheets. {@code marks} holds the marked rows by the value and by the id of the mark. Handles only the requests this plugin sends. */
final class FakeSheet {

    private FakeSheet() {
    }

    static String apply(String values, String body, Map<String, Integer> marks) {
        List<List<String>> rows = rows(values);
        for (JsonElement element : JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("requests")) {
            String name = element.getAsJsonObject().keySet().iterator().next();
            JsonObject request = element.getAsJsonObject().getAsJsonObject(name);
            switch (name) {
                case "updateCells" -> {
                    JsonObject start = request.getAsJsonObject("start");
                    List<String> row = rows.get(start.get("rowIndex").getAsInt());
                    int column = start.get("columnIndex").getAsInt();
                    while (row.size() <= column) row.add("");
                    row.set(column, value(request.getAsJsonArray("rows").get(0).getAsJsonObject().getAsJsonArray("values").get(0)));
                }
                case "appendCells" -> {
                    for (JsonElement row : request.getAsJsonArray("rows")) {
                        List<String> cells = new ArrayList<>();
                        for (JsonElement cell : row.getAsJsonObject().getAsJsonArray("values")) cells.add(value(cell));
                        rows.add(cells);
                    }
                }
                case "deleteDimension" -> {
                    int line = request.getAsJsonObject("range").get("startIndex").getAsInt();
                    rows.remove(line);
                    // Marks disappear with their row
                    marks.values().removeIf(marked -> marked == line);
                    marks.replaceAll((mark, marked) -> marked > line ? marked - 1 : marked);
                }
                case "appendDimension" -> { }
                case "createDeveloperMetadata" -> {
                    JsonObject mark = request.getAsJsonObject("developerMetadata"), location = mark.getAsJsonObject("location");
                    int line = location.has("spreadsheet") ? -1
                            : location.getAsJsonObject("dimensionRange").get("startIndex").getAsInt();
                    if (marks.putIfAbsent("id " + mark.get("metadataId"), line) != null) throw new IllegalStateException("id in use");
                    marks.put(mark.get("metadataValue").getAsString(), line);
                }
                case "deleteDeveloperMetadata" -> marks.clear();
                default -> throw new IllegalArgumentException(name);
            }
        }
        return text(rows);
    }

    /** Imitates values:batchUpdateByDataFilter. A null keeps the cell. */
    static String applyMarked(String values, String body, Map<String, Integer> marks) {
        List<List<String>> rows = rows(values);
        for (JsonElement element : JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("data")) {
            List<String> row = rows.get(marks.get(value(element.getAsJsonObject().getAsJsonObject("dataFilter"))));
            JsonArray cells = element.getAsJsonObject().getAsJsonArray("values").get(0).getAsJsonArray();
            for (int i = 0; i < cells.size(); i++) {
                while (row.size() <= i) row.add("");
                if (!cells.get(i).isJsonNull()) row.set(i, cells.get(i).getAsString());
            }
        }
        return text(rows);
    }

    /** Imitates values:batchGetByDataFilter. */
    static String marked(String values, String body, Map<String, Integer> marks) {
        JsonArray sheet = JsonParser.parseString(values).getAsJsonArray(), ranges = new JsonArray();
        for (JsonElement filter : JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("dataFilters")) {
            JsonObject range = new JsonObject(), match = new JsonObject();
            JsonArray rows = new JsonArray(), filters = new JsonArray();
            rows.add(sheet.get(marks.get(value(filter.getAsJsonObject()))));
            range.addProperty("range", "'팀''s 용어'!A" + (marks.get(value(filter.getAsJsonObject())) + 1) + ":D9");
            range.add("values", rows);
            filters.add(filter);
            match.add("valueRange", range);
            match.add("dataFilters", filters);
            ranges.add(match);
        }
        JsonObject answer = new JsonObject();
        answer.add("valueRanges", ranges);
        return answer.toString();
    }

    private static String value(JsonObject filter) {
        return filter.getAsJsonObject("developerMetadataLookup").get("metadataValue").getAsString();
    }

    private static List<List<String>> rows(String values) {
        List<List<String>> rows = new ArrayList<>();
        for (JsonElement row : JsonParser.parseString(values).getAsJsonArray()) {
            List<String> cells = new ArrayList<>();
            for (JsonElement cell : row.getAsJsonArray()) cells.add(cell.getAsString());
            rows.add(cells);
        }
        return rows;
    }

    private static String text(List<List<String>> rows) {
        // Like Google, leaves out blank cells at the end of a row and blank rows at the end
        JsonArray result = new JsonArray();
        for (List<String> row : rows) {
            while (!row.isEmpty() && row.getLast().isEmpty()) row.removeLast();
            JsonArray cells = new JsonArray();
            row.forEach(cells::add);
            result.add(cells);
        }
        while (!result.isEmpty() && result.get(result.size() - 1).getAsJsonArray().isEmpty()) result.remove(result.size() - 1);
        return new com.google.gson.GsonBuilder().disableHtmlEscaping().create().toJson(result);
    }

    private static String value(JsonElement cell) {
        JsonObject entered = cell.getAsJsonObject().getAsJsonObject("userEnteredValue");
        return entered == null ? "" : entered.get("stringValue").getAsString();
    }
}
