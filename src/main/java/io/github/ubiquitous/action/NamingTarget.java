package io.github.ubiquitous.action;

import io.github.ubiquitous.Texts;
import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.lang.Language;
import com.intellij.lang.LanguageNamesValidation;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.refactoring.rename.RenamePsiElementProcessor;
import com.intellij.usageView.UsageViewUtil;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.rename.RecentSuggestions;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Where a suggested name is applied. An existing element is renamed by refactoring; for selected text or an empty spot
 * the name is typed in.
 */
final class NamingTarget {

    /** Parameters after a name, with type parameters in between in some languages. */
    private static final Pattern AFTER_METHOD = Pattern.compile("\\s*(?:<[^<>(){};]*>\\s*)?\\(");
    private static final Pattern TYPE_KEYWORD =
            Pattern.compile("\\b(?:class|record|struct|interface|object|enum|trait|protocol|type)\\s+$");

    private static final int CONTEXT_CHARS = 2000;

    private final Project project;
    private final PsiFile file;
    private final Language language;
    private final @Nullable SmartPsiElementPointer<PsiElement> element;
    private final @Nullable RangeMarker range;
    private final @Nullable RecentSuggestions.Place place;
    private final NamingRequest request;

    private NamingTarget(Project project, PsiFile file, @Nullable PsiElement element, @Nullable RangeMarker range,
                         NamingRequest request) {
        this.project = project;
        this.file = file;
        this.language = (element == null ? file : element).getLanguage();
        this.element = element == null ? null
                : SmartPointerManager.getInstance(project).createSmartPsiElementPointer(element);
        this.range = range;
        this.place = element instanceof PsiNamedElement named ? RecentSuggestions.Place.of(named) : null;
        this.request = request;
    }

    /** The named element at the caret. Null when the selected text is not part of an identifier. */
    static @Nullable PsiElement findElement(Editor editor) {
        int flags = TargetElementUtil.ELEMENT_NAME_ACCEPTED | TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED;
        PsiElement found = TargetElementUtil.findTargetElement(editor, flags);
        if (!(found instanceof PsiNamedElement named) || named.getName() == null) return null;
        String selected = editor.getSelectionModel().getSelectedText();
        return selected == null || selected.strip().equals(named.getName()) ? found : null;
    }

    /**
     * Selects the identifier at the caret when the IDE cannot resolve it, such as a method that does not exist yet or
     * any name in a language without a plugin. Otherwise the new name would be typed into the middle of it.
     */
    static void selectWord(Editor editor, PsiFile file) {
        if (editor.getSelectionModel().hasSelection()) return;
        CharSequence text = editor.getDocument().getCharsSequence();
        int start = editor.getCaretModel().getOffset(), end = start;
        while (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) start--;
        while (end < text.length() && Character.isJavaIdentifierPart(text.charAt(end))) end++;
        if (start == end) return;
        String word = text.subSequence(start, end).toString();
        PsiElement leaf = file.findElementAt(start);
        // Without a parser one element covers much more than a word. In a parsed file that is a comment or a string
        boolean parsed = !(file.getLanguage() == PlainTextLanguage.INSTANCE || file.getLanguage().getID().equals("textmate"));
        if (parsed && (leaf == null || !leaf.getText().equals(word))) return;
        if (LanguageNamesValidation.isIdentifier(file.getLanguage(), word, file.getProject())) {
            editor.getSelectionModel().setSelection(start, end);
        }
    }

    static NamingTarget of(Project project, Editor editor, PsiFile file, @Nullable PsiElement element, String intent) {
        int start = editor.getSelectionModel().getSelectionStart();
        int end = editor.getSelectionModel().getSelectionEnd();
        RangeMarker range = editor.getDocument().createRangeMarker(start, end);

        return new NamingTarget(project, file, element, range, request(file, element, start, intent));
    }

    /** The IDE's Rename changes the name itself, so there is no place to apply it. */
    static NamingTarget ofRename(PsiNamedElement element) {
        PsiFile file = element.getContainingFile();
        return new NamingTarget(element.getProject(), file, element, null, request(file, element, 0, ""));
    }

    /**
     * A name the IDE has just generated and is asking the user to change. {@code element} is null in languages where the
     * declaration is not found. The IDE changes the name itself, so there is no place to apply it.
     */
    static NamingTarget ofExtracted(PsiFile file, @Nullable PsiElement element, TextRange range) {
        NamingRequest found = request(file, element, range.getStartOffset(), "");
        String name = element == null ? range.substring(file.getText()) : found.currentName();
        return new NamingTarget(file.getProject(), file, element, null, new NamingRequest(found.kind(), name, "", found.language(),
                found.fileName(), found.code(), found.focus(), true));
    }

    /** Uses the code around the declaration as context even when invoked on a reference. */
    static PsiFile contextFile(PsiFile file, @Nullable PsiElement element) {
        return element == null || element.getContainingFile() == null ? file : element.getContainingFile();
    }

