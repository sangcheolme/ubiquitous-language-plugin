package io.github.ubiquitous.source.confluence;

import com.google.gson.JsonObject;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogBuilder;
import com.intellij.openapi.ui.LabeledComponent;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.ThrowableComputable;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.exchange.Sheet;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.ModalWork;
import io.github.ubiquitous.source.SignInDialog;
import io.github.ubiquitous.source.SignInDialog.Field;
import io.github.ubiquitous.source.SourceTable;
import io.github.ubiquitous.source.TableChange;
import io.github.ubiquitous.source.confluence.StorageTable.Cell;
import io.github.ubiquitous.source.confluence.StorageTable.Edit;
import io.github.ubiquitous.source.confluence.StorageTable.Row;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * One table on a Confluence Cloud page. The location is 'site/page id/table'. A table is found by the id Confluence
 * gave it; for an old table without one, the location holds its position among the glossary tables, such as n1.
 */
public final class ConfluenceSource implements GlossarySource {

    /** The token is sent here, so only Atlassian addresses are accepted. */
    private static final Pattern SITE = Pattern.compile("(?:https://)?([a-z0-9-]+\\.atlassian\\.net)(?:/.*)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAGE = Pattern.compile("/pages/(?:[a-z][\\w-]*/)?(\\d+)|[?&]pageId=(\\d+)");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9-]{8,}");

    private record PageTable(SourceTable source, StorageTable table, JsonObject page) implements Table {
        @Override
        public List<List<String>> rows() {
            return source.rows();
        }
    }

