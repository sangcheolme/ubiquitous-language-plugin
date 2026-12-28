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
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/** One tab of a Google sheet. The location is 'spreadsheet id/tab id'. */
public final class GoogleSheetSource implements GlossarySource {

    private static final Logger LOG = Logger.getInstance(GoogleSheetSource.class);
    /** Google limits the total length of marks in a sheet. Changes to more rows are sent by row number. */
    private static final int MAX_MARKED = 500;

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
        if (change.newColumns().isEmpty() && change.newRows().isEmpty()) {
            Set<Integer> edited = change.cells().stream().map(TableChange.Cell::row).collect(Collectors.toCollection(TreeSet::new));
            Set<Integer> deleted = new TreeSet<>(change.deletedRows());
            if (deleted.isEmpty() && !edited.isEmpty() && edited.size() <= MAX_MARKED) {
                editMarked(new Marks(location, (SheetTable) before, edited), change.cells());
                return;
            }
            if (edited.isEmpty() && !deleted.isEmpty() && deleted.size() <= MAX_MARKED) {
                deleteMarked(new Marks(location, (SheetTable) before, deleted));
                return;
            }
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
     * Invisible marks on rows of a sheet. Google Sheets saves by row number, so a row that someone inserts or moves in the
     * meantime would make a change land on another term. Marks follow their rows and disappear with them.
     */
    private static final class Marks {

        private final String id, key = "ubiquitous-language-" + UUID.randomUUID().toString().substring(0, 8);
        private final SheetTable before;
        private final Set<Integer> rows;
        /** The mark of table row r has the id {@code firstId + r}. */
        private final int firstId;

        Marks(String location, SheetTable before, Set<Integer> rows) {
            id = ApiRequest.encode(spreadsheet(location));
            this.before = before;
            this.rows = rows;
            firstId = ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE - before.source.rows().size());
        }

        JsonObject range(int row) {
            int line = before.source.lines().get(row);
            return object("sheetId", before.tab.id, "dimension", "ROWS", "startIndex", line, "endIndex", line + 1);
        }

        JsonObject create(int row, JsonObject location) {
            return request("createDeveloperMetadata", object("developerMetadata", object("metadataId", firstId + row,
                    "metadataKey", key, "metadataValue", String.valueOf(row), "visibility", "PROJECT", "location", location)));
        }

        JsonObject filter(int row) {
            return object("developerMetadataLookup", object("metadataKey", key, "metadataValue", String.valueOf(row)));
        }

        JsonObject post(String method, Object... body) throws IOException {
            return GoogleClient.getInstance().post(id + method, object(body));
        }

        /** Marks the rows, checks that they still hold the values that were read, and runs {@code change}. */
        void use(Change change) throws IOException {
            JsonArray requests = new JsonArray();
            for (int row : rows) requests.add(create(row, object("dimensionRange", range(row))));
            post(":batchUpdate", "requests", requests);
            try {
                if (!unchanged().equals(rows)) throw new IOException(Texts.get("sheet.moved"));
                change.run();
            } finally {
                JsonArray cleanup = new JsonArray();
                cleanup.add(request("deleteDeveloperMetadata", object("dataFilter",
                        object("developerMetadataLookup", object("metadataKey", key)))));
                try {
                    post(":batchUpdate", "requests", cleanup);
                } catch (IOException e) {
                    // A mark that stays is invisible and never used again, so the result of the save still counts
                    LOG.info("Could not remove the row marks", e);
                }
            }
        }

        /** The marked rows that hold the values that were read before. */
        private Set<Integer> unchanged() throws IOException {
            SourceTable table = before.source;
            Set<Integer> same = new HashSet<>();
            for (Map.Entry<Integer, JsonObject> entry : read().entrySet()) {
                JsonArray values = array(entry.getValue(), "values");
                List<String> cells = new ArrayList<>();
                if (!values.isEmpty()) {
                    for (JsonElement cell : values.get(0).getAsJsonArray()) cells.add(cell.isJsonNull() ? "" : cell.getAsString());
                }
                List<String> found = table.columns().stream().map(column -> column < cells.size() ? cells.get(column) : "").toList();
                if (found.equals(table.rows().get(entry.getKey()))) same.add(entry.getKey());
            }
            return same;
        }

        /** Whether a marked row is no longer where it was read. */
        boolean moved() throws IOException {
            for (Map.Entry<Integer, JsonObject> entry : read().entrySet()) {
                // The range looks like 'Tab 1'!A5:D5
                String range = entry.getValue().get("range").getAsString();
                String line = range.substring(range.lastIndexOf('!') + 1).replaceFirst(":.*", "").replaceAll("\\D", "");
                if (!line.equals(String.valueOf(before.source.lines().get(entry.getKey()) + 1))) return true;
            }
            return false;
        }

        /** The value ranges of the marked rows, by table row. */
        private Map<Integer, JsonObject> read() throws IOException {
            JsonArray filters = new JsonArray();
            for (int row : rows) filters.add(filter(row));
            Map<Integer, JsonObject> found = new LinkedHashMap<>();
            for (JsonElement element : array(post("/values:batchGetByDataFilter", "dataFilters", filters, "majorDimension", "ROWS"),
                    "valueRanges")) {
                JsonObject match = element.getAsJsonObject();
                for (JsonElement filter : array(match, "dataFilters")) {
                    // Read only the number, because Google may add other fields to the filter
                    int row = Integer.parseInt(filter.getAsJsonObject().getAsJsonObject("developerMetadataLookup")
                            .get("metadataValue").getAsString());
                    if (rows.contains(row)) found.put(row, match.getAsJsonObject("valueRange"));
                }
            }
            return found;
        }
    }