    private static NamingRequest request(PsiFile file, @Nullable PsiElement element, int start, String intent) {
        PsiFile contextFile = contextFile(file, element);
        int offset = element == null || element.getContainingFile() == null ? start : element.getTextOffset();
        String text = contextFile.getText();
        // A declaration without source has the offset -1
        offset = Math.clamp(offset, 0, text.length());
        String code = text.substring(Math.max(0, offset - CONTEXT_CHARS), Math.min(text.length(), offset + CONTEXT_CHARS));

        return new NamingRequest(
                element == null ? "" : kind(element, text, offset),
                element == null ? "" : ((PsiNamedElement) element).getName(),
                intent, contextFile.getLanguage().getDisplayName(), contextFile.getName(), code, focus(text, offset, element));
    }

    /**
     * The IDE names the kind in its own language, such as 메서드 with the Korean language pack. The first word of a method
     * is treated as a verb, so a method is recognized from the code instead.
     */
    private static String kind(PsiElement element, String text, int offset) {
        String type = UsageViewUtil.getType(element), name = ((PsiNamedElement) element).getName();
        if (type.toLowerCase(Locale.ROOT).matches(".*(method|function).*")) return type;
        // A constructor is named after its class
        boolean constructor = element.getParent() instanceof PsiNamedElement parent && name != null && name.equals(parent.getName());
        return !constructor && name != null && declaresMethod(text, offset, name) ? "method" : type;
    }

    /** Whether parameters follow the name. Classes with parameters and enum constants with arguments do not count. */
    static boolean declaresMethod(String text, int offset, String name) {
        if (!text.startsWith(name, offset) || !AFTER_METHOD.matcher(text).region(offset + name.length(), text.length()).lookingAt()) {
            return false;
        }
        String before = text.substring(Math.max(0, offset - 100), offset);
        if (TYPE_KEYWORD.matcher(before).find()) return false;
        if (!Character.isUpperCase(name.charAt(0))) return true;
        // Go and C# methods can start in uppercase, but like an enum constant only after a type, a keyword or a receiver
        return !name.equals(name.toUpperCase(Locale.ROOT)) && before.matches("(?s).*[\\w>\\]?*)]\\s+");
    }

    /**
     * From three lines before the target to five lines after it. A long doc comment before the target is included too.
     */
    private static String focus(String text, int offset, @Nullable PsiElement element) {
        int start = offset, end = offset;
        for (int i = 0; i < 4 && start > 0; i++) start = Math.max(0, text.lastIndexOf('\n', start - 1));
        for (int i = 0; i < 6 && end < text.length(); i++) {
            int next = text.indexOf('\n', end + 1);
            end = next < 0 ? text.length() : next;
        }
        if (element != null && element.getTextRange() != null) {
            start = Math.min(start, Math.max(element.getTextRange().getStartOffset(), offset - CONTEXT_CHARS));
        }
        return text.substring(Math.max(start, offset - CONTEXT_CHARS), Math.min(end, offset + CONTEXT_CHARS));
    }

    NamingRequest request() {
        return request;
    }

    /** Keeps the suggestions so that the next Rename can show them again. */
    void remember(List<String> names) {
        remember(names, null);
    }

    /** {@code newTerms} is null while the AI has not been asked about terms missing from the glossary. */
    void remember(List<String> names, @Nullable List<Suggestion.NewTerm> newTerms) {
        if (place != null) RecentSuggestions.getInstance(project).remember(place, request.currentName(), names, newTerms);
    }

    /** The missing terms received together with a name, or null when the AI was not asked about them. */
    @Nullable List<Suggestion.NewTerm> newTerms(String name) {
        return place == null ? null : RecentSuggestions.getInstance(project).newTerms(place, name);
    }

    boolean accepts(String name) {
        // The element can be invalid during Rename. Whether the target still exists is checked when the name is applied
        return LanguageNamesValidation.isIdentifier(language, name, project);
    }

    /** Call this on the EDT. Returns false when the target is gone. */
    boolean apply(String name) {
        if (element != null) {
            PsiElement target = element.getElement();
            if (target == null || !target.isValid()) return false;
            if (name.equals(((PsiNamedElement) target).getName())) return true;
            PsiElement substituted = RenamePsiElementProcessor.forElement(target).substituteElementToRename(target, null);
            // Null when the user cancels the question about renaming the super method too
            if (substituted != null) new RenameProcessor(project, substituted, name, false, false).run();
            return true;
        }
        if (range == null || !range.isValid()) return false;
        WriteCommandAction.runWriteCommandAction(project, Texts.get("command.insert"), null,
                () -> range.getDocument().replaceString(range.getStartOffset(), range.getEndOffset(), name), file);
        return true;
    }

    /** The name is unchanged when the user cancelled the rename dialog. */
    boolean isNamed(String name) {
        return element == null || element.getElement() instanceof PsiNamedElement named && name.equals(named.getName());
    }
}