    /** The name shown in the list of tables. */
    private record Choice(String key, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    @Override
    public String id() {
        return "confluence";
    }

    @Override
    public String name() {
        return "Confluence";
    }

    @Override
    public boolean experimental() {
        return true;
    }

    @Override
    public boolean accepts(String location) {
        return location.matches("[a-z0-9-]+\\.atlassian\\.net/\\d+/[A-Za-z0-9-]+");
    }

    @Override
    public String url(String location) {
        String[] parts = location.split("/");
        return "https://" + parts[0] + "/wiki/pages/viewpage.action?pageId=" + parts[1];
    }

    @Override
    public boolean ready(String location) {
        return ConfluenceClient.getInstance().login(location.split("/")[0]) != null;
    }

    @Override
    public Map<String, String> logins() {
        Map<String, String> logins = new LinkedHashMap<>();
        for (ConfluenceClient.Login login : ConfluenceClient.getInstance().logins())
            logins.put(login.site(), login.site() + " (" + login.email() + ")");
        return logins;
    }

    @Override
    public boolean manyLogins() {
        return true;
    }

    @Override
    public void signIn(JComponent parent) throws IOException {
        signIn(null, parent, "");
    }

    @Override
    public void signOut(String login) {
        ConfluenceClient.getInstance().signOut(login);
    }

    /** Returns false when cancelled. Asks again when the token is wrong. */
    private boolean signIn(@Nullable Project project, @Nullable JComponent parent, String wanted) throws IOException {
        String site = wanted, email = "";
        while (true) {
            List<String> answer = SignInDialog.ask(project, parent, Texts.get("token.title", name()), Texts.get("confluence.token.hint"),
                    "https://id.atlassian.com/manage-profile/security/api-tokens",
                    List.of(new Field(Texts.get("confluence.site"), site, false),
                            new Field(Texts.get("confluence.email"), email, false), new Field(Texts.get("token.label"), "", true)));
            if (answer == null) return false;
            site = answer.get(0);
            email = answer.get(1);
            try {
                String host = site(site);
                if (!wanted.isEmpty() && !host.equals(wanted))
                    throw new AccessRequiredException(Texts.get("confluence.other.site", wanted, host));
                return ModalWork.run(project, parent, Texts.get("token.checking"), () -> {
                    ConfluenceClient.getInstance().signIn(host, answer.get(1), answer.get(2));
                    return null;
                });
            } catch (AccessRequiredException e) {
                Messages.showErrorDialog(project, e.getMessage(), name());
            }
        }
    }

    private static String site(String address) throws AccessRequiredException {
        Matcher matcher = SITE.matcher(address.strip());
        if (!matcher.matches()) throw new AccessRequiredException(Texts.get("confluence.bad.site"));
        return matcher.group(1).toLowerCase(Locale.ROOT);
    }

    @Override
    public @Nullable String connect(Project project, @Nullable String wanted) throws IOException {
        if (wanted != null) return signIn(project, null, wanted.split("/")[0]) ? wanted : null;
        String address = Messages.showInputDialog(project, Texts.get("confluence.address"), name(), null);
        if (address == null) return null;
        Matcher page = PAGE.matcher(address);
        if (!page.find()) throw new IOException(Texts.get("confluence.bad.address"));
        String site = site(address), id = page.group(1) != null ? page.group(1) : page.group(2);
        if (!wait(project, () -> ready(site)) && !signIn(project, null, site)) return null;
        List<Choice> choices;
        try {
            choices = wait(project, () -> choices(site, id));
        } catch (AccessRequiredException e) {
            // The token may have expired, or only another account may have access
            Messages.showErrorDialog(project, e.getMessage(), name());
            if (!signIn(project, null, site)) return null;
            choices = wait(project, () -> choices(site, id));
        }
        if (choices.isEmpty()) throw new IOException(Texts.get("confluence.no.table"));
        ComboBox<Choice> box = new ComboBox<>(choices.toArray(Choice[]::new));
        if (choices.size() > 1 && !new DialogBuilder(project).title(name()).centerPanel(
                LabeledComponent.create(box, Texts.get("confluence.choose.table"))).showAndGet()) return null;
        return site + "/" + id + "/" + box.getItem().key;
    }

    private <T> T wait(Project project, ThrowableComputable<T, IOException> work) throws IOException {
        return ProgressManager.getInstance().runProcessWithProgressSynchronously(work, Texts.get("source.reading", name()), true, project);
    }

    private static List<Choice> choices(String site, String id) throws IOException {
        List<Choice> choices = new ArrayList<>();
        for (StorageTable table : glossaries(storage(ConfluenceClient.getInstance().page(site, id)))) {
            int number = choices.size() + 1;
            List<List<String>> rows = SourceTable.of(texts(table)).rows();
            choices.add(new Choice(ID.matcher(table.id()).matches() ? table.id() : "n" + number, number + ". "
                    + rows.stream().skip(1).limit(4)
                    .map(row -> row.stream().filter(cell -> !cell.isBlank()).findFirst().orElse("")).collect(Collectors.joining(", "))));
        }
        return choices;
    }

    private static List<StorageTable> glossaries(String storage) throws IOException {
        return StorageTable.parse(storage).stream().filter(table -> new Sheet("", texts(table)).hasGlossary()).toList();
    }

    private static List<List<String>> texts(StorageTable table) {
        return table.rows().stream().map(row -> row.cells().stream().map(Cell::text).toList()).toList();
    }

    private static String storage(JsonObject page) {
        return page.getAsJsonObject("body").getAsJsonObject("storage").get("value").getAsString();
    }

    @Override
    public Table read(String location) throws IOException {
        String[] parts = location.split("/");
        JsonObject page = ConfluenceClient.getInstance().page(parts[0], parts[1]);
        StorageTable table = find(glossaries(storage(page)), parts[2]);
        SourceTable source = SourceTable.of(texts(table));
        // Merged cells shift the ones after them, which would be read as other columns
        for (Row row : table.rows().subList(source.lines().getFirst(), table.rows().size())) {
            if (row.cells().stream().anyMatch(Cell::merged)) throw new IOException(Texts.get("confluence.merged"));
        }
        return new PageTable(source, table, page);
    }

    private static StorageTable find(List<StorageTable> tables, String key) throws IOException {
        for (StorageTable table : tables) if (table.id().equals(key)) return table;
        if (key.matches("n\\d{1,4}")) {
            int number = Integer.parseInt(key.substring(1));
            if (number >= 1 && number <= tables.size()) return tables.get(number - 1);
        }
        // Copying and pasting a table changes its id. With a single table there is no doubt
        if (tables.size() == 1) return tables.getFirst();
        throw new IOException(Texts.get("confluence.no.table"));
    }

    @Override
    public void write(String location, Table before, TableChange change) throws IOException {
        PageTable read = (PageTable) before;
        List<Row> rows = read.table.rows();
        SourceTable source = read.source;
        int header = source.lines().getFirst(), added = change.newColumns().size();
        List<Integer> columns = new ArrayList<>(source.columns());
        for (int i = 0; i < added; i++) columns.add(source.width() + i);

        // Row number → column number → new value
        Map<Integer, Map<Integer, String>> values = new TreeMap<>();
        for (int i = 0; i < added; i++) values.computeIfAbsent(header, key -> new TreeMap<>())
            .put(source.width() + i, change.newColumns().get(i));
        for (TableChange.Cell cell : change.cells()) {
            values.computeIfAbsent(source.lines().get(cell.row()), key -> new TreeMap<>()).put(columns.get(cell.column()), cell.value());
        }
        List<Edit> edits = new ArrayList<>();
        for (int line = header; line < rows.size(); line++) {
            Row row = rows.get(line);
            Map<Integer, String> cells = values.getOrDefault(line, Map.of());
            int size = row.cells().size(), width = size;
            for (int column : cells.keySet()) width = Math.max(width, column + 1);
            // When adding a column, give every row the same number of cells
            if (added > 0) width = Math.max(width, source.width() + added);
            StringBuilder missing = new StringBuilder();
            for (int column = size; column < width; column++) {
                missing.append(StorageTable.cell(line == header ? row.cells().getFirst().tag() : "td", cells.getOrDefault(column, "")));
            }
            if (!missing.isEmpty()) edits.add(new Edit(row.cellsEnd(), row.cellsEnd(), missing.toString()));
            cells.forEach((column, value) -> {
                if (column < size) edits.add(StorageTable.replace(row.cells().get(column), value));
            });
        }
        if (added > 0 && read.table.columnsEnd() >= 0) {
            edits.add(new Edit(read.table.columnsEnd(), read.table.columnsEnd(), "<col />".repeat(added)));
        }
        if (!change.newRows().isEmpty()) {
            StringBuilder text = new StringBuilder();
            // In a table whose first column is a header, make the first cell of a new row a header too
            List<Cell> sample = rows.size() - 1 == header ? List.of() : rows.getLast().cells();
            for (List<String> row : change.newRows()) {
                text.append("<tr>");
                for (int column = 0; column < source.width() + added; column++) {
                    int index = columns.indexOf(column);
                    text.append(StorageTable.cell(column < sample.size() ? sample.get(column).tag() : "td", index < 0
                            ? "" : row.get(index)));
                }
                text.append("</tr>");
            }
            edits.add(new Edit(rows.getLast().end(), rows.getLast().end(), text.toString()));
        }
        for (int row : change.deletedRows()) {
            Row deleted = rows.get(source.lines().get(row));
            edits.add(new Edit(deleted.start(), deleted.end(), ""));
        }
        ConfluenceClient.getInstance().save(location.split("/")[0], read.page, StorageTable.apply(storage(read.page), edits));
    }
}
