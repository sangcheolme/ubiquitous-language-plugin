package io.github.ubiquitous.usage;

import io.github.ubiquitous.Notices;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiNameIdentifierOwner;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.usageView.UsageInfo;
import com.intellij.usages.Usage;
import com.intellij.usages.UsageInfo2UsageAdapter;
import com.intellij.usages.UsageTarget;
import com.intellij.usages.UsageViewManager;
import com.intellij.usages.UsageViewPresentation;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.NameTerms;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Finds where terms are used in names in the code, without AI. */
public final class TermUsages {

    private static final Pattern IDENTIFIER = Pattern.compile("[\\p{L}_][\\p{L}\\p{N}\\p{M}_]*");
    /**
     * A word that appears only in comments is not used in a name. A // inside a string is not a comment, so strings are
     * matched first and skipped.
     */
    private static final String STRING = "(\"(?:[^\"\\\\\\n]|\\\\.)*+\"|'(?:[^'\\\\\\n]|\\\\.)*+')|", BLOCK = "/\\*(?s:.*?)\\*/|";
    private static final Pattern COMMENT = Pattern.compile(STRING + BLOCK + "//[^\\n]*");
    /** Comment markers differ by language. In Python // is division, and in PHP #[ is an attribute. */
    private static final Map<String, Pattern> COMMENTS = Map.of(
            "py pyi rb ex exs r jl pl pm nim cr gd coffee sh bash zsh ps1 psm1 graphql gql", Pattern.compile(STRING + "#[^\\n]*"),
            "sql", Pattern.compile(STRING + BLOCK + "--[^\\n]*"),
            "lua", Pattern.compile(STRING + "--\\[\\[(?s:.*?)]]|--[^\\n]*"),
            "hs elm", Pattern.compile(STRING + "\\{-(?s:.*?)-}|--[^\\n]*"),
            "clj cljs cljc", Pattern.compile("(\"(?:[^\"\\\\]|\\\\.)*+\")|;[^\\n]*"),
            "erl hrl", Pattern.compile(STRING + "%[^\\n]*"),
            "ml mli", Pattern.compile("(\"(?:[^\"\\\\]|\\\\.)*+\")|\\(\\*(?s:.*?)\\*\\)"),
            "vb", Pattern.compile("(\"[^\"\\n]*+\")|'[^\\n]*"),
            "php", Pattern.compile(STRING + BLOCK + "//[^\\n]*|#(?!\\[)[^\\n]*"));
    private static final Map<String, Pattern> BY_EXTENSION = new HashMap<>();

    static {
        COMMENTS.forEach((extensions, pattern) -> {
            for (String extension : extensions.split(" ")) BY_EXTENSION.put(extension, pattern);
        });
    }

    /** Keeps terms with the code name Class or Package from being found in keywords. */
    private static final Set<String> KEYWORDS = Set.of("abstract", "break", "case", "class", "const", "continue", "default", "do",
            "else", "enum",
            "extends", "final", "for", "function", "goto", "if", "implements", "import", "in", "interface", "module", "namespace", "new",
            "object",
            "package", "private", "protected", "public", "record", "return", "static", "struct", "super", "switch", "this", "throw",
            "try", "type",
            "using", "val", "var", "void", "while");
    private static final Pattern TYPE_BEFORE = Pattern.compile("(?s).*\\b(?:class|record|struct|object|interface|enum|trait)\\s+$");
    private static final Pattern PARAMETERS = Pattern.compile("(?s)\\s*(?:<[^(]*>)?\\s*\\(.*");

    private TermUsages() {
    }

