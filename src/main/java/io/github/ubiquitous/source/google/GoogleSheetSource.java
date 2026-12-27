package io.github.ubiquitous.source.google;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogBuilder;
import com.intellij.openapi.ui.LabeledComponent;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.ThrowableComputable;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.exchange.Sheet;
import io.github.ubiquitous.settings.AiConfigurable;
import io.github.ubiquitous.source.ApiRequest;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.TableChange;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

/** 구글 시트의 탭 하나. 위치는 '스프레드시트 ID/탭 번호'다. */
public final class GoogleSheetSource implements GlossarySource {

    private record Tab(int id, String title, int columns) {
        @Override
        public String toString() {
            return title;
        }
    }

    /** lines와 columns는 rows의 행과 열이 시트의 몇 번째인지 적은 0부터의 번호다. width는 내용이 있는 열의 수다. */
    private record SheetTable(List<List<String>> rows, List<Integer> lines, List<Integer> columns, int width, Tab tab) implements Table {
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
    public String url(String location) {
        return "https://docs.google.com/spreadsheets/d/" + spreadsheet(location) + "/edit#gid=" + tabId(location);
    }

    @Override
    public boolean ready() {
        return GoogleClient.getInstance().signedIn();
    }

    @Override
    public void signIn(ProgressIndicator indicator) throws IOException {
        GoogleClient.getInstance().signIn(indicator);
    }

    @Override
    public void signOut() {
        GoogleClient.getInstance().signOut();
    }

    @Override
    public @Nullable String connect(Project project, @Nullable String wanted) throws IOException {
        if (!GoogleClient.getInstance().configured()) {
            if (Messages.showOkCancelDialog(project, Texts.get("sheet.setup"), name(), Texts.get("settings.open"),
                    Texts.get("panel.cancel"), Messages.getInformationIcon()) == Messages.OK) {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, AiConfigurable.class);
            }
            return null;
        }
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
        // 탭 이름은 바뀔 수 있으므로 번호로 찾는다
        Tab tab = tabs(spreadsheet(location)).stream().filter(other -> other.id == tabId(location)).findFirst()
                .orElseThrow(() -> new IOException(Texts.get("sheet.no.tab")));
        JsonObject answer = GoogleClient.getInstance().get(id + "/values/" + ApiRequest.encode("'" + tab.title.replace("'", "''") + "'"));
        List<List<String>> all = new ArrayList<>();
        for (JsonElement row : array(answer, "values")) {
            List<String> cells = new ArrayList<>();
            for (JsonElement cell : row.getAsJsonArray()) cells.add(cell.isJsonNull() ? "" : cell.getAsString());
            all.add(cells);
        }
        Sheet sheet = new Sheet(tab.title, all);
        if (!sheet.hasGlossary()) throw new IOException(Texts.get("source.no.header"));
        List<String> header = all.get(sheet.header());
        List<Integer> columns = IntStream.range(0, header.size()).filter(i -> !header.get(i).isBlank()).boxed().toList();
        List<Integer> lines = IntStream.range(sheet.header(), all.size())
                .filter(i -> columns.stream().anyMatch(column -> column < all.get(i).size() && !all.get(i).get(column).isBlank())).boxed().toList();
        List<List<String>> rows = lines.stream().map(all::get).map(row -> columns.stream()
                .map(column -> column < row.size() ? row.get(column) : "").toList()).toList();
        return new SheetTable(rows, lines, columns, all.stream().mapToInt(List::size).max().orElse(0), tab);
    }

    @Override
    public void write(String location, Table before, TableChange change) throws IOException {
        SheetTable table = (SheetTable) before;
        int tab = table.tab.id;
        JsonArray requests = new JsonArray();
        // 표 오른쪽에 적어 둔 메모를 덮지 않도록 내용이 있는 마지막 열 다음에 더한다
        List<Integer> columns = new ArrayList<>(table.columns);
        for (int i = 0; i < change.newColumns().size(); i++) columns.add(table.width + i);
        int shortage = table.width + change.newColumns().size() - table.tab.columns;
        if (!change.newColumns().isEmpty() && shortage > 0) {
            requests.add(request("appendDimension", object("sheetId", tab, "dimension", "COLUMNS", "length", shortage)));
        }
        for (int i = 0; i < change.newColumns().size(); i++) {
            requests.add(update(tab, table.lines.getFirst(), table.width + i, change.newColumns().get(i)));
        }
        for (TableChange.Cell cell : change.cells()) {
            requests.add(update(tab, table.lines.get(cell.row()), columns.get(cell.column()), cell.value()));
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
        // 위에서부터 지우면 아래 행의 번호가 바뀐다
        for (int row : change.deletedRows().stream().sorted(Comparator.reverseOrder()).toList()) {
            int line = table.lines.get(row);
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

    /** 글자로 적으므로 =로 시작해도 수식이 되지 않는다. 값이 없으면 칸을 비운다. */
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
            // 차트만 있는 탭에는 읽을 칸이 없다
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
