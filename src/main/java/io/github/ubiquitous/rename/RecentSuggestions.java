package io.github.ubiquitous.rename;

import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import io.github.ubiquitous.ai.Suggestion;

import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Remembers the AI suggestions of this session to show them again in the Rename list. */
@Service(Service.Level.PROJECT)
public final class RecentSuggestions {

    private static final int LIMIT = 50;

    /**
     * Where a suggestion was made. While Rename clears and rewrites a name, pointers to classes and fields become
     * invalid and do not recover, so then the place is found by the file and the names of the enclosing elements.
     */
    public record Place(SmartPsiElementPointer<PsiElement> element, String path) {
        /** Call this inside a read action. */
        public static Place of(PsiNamedElement element) {
            return new Place(SmartPointerManager.createPointer(element), pathOf(element));
        }

        private static String pathOf(PsiElement element) {
            StringBuilder path = new StringBuilder(element.getClass().getName());
            PsiElement parent = element.getParent();
            for (; parent != null && !(parent instanceof PsiFile); parent = parent.getParent()) {
                if (parent instanceof PsiNamedElement named) path.append('|').append(named.getName());
            }
            VirtualFile file = parent instanceof PsiFile psiFile ? psiFile.getOriginalFile().getVirtualFile() : null;
            return path.append('|').append(file == null ? "" : file.getUrl()).toString();
        }

        private boolean matches(PsiElement other) {
            PsiElement known = element.getElement();
            return known != null ? other.isEquivalentTo(known) : path.equals(pathOf(other));
        }
    }

    /** {@code newTerms} is null while the AI has not been asked about terms missing from the glossary. */
    private record Entry(Place place, String originalName, List<String> names, @Nullable List<Suggestion.NewTerm> newTerms) {
    }

    private final Deque<Entry> entries = new ArrayDeque<>();
    private volatile Offer offered;

    public static RecentSuggestions getInstance(Project project) {
        return project.getService(RecentSuggestions.class);
    }

    /** Call this inside a read action. */
    public synchronized void remember(Place place, String originalName, List<String> names,
                                      @Nullable List<Suggestion.NewTerm> newTerms) {
        PsiElement element = place.element.getElement();
        entries.removeIf(entry -> element != null && element.isEquivalentTo(entry.place.element.getElement())
                || entry.place.path.equals(place.path) && entry.originalName.equals(originalName));
        entries.addFirst(new Entry(place, originalName, List.copyOf(names), newTerms == null ? null : List.copyOf(newTerms)));
        if (entries.size() > LIMIT) entries.removeLast();
    }

    /** If the element was renamed to something else since, its meaning may have changed, so nothing is shown. */
    public synchronized List<String> find(PsiNamedElement element) {
        for (Entry entry : entries) {
            String name = element.getName();
            if ((entry.originalName.equals(name) || entry.names.contains(name)) && entry.place.matches(element)) return entry.names;
        }
        return List.of();
    }

    /** The missing terms received together with a name, or null when the AI was not asked about them. */
    public synchronized @Nullable List<Suggestion.NewTerm> newTerms(Place place, String name) {
        return entries.stream().filter(entry -> entry.place.path.equals(place.path) && entry.names.contains(name))
                .findFirst().map(Entry::newTerms).orElse(null);
    }

    @TestOnly
    public synchronized void clear() {
        entries.clear();
    }

    /**
     * Where each name added to the Rename list came from, and the task that adds AI suggestions once the list opens.
     * {@code recommend} is null when there is nothing to add. {@code chosen} receives an AI suggestion the user picks.
     */
    record Offer(Map<String, String> origins, @Nullable Consumer<LookupImpl> recommend, Consumer<String> chosen) {
    }

    void offer(Map<String, String> origins, @Nullable Consumer<LookupImpl> recommend, Consumer<String> chosen) {
        offered = new Offer(Map.copyOf(origins), recommend, chosen);
    }

    @Nullable Offer offered() {
        return offered;
    }
}
