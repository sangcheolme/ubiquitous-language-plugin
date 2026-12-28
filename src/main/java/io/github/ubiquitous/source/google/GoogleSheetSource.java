package io.github.ubiquitous.source.google;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogBuilder;
import com.intellij.openapi.ui.LabeledComponent;
import com.intellij.openapi.util.ThrowableComputable;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.source.ApiRequest;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.ModalWork;
import io.github.ubiquitous.source.SourceTable;
import io.github.ubiquitous.source.TableChange;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** One tab of a Google sheet. The location is 'spreadsheet id/tab id'. */
public final class GoogleSheetSource implements GlossarySource {

    private static final Logger LOG = Logger.getInstance(GoogleSheetSource.class);
    /** Google limits the total length of marks in a sheet. Edits of more rows are sent by row number. */
    private static final int MAX_MARKED = 200;

    private record Tab(int id, String title, int columns) {
        @Override
        public String toString() {
            return title;
        }
    }

    private record SheetTable(SourceTable source, Tab tab) implements Table {
        @Override
        public List<List<String>> rows() {
            return source.rows();
        }
    }

    @Override
    public String id() {
        return "google-sheet";
    }

    @Override
    public String name() {
        return Texts.get("sheet.title");
    }

    @Override
    public boolean experimental() {
        return true;
    }

    @Override
    public boolean accepts(String location) {
        return location.matches("[A-Za-z0-9_-]+/\\d{1,10}")
                && Long.parseLong(location.substring(location.lastIndexOf('/') + 1)) <= Integer.MAX_VALUE;
    }

    @Override
    public String url(String location) {
        return "https://docs.google.com/spreadsheets/d/" + spreadsheet(location) + "/edit#gid=" + tabId(location);
    }

    @Override
    public boolean ready(String location) {
        return GoogleClient.getInstance().signedIn();
    }

    @Override
    public Map<String, String> logins() {
        return GoogleClient.getInstance().signedIn() ? Map.of("", Texts.get("settings.signed.in")) : Map.of();
    }

    @Override
    public void signIn(JComponent parent) throws IOException {
        ModalWork.run(null, parent, Texts.get("settings.sign.in.waiting"), () -> {
            GoogleClient.getInstance().signIn(ProgressManager.getInstance().getProgressIndicator());
            return null;
        });
    }

    @Override
    public void signOut(String login) {
        GoogleClient.getInstance().signOut();
    }

    @Override
    public @Nullable String connect(Project project, @Nullable String wanted) throws IOException {
        String id = wait(project, Texts.get("sheet.waiting"), () -> GoogleClient.getInstance()
                .pick(wanted == null ? null : spreadsheet(wanted), ProgressManager.getInstance().getProgressIndicator()));
        if (wanted != null) {
            if (!id.equals(spreadsheet(wanted))) throw new IOException(Texts.get("sheet.other"));
            return wanted;
        }
        List<Tab> tabs = wait(project, Texts.get("source.reading", name()), () -> tabs(id));
        if (tabs.isEmpty()) throw new IOException(Texts.get("sheet.no.tab"));
        ComboBox<Tab> box = new ComboBox<>(tabs.toArray(Tab[]::new));
        if (tabs.size() > 1 && !new DialogBuilder(project).title(name()).centerPanel(
                LabeledComponent.create(box, Texts.get("sheet.choose.tab"))).showAndGet()) return null;
        return id + "/" + box.getItem().id;
    }

    private static <T> T wait(Project project, String message, ThrowableComputable<T, IOException> work) throws IOException {
        return ProgressManager.getInstance().runProcessWithProgressSynchronously(work, message, true, project);
    }

    @Override
    public Table read(String location) throws IOException {
        String id = ApiRequest.encode(spreadsheet(location));
        // Tab names can change, so find it by id
        Tab tab = tabs(spreadsheet(location)).stream().filter(other -> other.id == tabId(location)).findFirst()
                .orElseThrow(() -> new IOException(Texts.get("sheet.no.tab")));
        JsonObject answer = GoogleClient.getInstance().get(id + "/values/" + ApiRequest.encode("'" + tab.title.replace("'", "''") + "'"));
        List<List<String>> all = new ArrayList<>();
        for (JsonElement row : array(answer, "values")) {
            List<String> cells = new ArrayList<>();
            for (JsonElement cell : row.getAsJsonArray()) cells.add(cell.isJsonNull() ? "" : cell.getAsString());
            all.add(cells);
        }
        return new SheetTable(SourceTable.of(all), tab);
    }

