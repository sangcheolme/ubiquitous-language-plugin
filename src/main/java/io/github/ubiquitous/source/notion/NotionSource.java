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

/** 노션 데이터베이스 하나. 위치는 '데이터베이스 ID/데이터 원본 ID'다. 한 데이터베이스에 데이터 원본이 여럿일 수 있다. */
public final class NotionSource implements GlossarySource {

    private static final Pattern ID = Pattern.compile("(?<![0-9a-f])[0-9a-f]{8}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{12}(?![0-9a-f])");
    private static final List<String> ROLES = List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, GlossaryMarkdown.DESCRIPTION,
            GlossaryMarkdown.TYPE, GlossaryMarkdown.ABBREVIATION);

    /** pages의 첫 번째는 머리글 자리이며 비어 있다. */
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

    /** 요청 하나와, 뒤의 요청이 실패했을 때 되돌리는 방법. */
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

    /** 취소하면 false다. 토큰이 틀리면 다시 묻는다. */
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
            // 토큰이 만료되었거나 다른 계정에만 권한이 있을 수 있다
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

    /** 주소의 물음표 뒤에는 보기의 번호가 있으므로 그 앞에서 찾는다. 제목이 앞에 붙으므로 마지막 것이 번호다. */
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

    /** 노션은 열의 순서를 알려 주지 않으므로, 읽을 때마다 같도록 역할과 이름으로 정한다. */
    private static List<NotionProperty> properties(Session session, String dataSource) throws IOException {
        List<NotionProperty> properties = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : session.get("data_sources/" + dataSource).getAsJsonObject("properties").entrySet()) {
            NotionProperty property = new NotionProperty(entry.getKey(), entry.getValue().getAsJsonObject().get("type").getAsString());
            if (property.readable()) properties.add(property);
        }
        properties.sort(Comparator.comparing(NotionProperty::name));
        List<String> roles = GlossaryMarkdown.columnNames(header(properties));
        Map<NotionProperty, Integer> order = new LinkedHashMap<>();
        for (int i = 0; i < roles.size(); i++) order.put(properties.get(i), ROLES.contains(roles.get(i)) ? ROLES.indexOf(roles.get(i)) : ROLES.size());
        properties.sort(Comparator.comparing(order::get));
        return properties;
    }

    /** 노션이 처음 만드는 제목 열의 이름은 '이름'이다. 용어 열이 따로 없으면 제목 열을 용어로 읽게 한다. */
    private static List<String> header(List<NotionProperty> properties) {
        List<String> names = properties.stream().map(NotionProperty::name).toList();
        if (GlossaryMarkdown.columnNames(names).contains(GlossaryMarkdown.TERM)) return names;
        return properties.stream().map(property -> property.name() + (property.kind().equals("title") ? " (term)" : "")).toList();
    }

    /** 만든 순서로 읽는다. 만든 시각은 분까지만 있어 같을 수 있으므로 ID로 한 번 더 정한다. */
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
            // 일부만 읽은 표를 가져오면 나머지 용어가 사라진 것으로 보인다
            if (status != null && status.isJsonObject() && "incomplete".equals(status.getAsJsonObject().get("type").getAsString())) {
                throw new IOException(Texts.get("notion.too.many"));
            }
            if (!answer.get("has_more").getAsBoolean()) break;
            query.add("start_cursor", answer.get("next_cursor"));
        }
        pages.sort(Comparator.comparing((JsonObject page) -> page.get("created_time").getAsString()).thenComparing(page -> page.get("id").getAsString()));
        return pages;
    }

    /**
     * 노션은 행을 하나씩만 저장한다. 보낼 요청을 모두 만들어 본 뒤에 보내고, 도중에 실패하면 앞의 요청을 거꾸로 되돌린다.
     * 새로 만든 열은 비어 있어도 해가 없으므로 되돌리지 않는다.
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
            for (int i = 0; i < columns.size(); i++) if (!row.get(i).isEmpty()) values.add(columns.get(i).name(), value(columns.get(i), row.get(i)));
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
            // 답을 읽지 못했거나 취소했을 때도 일부만 저장된 채로 두지 않는다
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
