package io.github.ubiquitous.source.google;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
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
import java.util.List;
import java.util.Map;

/** One tab of a Google sheet. The location is 'spreadsheet id/tab id'. */
public final class GoogleSheetSource implements GlossarySource {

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