    @Override
    public void write(String location, Table before, TableChange change) throws IOException {
        SourceTable table = ((SheetTable) before).source;
        long edited = change.cells().stream().map(TableChange.Cell::row).distinct().count();
        if (edited > 0 && edited <= MAX_MARKED && change.newColumns().isEmpty() && change.newRows().isEmpty()) {
            editMarked(location, (SheetTable) before, change.cells());
            return;
        }
        // Everything else is sent as one request, so that it is saved completely or not at all
        int tab = ((SheetTable) before).tab.id;
        JsonArray requests = new JsonArray();
        // Add after the last column with content so that notes to the right of the table are not overwritten
        List<Integer> columns = new ArrayList<>(table.columns());
        for (int i = 0; i < change.newColumns().size(); i++) columns.add(table.width() + i);
        int shortage = table.width() + change.newColumns().size() - ((SheetTable) before).tab.columns;
        if (!change.newColumns().isEmpty() && shortage > 0) {
            requests.add(request("appendDimension", object("sheetId", tab, "dimension", "COLUMNS", "length", shortage)));
        }
        for (int i = 0; i < change.newColumns().size(); i++) {
            requests.add(update(tab, table.lines().getFirst(), table.width() + i, change.newColumns().get(i)));
        }
        for (TableChange.Cell cell : change.cells()) {
            requests.add(update(tab, table.lines().get(cell.row()), columns.get(cell.column()), cell.value()));
        }
        if (!change.newRows().isEmpty()) {
            JsonArray rows = new JsonArray();
            for (List<String> row : change.newRows()) {
                JsonArray values = new JsonArray();
                for (int column = 0; column <= columns.getLast(); column++) {
                    int index = columns.indexOf(column);
                    values.add(cell(index < 0 ? "" : row.get(index)));
                }
                rows.add(object("values", values));
            }
            requests.add(request("appendCells", object("sheetId", tab, "rows", rows, "fields", "userEnteredValue")));
        }
        // Deleting from the top would change the numbers of the rows below
        for (int row : change.deletedRows().stream().sorted(Comparator.reverseOrder()).toList()) {
            int line = table.lines().get(row);
            requests.add(request("deleteDimension", object("range", object("sheetId", tab, "dimension", "ROWS",
                    "startIndex", line, "endIndex", line + 1))));
        }
        GoogleClient.getInstance().post(ApiRequest.encode(spreadsheet(location)) + ":batchUpdate", object("requests", requests));
    }

    /**
     * Google Sheets saves by row number, so a row that someone inserts or moves in the meantime would make the edit land
     * on another term. Marks the rows first, checks that the marked rows are the ones to edit, and saves to the marks,
     * which follow their rows.
     */
    private static void editMarked(String location, SheetTable before, List<TableChange.Cell> cells) throws IOException {
        SourceTable table = before.source;
        String id = ApiRequest.encode(spreadsheet(location)), key = "ubiquitous-language-" + UUID.randomUUID().toString().substring(0, 8);
        Map<Integer, List<TableChange.Cell>> rows = new LinkedHashMap<>();
        for (TableChange.Cell cell : cells) rows.computeIfAbsent(cell.row(), row -> new ArrayList<>()).add(cell);
        JsonArray marks = new JsonArray(), filters = new JsonArray(), data = new JsonArray();
        rows.forEach((row, edits) -> {
            int line = table.lines().get(row);
            JsonObject range = object("sheetId", before.tab.id, "dimension", "ROWS", "startIndex", line, "endIndex", line + 1);
            marks.add(request("createDeveloperMetadata", object("developerMetadata", object("metadataKey", key,
                    "metadataValue", String.valueOf(row), "visibility", "PROJECT", "location", object("dimensionRange", range)))));
            JsonObject filter = mark(key, row);
            filters.add(filter);
            // A null keeps the cell as it is, and an empty string clears it
            JsonArray values = new JsonArray(), lines = new JsonArray();
            for (TableChange.Cell edit : edits) {
                int column = table.columns().get(edit.column());
                while (values.size() <= column) values.add(JsonNull.INSTANCE);
                values.set(column, new JsonPrimitive(edit.value()));
            }
            lines.add(values);
            data.add(object("dataFilter", filter, "majorDimension", "ROWS", "values", lines));
        });
        GoogleClient client = GoogleClient.getInstance();
        client.post(id + ":batchUpdate", object("requests", marks));
        try {
            checkMarked(client.post(id + "/values:batchGetByDataFilter", object("dataFilters", filters, "majorDimension", "ROWS")),
                    table, rows.keySet());
            // RAW keeps text starting with = from becoming a formula
            client.post(id + "/values:batchUpdateByDataFilter", object("valueInputOption", "RAW", "data", data));
        } finally {
            JsonArray requests = new JsonArray();
            requests.add(request("deleteDeveloperMetadata", object("dataFilter",
                    object("developerMetadataLookup", object("metadataKey", key)))));
            try {
                client.post(id + ":batchUpdate", object("requests", requests));
            } catch (IOException e) {
                // A mark that stays is invisible and never used again, so the save still counts
                LOG.info("Could not remove the row marks", e);
            }
        }
    }

