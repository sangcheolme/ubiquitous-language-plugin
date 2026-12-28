package io.github.ubiquitous;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/** Imitates batchUpdate of Google Sheets. Handles only the requests this plugin sends. */
final class FakeSheet {

    private FakeSheet() {
    }

    static String apply(String values, String body) {
        List<List<String>> rows = new ArrayList<>();
        for (JsonElement row : JsonParser.parseString(values).getAsJsonArray()) {
            List<String> cells = new ArrayList<>();
            for (JsonElement cell : row.getAsJsonArray()) cells.add(cell.getAsString());
            rows.add(cells);
        }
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
                case "deleteDimension" -> rows.remove(request.getAsJsonObject("range").get("startIndex").getAsInt());
                case "appendDimension" -> { }
                default -> throw new IllegalArgumentException(name);
            }
        }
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
