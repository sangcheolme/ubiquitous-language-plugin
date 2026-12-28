package io.github.ubiquitous.source;

import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.registry.Registry;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * A glossary source outside the project.
 *
 * <p>To add one, implement this interface and register it in plugin.xml:
 * <pre>{@code
 * <extensions defaultExtensionNs="io.github.sangcheolme.ubiquitous-language">
 *     <glossarySource implementation="com.example.MySource"/>
 * </extensions>
 * }</pre>
 *
 * <p>The user picks a table with {@link #connect}, which returns its location as a string. From then on the plugin
 * calls {@link #read} and {@link #write} with that location. Shared code keeps a copy in the glossary file, checks for
 * conflicts and updates the UI, so an implementation only signs in, reads and writes.
 *
 * <p>Methods run in the background unless they say EDT. User-facing problems are thrown as {@link IOException} with a
 * message that can be shown as it is.
 */
public interface GlossarySource {

    ExtensionPointName<GlossarySource> EP = ExtensionPointName.create("io.github.sangcheolme.ubiquitous-language.glossarySource");

    /** The registry key that also offers sources not verified with a real account. */
    String EXPERIMENTAL = "ubiquitous.language.experimental.sources";

    /** The sources a user can choose. A source that is already linked is included even when experimental. */
    static List<GlossarySource> available(@Nullable String linked) {
        return EP.getExtensionList().stream()
                .filter(source -> !source.experimental() || source.id().equals(linked) || Registry.is(EXPERIMENTAL, false)).toList();
    }

    /** A table read from the source. An implementation can add the position data it needs in {@link #write}. */
    interface Table {
        /**
         * The first row is the header, with the term and code name columns. Empty rows and columns without a title are
         * left out.
         */
        List<List<String>> rows();
    }

    /** The name written in the glossary file. Use lowercase letters and - only, and never change it once released. */
    String id();

    /** The name shown to the user. */
    String name();

    /** Not verified with a real account yet. Offered only to users who turned on {@link #EXPERIMENTAL}. */
    default boolean experimental() {
        return false;
    }

    /** Whether a location found in the glossary file can be used. Someone may have broken it while editing the file. */
    default boolean accepts(String location) {
        return true;
    }

    /** The address a person opens in a browser. */
    String url(String location);

    /** Whether the location can be tried with a stored login. Called in the background. */
    boolean ready(String location);

    /**
     * The stored logins. Keys are passed to {@link #signOut} and values are shown to the user. Called in the
     * background.
     */
    Map<String, String> logins();

    /** Whether several accounts can be signed in, with the right one chosen for each location. */
    default boolean manyLogins() {
        return false;
    }

    /**
     * Signs in without linking a glossary. Simply returns when the user cancels. Opens windows over {@code parent};
     * called on the EDT.
     */
    void signIn(JComponent parent) throws IOException;

    /** Removes the login with this key from {@link #logins}. The link and the copy stay. Called in the background. */
    void signOut(String login);

    /**
     * Lets the user sign in and choose, and returns the location, or null when cancelled. Called on the EDT. A location
     * may contain only letters, digits and _ - / . : characters. With {@code wanted}, only asks for access to that
     * location again.
     */
    @Nullable String connect(Project project, @Nullable String wanted) throws IOException;

    /** Called in the background. Throws {@link AccessRequiredException} when access is missing. */
    Table read(String location) throws IOException;

    /**
     * Saves the changes made since {@code before} was read. Must save all of them or none: if the service cannot save
     * at once, undo what was saved before a failure. Called in the background.
     */
    void write(String location, Table before, TableChange change) throws IOException;

    /**
     * Not signed in, the login expired, or it has no access to this location. Calling {@link #connect} again can fix
     * it.
     */
    final class AccessRequiredException extends IOException {
        public AccessRequiredException(String message) {
            super(message);
        }
    }
}