    /** Shows the declarations whose names use the selected terms in the IDE's Find window. */
    public static void show(Project project, List<Term> terms) {
        String title = terms.stream().map(Term::word).limit(3).collect(Collectors.joining(", ")) + (terms.size() > 3 ? " …" : "");
        new Task.Backgroundable(project, Texts.get("usage.searching", title), true) {
            private Usage[] usages;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                List<UsageInfo> found = find(project, terms);
                usages = ReadAction.computeBlocking(() -> found.stream().filter(UsageInfo::isValid)
                        .map(usage -> (Usage) new UsageInfo2UsageAdapter(usage)).toArray(Usage[]::new));
            }

            @Override
            public void onSuccess() {
                if (usages.length == 0) {
                    Notices.create(Texts.get("usage.none", title), NotificationType.INFORMATION).notify(project);
                    return;
                }
                UsageViewPresentation view = new UsageViewPresentation();
                view.setTabText(Texts.get("usage.tab", title));
                view.setToolwindowTitle(Texts.get("usage.tab", title));
                view.setCodeUsagesString(Texts.get("usage.tab", title));
                view.setOpenInNewTab(false);
                UsageViewManager.getInstance(project).showUsages(UsageTarget.EMPTY_ARRAY, usages, view);
            }
        }.queue();
    }

    /** Finds terms that appear nowhere in the code in the background, and returns them on the EDT. */
    public static void unused(Project project, Consumer<List<Term>> done, Runnable canceled) {
        new Task.Backgroundable(project, Texts.get("usage.scanning"), true) {
            private List<Term> unused;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                unused = unused(project);
            }

            @Override
            public void onSuccess() {
                if (unused != null) {
                    done.accept(unused);
                    return;
                }
                // Every term would look unused, and the user might delete them
                Notices.create(Texts.get("usage.no.code"), NotificationType.WARNING).notify(project);
                canceled.run();
            }

            @Override
            public void onCancel() {
                canceled.run();
            }

            @Override
            public void onThrowable(@NotNull Throwable error) {
                canceled.run();
                super.onThrowable(error);
            }
        }.queue();
    }

    /** Returns null when the project has no code file that can be read. */
    static @Nullable List<Term> unused(Project project) {
        List<Term> terms = GlossaryService.getInstance(project).terms();
        NameTerms names = GlossaryService.getInstance(project).glossary().inNames();
        Set<String> seen = new HashSet<>();
        Set<Term> used = new HashSet<>();
        int[] files = {0};
        ProjectFiles.readCode(project, (file, text) -> {
            files[0]++;
            Matcher matcher = IDENTIFIER.matcher(withoutComments(text, file.getExtension()));
            while (matcher.find()) if (seen.add(matcher.group()) && !KEYWORDS.contains(matcher.group()))
                used.addAll(names.in(matcher.group()));
        });
        return files[0] == 0 ? null : terms.stream().filter(term -> !used.contains(term)).toList();
    }

    /**
     * Returns the name part of declarations. Parameters and local variables are left out because there are too many. In a
     * language this IDE cannot parse, returns the first place of each name in a file instead.
     */
    static List<UsageInfo> find(Project project, List<Term> terms) {
        NameTerms names = GlossaryService.getInstance(project).glossary().inNames();
        Map<String, Boolean> known = new HashMap<>();
        Set<Term> wanted = Set.copyOf(terms);
        // Parsing is slow, so only files containing the term are parsed
        List<VirtualFile> files = new ArrayList<>();
        ProjectFiles.readCode(project, (file, text) -> {
            Matcher matcher = IDENTIFIER.matcher(text);
            while (matcher.find()) {
                if (known.computeIfAbsent(matcher.group(), name -> contains(names, name, wanted))) {
                    files.add(file);
                    return;
                }
            }
        });
        List<UsageInfo> found = new ArrayList<>();
        for (VirtualFile file : files) {
            ProgressManager.checkCanceled();
            ReadAction.runBlocking(() -> {
                PsiFile psi = file.isValid() ? PsiManager.getInstance(project).findFile(file) : null;
                if (psi == null) return;
                boolean parsed = false;
                for (PsiNameIdentifierOwner owner : SyntaxTraverser.psiTraverser(psi).filter(PsiNameIdentifierOwner.class)) {
                    parsed = true;
                    PsiElement name = owner.getNameIdentifier();
                    // A constructor has the same name as its class and would appear twice
                    if (name == null || name.getTextLength() == 0 || !contains(names, name.getText(), wanted)) continue;
                    PsiNameIdentifierOwner parent = PsiTreeUtil.getParentOfType(owner, PsiNameIdentifierOwner.class);
                    if (parent != null && (isFunction(parent) || isFunction(owner) && name.getText().equals(parent.getName()))) continue;
                    found.add(new UsageInfo(name));
                }
                if (parsed) return;
                Set<String> seen = new HashSet<>();
                Matcher matcher = IDENTIFIER.matcher(withoutComments(psi.getText(), file.getName(), true));
                while (matcher.find()) {
                    if (!KEYWORDS.contains(matcher.group()) && seen.add(matcher.group()) && contains(names, matcher.group(), wanted))
                        found.add(new UsageInfo(psi, matcher.start(), matcher.end()));
                }
            });
        }
        return found;
    }

    private static boolean contains(NameTerms names, String name, Set<Term> wanted) {
        return names.in(name).stream().anyMatch(wanted::contains);
    }

    /**
     * A parenthesis right after the name means a function. Records and Kotlin classes have one too, but the names
     * inside are fields.
     */
    private static boolean isFunction(PsiNameIdentifierOwner owner) {
        PsiElement name = owner.getNameIdentifier();
        if (name == null) return false;
        String text = owner.getText();
        int start = name.getTextRange().getStartOffset() - owner.getTextRange().getStartOffset(), end = start + name.getTextLength();
        if (start < 0 || end > text.length()) return false;
        return PARAMETERS.matcher(text.substring(end)).matches() && !TYPE_BEFORE.matcher(text.substring(0, start)).matches();
    }

    static String withoutComments(String text, String extension) {
        return withoutComments(text, extension, false);
    }

    /** With {@code sameLength}, every other character keeps its position. */
    private static String withoutComments(String text, String name, boolean sameLength) {
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        return BY_EXTENSION.getOrDefault(extension, COMMENT).matcher(text).replaceAll(match -> match.group(1) == null
                ? " ".repeat(sameLength ? match.group().length() : 1) : Matcher.quoteReplacement(match.group(1)));
    }
}