    private interface Change {
        void run() throws IOException;
    }

    private static void editMarked(Marks marks, List<TableChange.Cell> cells) throws IOException {
        Map<Integer, List<TableChange.Cell>> rows = new LinkedHashMap<>();
        for (TableChange.Cell cell : cells) rows.computeIfAbsent(cell.row(), row -> new ArrayList<>()).add(cell);
        JsonArray data = new JsonArray();
        rows.forEach((row, edits) -> {
            // A null keeps the cell as it is, and an empty string clears it
            JsonArray values = new JsonArray(), lines = new JsonArray();
            for (TableChange.Cell edit : edits) {
                int column = marks.before.source.columns().get(edit.column());
                while (values.size() <= column) values.add(JsonNull.INSTANCE);
                values.set(column, new JsonPrimitive(edit.value()));
            }
            lines.add(values);
            data.add(object("dataFilter", marks.filter(row), "majorDimension", "ROWS", "values", lines));
        });
        // RAW keeps text starting with = from becoming a formula
        marks.use(() -> marks.post("/values:batchUpdateByDataFilter", "valueInputOption", "RAW", "data", data));
    }

    /**
     * Rows can only be deleted by number. Therefore the same request creates every mark again with the same id. Deleting
     * the right rows removes their marks, so the ids are free. If another row was deleted, an id is still in use, and
     * Google rejects the whole request, including the deletion.
     */
    private static void deleteMarked(Marks marks) throws IOException {
        JsonArray requests = new JsonArray();
        // Deleting from the top would change the numbers of the rows below
        for (int row : marks.rows.stream().sorted(Comparator.reverseOrder()).toList()) {
            requests.add(request("deleteDimension", object("range", marks.range(row))));
        }
        for (int row : marks.rows) requests.add(marks.create(row, object("spreadsheet", true)));
        marks.use(() -> {
            try {
                marks.post(":batchUpdate", "requests", requests);
            } catch (IOException e) {
                boolean moved = false;
                try {
                    moved = marks.moved();
                } catch (IOException again) {
                    e.addSuppressed(again);
                }
                if (moved) throw new IOException(Texts.get("sheet.moved"), e);
                throw e;
            }
        });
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
                case Boolean flag -> object.addProperty(name, flag);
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
