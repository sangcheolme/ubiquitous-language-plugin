package io.github.ubiquitous.rename;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.action.ExtractedNames;
import com.intellij.codeInsight.completion.PrefixMatcher;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupArranger;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementDecorator;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.codeInsight.lookup.LookupElementRenderer;
import com.intellij.codeInsight.lookup.LookupEvent;
import com.intellij.codeInsight.lookup.LookupListener;
import com.intellij.codeInsight.lookup.LookupManagerListener;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.openapi.util.IconLoader;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.refactoring.rename.inplace.InplaceRefactoring;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Adds an icon and the origin to the names this plugin put in the Rename list. */
public final class RenameMarks implements LookupManagerListener {

    public static final Icon ICON = IconLoader.getIcon("/icons/suggestion.svg", RenameMarks.class);

    public static String ai() {
        return Texts.get("rename.mark.ai");
    }

    @Override
    public void activeLookupChanged(@Nullable Lookup oldLookup, @Nullable Lookup newLookup) {
        if (!(newLookup instanceof LookupImpl lookup)
                || !(lookup.getEditor().getUserData(InplaceRefactoring.INPLACE_RENAMER) instanceof InplaceRefactoring renamer)) return;
        // Extracting does not ask for our names, so what was offered belongs to an earlier Rename
        if (ExtractedNames.isExtracting(renamer)) return;
        RecentSuggestions.Offer offer = RecentSuggestions.getInstance(lookup.getProject()).offered();
        if (offer == null) return;
        if (!offer.origins().isEmpty()) mark(lookup, offer);
        if (offer.recommend() != null) offer.recommend().accept(lookup);
    }

    /**
     * Candidates can only be passed as strings, so when the list opens its items are added again in the same order,
     * with ours wrapped.
     */
    private static void mark(LookupImpl lookup, RecentSuggestions.Offer offer) {
        LookupArranger before = lookup.getArranger();
        List<LookupElement> items = before.getMatchingItems();
        lookup.setArranger(new LookupArranger.DefaultArranger());
        Set<LookupElement> marked = new HashSet<>();
        for (LookupElement item : items) {
            PrefixMatcher matcher = before.itemMatcher(item);
            String origin = offer.origins().get(item.getLookupString());
            if (origin != null) marked.add(item = LookupElementDecorator.withRenderer(item, new Marker(origin)));
            lookup.addItem(item, matcher);
        }
        finishOnSelect(lookup, marked, name -> {
            if (ai().equals(offer.origins().get(name))) offer.chosen().accept(name);
        });
        lookup.refreshUi(false, false);
    }

    /**
     * The IDE finishes Rename only for the items it was given at first. Items added by this plugin are finished here.
     * {@code chosen} receives the name before the rename starts.
     */
    public static void finishOnSelect(LookupImpl lookup, Set<LookupElement> items, Consumer<String> chosen) {
        lookup.addLookupListener(new LookupListener() {
            @Override
            public void itemSelected(@NotNull LookupEvent event) {
                if (!items.contains(event.getItem())) return;
                TemplateState state = TemplateManagerImpl.getTemplateState(lookup.getEditor());
                if (state == null || state.isFinished()) return;
                chosen.accept(event.getItem().getLookupString());
                PsiDocumentManager.getInstance(lookup.getProject()).commitAllDocuments();
                state.considerNextTabOnLookupItemSelected(event.getItem());
            }
        });
    }

    private static final class Marker extends LookupElementRenderer<LookupElementDecorator<LookupElement>> {
        private final String origin;

        Marker(String origin) {
            this.origin = origin;
        }

        @Override
        public void renderElement(LookupElementDecorator<LookupElement> item, LookupElementPresentation presentation) {
            item.getDelegate().renderElement(presentation);
            presentation.setIcon(ICON);
            presentation.setTypeText(origin);
        }
    }
}
