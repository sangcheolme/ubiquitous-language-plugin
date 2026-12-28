package io.github.ubiquitous.source.notion;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogBuilder;
import com.intellij.openapi.ui.LabeledComponent;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.ThrowableComputable;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.ModalWork;
import io.github.ubiquitous.source.SignInDialog;
import io.github.ubiquitous.source.SignInDialog.Field;
import io.github.ubiquitous.source.SourceTable;
import io.github.ubiquitous.source.TableChange;
import io.github.ubiquitous.source.notion.NotionClient.Session;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.github.ubiquitous.source.notion.NotionProperty.wrap;

/**
 * One Notion database. The location is 'database id/data source id', because a database can have several data sources.
 */
public final class NotionSource implements GlossarySource {

    private static final Pattern ID =
            Pattern.compile("(?<![0-9a-f])[0-9a-f]{8}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{12}(?![0-9a-f])");
    private static final List<String> ROLES = List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, GlossaryMarkdown.DESCRIPTION,
            GlossaryMarkdown.TYPE, GlossaryMarkdown.ABBREVIATION);

    /** The first of {@code pages} stands for the header and is null. */
    private record NotionTable(SourceTable source, List<NotionProperty> properties, List<JsonObject> pages) implements Table {
        @Override
        public List<List<String>> rows() {
            return source.rows();
        }
    }

    private record Choice(String id, String name) {
        @Override
        public String toString() {
            return name;
        }
    }

    /** One request, and how to undo it if a later one fails. */
    record Step(Request send, Request undo) {
    }

    interface Request {
        void run() throws IOException;
    }

    @Override
    public String id() {
        return "notion";
    }

    @Override
    public String name() {
        return Texts.get("notion.title");
    }

    @Override
    public boolean accepts(String location) {
        return location.matches("[A-Za-z0-9-]+/[A-Za-z0-9-]+");
    }

    @Override
    public String url(String location) {
        return "https://www.notion.so/" + location.split("/")[0].replace("-", "");
    }

    @Override
    public boolean ready(String location) {
        return !NotionClient.getInstance().logins().isEmpty();
    }

    @Override
    public Map<String, String> logins() {
        Map<String, String> logins = new LinkedHashMap<>();
        for (NotionClient.Login login : NotionClient.getInstance().logins()) logins.put(login.id(), login.label());
        return logins;
    }

    @Override
    public boolean manyLogins() {
        return true;
    }

    @Override
    public void signIn(JComponent parent) throws IOException {
        signIn(null, parent, null);
    }

    @Override
    public void signOut(String login) {
        NotionClient.getInstance().signOut(login);
    }

    /** Returns false when cancelled. Asks again when the token is wrong. */
    private boolean signIn(@Nullable Project project, @Nullable JComponent parent, @Nullable String database) throws IOException {
        while (true) {
            List<String> answer = SignInDialog.ask(project, parent, Texts.get("token.title", name()), Texts.get("notion.token.hint"),
                    "https://www.notion.so/developers/tokens", List.of(new Field(Texts.get("token.label"), "", true)));
            if (answer == null) return false;
            try {
                return ModalWork.run(project, parent, Texts.get("token.checking"), () -> {
                    NotionClient.getInstance().signIn(answer.getFirst(), database);
                    return null;
                });
            } catch (AccessRequiredException e) {
                Messages.showErrorDialog(project, e.getMessage(), name());
            }
        }
    }

    @Override
    public @Nullable String connect(Project project, @Nullable String wanted) throws IOException {
        if (wanted != null) return signIn(project, null, database(wanted)) ? wanted : null;
        String address = Messages.showInputDialog(project, Texts.get("notion.address"), name(), null);
        if (address == null) return null;
        String id = databaseId(address);
        if (!wait(project, () -> ready(id)) && !signIn(project, null, id)) return null;
        List<Choice> choices;
        try {
            choices = wait(project, () -> choices(id));
        } catch (AccessRequiredException e) {
            // The token may have expired, or only another account may have access
            Messages.showErrorDialog(project, e.getMessage(), name());
            if (!signIn(project, null, id)) return null;
            choices = wait(project, () -> choices(id));
        }
        if (choices.isEmpty()) throw new IOException(Texts.get("notion.no.access"));
        ComboBox<Choice> box = new ComboBox<>(choices.toArray(Choice[]::new));
        if (choices.size() > 1 && !new DialogBuilder(project).title(name()).centerPanel(
                LabeledComponent.create(box, Texts.get("notion.choose"))).showAndGet()) return null;
        return id + "/" + box.getItem().id;
    }

    /**
     * The id of a view follows the question mark, so search before it. The title comes first, so the last match is the
     * id.
     */
    private static String databaseId(String address) throws IOException {
        Matcher matcher = ID.matcher(address.strip().split("[?#]")[0].toLowerCase(Locale.ROOT));
        String id = null;
        while (matcher.find()) id = matcher.group();
        if (id == null) throw new IOException(Texts.get("notion.bad.address"));
        return id;
    }

    private <T> T wait(Project project, ThrowableComputable<T, IOException> work) throws IOException {
        return ProgressManager.getInstance().runProcessWithProgressSynchronously(work, Texts.get("source.reading", name()), true, project);
    }

    private static List<Choice> choices(String id) throws IOException {
        List<Choice> choices = new ArrayList<>();
        for (JsonElement source : NotionClient.getInstance().open(id).get("databases/" + id).getAsJsonArray("data_sources")) {
            choices.add(new Choice(source.getAsJsonObject().get("id").getAsString(), source.getAsJsonObject().get("name").getAsString()));
        }
        return choices;
    }

    private static String database(String location) {
        return location.split("/")[0];
    }

    private static String dataSource(String location) {
        return location.split("/")[1];
    }

    @Override
    public Table read(String location) throws IOException {
        Session session = NotionClient.getInstance().open(database(location));
        List<NotionProperty> properties = properties(session, dataSource(location));
        List<JsonObject> pages = pages(session, dataSource(location));
        List<List<String>> all = new ArrayList<>(List.of(header(properties)));
        for (JsonObject page : pages) {
            JsonObject values = page.getAsJsonObject("properties");
            all.add(properties.stream().map(property -> NotionProperty.text(values.getAsJsonObject(property.name()))).toList());
        }
        pages.addFirst(new JsonObject());
        return new NotionTable(SourceTable.of(all), properties, pages);
    }

    /** Notion does not report the column order, so it is decided by role and name to be the same on every read. */
    private static List<NotionProperty> properties(Session session, String dataSource) throws IOException {
        List<NotionProperty> properties = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : session.get("data_sources/" + dataSource).getAsJsonObject("properties").entrySet()) {
            NotionProperty property = new NotionProperty(entry.getKey(), entry.getValue().getAsJsonObject().get("type").getAsString());
            if (property.readable()) properties.add(property);
        }
        properties.sort(Comparator.comparing(NotionProperty::name));
        List<String> roles = GlossaryMarkdown.columnNames(header(properties));
        Map<NotionProperty, Integer> order = new LinkedHashMap<>();
        for (int i = 0; i < roles.size(); i++) order.put(properties.get(i), ROLES.contains(roles.get(i))
                ? ROLES.indexOf(roles.get(i)) : ROLES.size());
        properties.sort(Comparator.comparing(order::get));
        return properties;
    }

    /**
     * Notion calls the first title column 'Name'. Without a separate term column, the title column is read as the term.
     */
    private static List<String> header(List<NotionProperty> properties) {
        List<String> names = properties.stream().map(NotionProperty::name).toList();
        int term = GlossaryMarkdown.columnNames(names).indexOf(GlossaryMarkdown.TERM);
        if (term >= 0 && !GlossaryMarkdown.isPlainTerm(names.get(term))) return names;
        return properties.stream().map(property -> property.name() + (property.kind().equals("title") ? " (term)" : "")).toList();
    }

    /**
     * Reads in order of creation. Creation times are only precise to the minute and can be equal, so the id breaks
     * ties.
     */
    private static List<JsonObject> pages(Session session, String dataSource) throws IOException {
        List<JsonObject> pages = new ArrayList<>();
        JsonObject query = new JsonObject(), sort = new JsonObject();
        sort.addProperty("timestamp", "created_time");
        sort.addProperty("direction", "ascending");
        JsonArray sorts = new JsonArray();
        sorts.add(sort);
        query.add("sorts", sorts);
        query.addProperty("page_size", 100);
        while (true) {
            JsonObject answer = session.post("data_sources/" + dataSource + "/query", query);
            for (JsonElement page : answer.getAsJsonArray("results")) pages.add(page.getAsJsonObject());
            JsonElement status = answer.get("request_status");
            // With a partly read table, the remaining terms would look deleted
            if (status != null && status.isJsonObject() && "incomplete".equals(status.getAsJsonObject().get("type").getAsString())) {
                throw new IOException(Texts.get("notion.too.many"));
            }
            if (!answer.get("has_more").getAsBoolean()) break;
            query.add("start_cursor", answer.get("next_cursor"));
        }
        pages.sort(Comparator.comparing((JsonObject page) -> page.get("created_time").getAsString())
                .thenComparing(page -> page.get("id").getAsString()));
        return pages;
    }

    /**
     * Notion saves one row at a time. All requests are built before any is sent, and if one fails, the earlier ones are
     * undone in reverse order. New columns are not undone, because empty ones do no harm.
     */
    @Override
    public void write(String location, Table before, TableChange change) throws IOException {
        NotionTable table = (NotionTable) before;
        Session session = NotionClient.getInstance().open(database(location));
        String dataSource = dataSource(location);
        List<NotionProperty> columns = new ArrayList<>(table.source.columns().stream().map(table.properties::get).toList());
        JsonObject added = new JsonObject();
        for (String name : change.newColumns()) {
            columns.add(new NotionProperty(name, "rich_text"));
            added.add(name, wrap("rich_text", new JsonObject()));
        }
        List<Step> steps = new ArrayList<>();
        Map<Integer, List<TableChange.Cell>> rows = new LinkedHashMap<>();
        for (TableChange.Cell cell : change.cells()) rows.computeIfAbsent(cell.row(), key -> new ArrayList<>()).add(cell);
        for (Map.Entry<Integer, List<TableChange.Cell>> row : rows.entrySet()) {
            JsonObject page = table.pages.get(table.source.lines().get(row.getKey())), values = new JsonObject(), old = new JsonObject();
            for (TableChange.Cell cell : row.getValue()) {
                NotionProperty property = columns.get(cell.column());
                values.add(property.name(), value(property, cell.value()));
                JsonObject read = page.getAsJsonObject("properties").getAsJsonObject(property.name());
                old.add(property.name(), read == null ? value(property, "") : NotionProperty.restore(read));
            }
            steps.add(new Step(() -> patch(session, page, "properties", values), () -> patch(session, page, "properties", old)));
        }
        for (List<String> row : change.newRows()) {
            JsonObject values = new JsonObject(), parent = new JsonObject(), page = new JsonObject(), created = new JsonObject();
            for (int i = 0; i < columns.size(); i++) if (!row.get(i).isEmpty())
                values.add(columns.get(i).name(), value(columns.get(i), row.get(i)));
            parent.addProperty("type", "data_source_id");
            parent.addProperty("data_source_id", dataSource);
            page.add("parent", parent);
            page.add("properties", values);
            steps.add(new Step(() -> created.add("id", session.post("pages", page).get("id")), () -> trash(session, created, true)));
        }
        for (int row : change.deletedRows()) {
            JsonObject page = table.pages.get(table.source.lines().get(row));
            steps.add(new Step(() -> trash(session, page, true), () -> trash(session, page, false)));
        }
        if (!change.newColumns().isEmpty()) session.patch("data_sources/" + dataSource, wrap("properties", added));
        run(steps);
    }

    static void run(List<Step> steps) throws IOException {
        ProgressIndicator indicator = ProgressManager.getInstance().getProgressIndicator();
        int done = 0;
        try {
            for (Step step : steps) {
                if (indicator != null && steps.size() > 1) indicator.setText2((done + 1) + " / " + steps.size());
                step.send.run();
                done++;
            }
        } catch (IOException | RuntimeException e) {
            // Do not leave a partial save when the answer is unreadable or the user cancels either
            try {
                for (Step step : steps.subList(0, done).reversed()) step.undo.run();
            } catch (IOException | RuntimeException undo) {
                throw new IOException(Texts.get("notion.partial", e.getMessage()), e);
            }
            throw e;
        }
    }

    private static JsonObject value(NotionProperty property, String text) throws IOException {
        JsonObject value = property.value(text);
        if (value == null) throw new IOException(Texts.get("notion.read.only", property.name()));
        return value;
    }

    private static void patch(Session session, JsonObject page, String key, JsonElement value) throws IOException {
        session.patch("pages/" + page.get("id").getAsString(), wrap(key, value));
    }

    private static void trash(Session session, JsonObject page, boolean trashed) throws IOException {
        patch(session, page, "in_trash", new JsonPrimitive(trashed));
    }
}