    private static JsonObject mark(String key, int row) {
        return object("developerMetadataLookup", object("metadataKey", key, "metadataValue", String.valueOf(row)));
    }

    /** Throws when a marked row does not hold the values that were read before. */
    private static void checkMarked(JsonObject answer, SourceTable table, Set<Integer> rows) throws IOException {
        Set<Integer> same = new HashSet<>();
        for (JsonElement element : array(answer, "valueRanges")) {
            JsonObject match = element.getAsJsonObject();
            JsonArray values = array(match.getAsJsonObject("valueRange"), "values");
            List<String> cells = new ArrayList<>();
            if (!values.isEmpty()) values.get(0).getAsJsonArray().forEach(cell -> cells.add(cell.isJsonNull() ? "" : cell.getAsString()));
            List<String> found = table.columns().stream().map(column -> column < cells.size() ? cells.get(column) : "").toList();
            for (JsonElement filter : array(match, "dataFilters")) {
                // Compare only the number, because Google may add other fields to the filter
                int row = Integer.parseInt(filter.getAsJsonObject().getAsJsonObject("developerMetadataLookup")
                        .get("metadataValue").getAsString());
                if (rows.contains(row) && found.equals(table.rows().get(row))) same.add(row);
            }
        }
        if (!same.equals(rows)) throw new IOException(Texts.get("sheet.moved"));
    }

    private static JsonObject update(int tab, int row, int column, String value) {
        JsonArray values = new JsonArray(), rows = new JsonArray();
        values.add(cell(value));
        rows.add(object("values", values));
        return request("updateCells", object("start", object("sheetId", tab, "rowIndex", row, "columnIndex", column),
                "rows", rows, "fields", "userEnteredValue"));
    }

    /** Written as a string, so text starting with = does not become a formula. An empty value clears the cell. */
    private static JsonObject cell(String value) {
        return value.isEmpty() ? new JsonObject() : object("userEnteredValue", object("stringValue", value));
    }

    private static JsonObject request(String name, JsonObject body) {
        return object(name, body);
    }

    private static JsonObject object(Object... pairs) {
        JsonObject object = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) {
            String name = (String) pairs[i];
            switch (pairs[i + 1]) {
                case JsonElement element -> object.add(name, element);
                case Number number -> object.addProperty(name, number);
                default -> object.addProperty(name, (String) pairs[i + 1]);
            }
        }
        return object;
    }

    private static List<Tab> tabs(String spreadsheetId) throws IOException {
        JsonObject answer = GoogleClient.getInstance().get(ApiRequest.encode(spreadsheetId)
                + "?fields=" + ApiRequest.encode("sheets.properties(sheetId,title,sheetType,gridProperties.columnCount)"));
        List<Tab> tabs = new ArrayList<>();
        for (JsonElement sheet : array(answer, "sheets")) {
            JsonObject properties = sheet.getAsJsonObject().getAsJsonObject("properties");
            // A tab with only a chart has no cells to read
            if (!properties.has("gridProperties")) continue;
            tabs.add(new Tab(properties.has("sheetId") ? properties.get("sheetId").getAsInt() : 0, properties.get("title").getAsString(),
                    properties.getAsJsonObject("gridProperties").get("columnCount").getAsInt()));
        }
        return tabs;
    }

    private static JsonArray array(JsonObject object, String name) {
        return object.has(name) ? object.getAsJsonArray(name) : new JsonArray();
    }

    private static String spreadsheet(String location) {
        return location.substring(0, location.lastIndexOf('/'));
    }

    private static int tabId(String location) {
        return Integer.parseInt(location.substring(location.lastIndexOf('/') + 1));
    }
}
