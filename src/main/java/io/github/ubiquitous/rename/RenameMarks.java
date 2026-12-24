package io.github.ubiquitous.rename;

import io.github.ubiquitous.Texts;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.codeInsight.lookup.LookupManagerListener;
import com.intellij.codeInsight.lookup.impl.LookupCellRenderer;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.openapi.util.IconLoader;
import com.intellij.psi.PsiElement;
import com.intellij.refactoring.rename.inplace.InplaceRefactoring;
import io.github.ubiquitous.action.RenameRecommender;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.Map;

/** Rename 목록에서 플러그인이 더한 이름에 아이콘과 출처를 붙인다. 내부 API인 ItemPresentationCustomizer는 여기서만 쓴다. */
public final class RenameMarks implements LookupManagerListener {

    public static final Icon ICON = IconLoader.getIcon("/icons/suggestion.svg", RenameMarks.class);

    public static String ai() {
        return Texts.get("rename.mark.ai");
    }

    @Override
    public void activeLookupChanged(@Nullable Lookup oldLookup, @Nullable Lookup newLookup) {
        // 이름 후보는 문자열로만 넘길 수 있어, 목록이 그려질 때 모양을 바꾼다
        if (!(newLookup instanceof LookupImpl lookup)
                || lookup.getEditor().getUserData(InplaceRefactoring.INPLACE_RENAMER) == null) return;
        RecentSuggestions.Offer offer = RecentSuggestions.getInstance(lookup.getProject()).offered();
        PsiElement element = offer == null ? null : offer.element().getElement();
        if (element == null) return;
        lookup.addPresentationCustomizer(new Marker(offer.origins()));
        // 이미 받아 둔 추천이 있으면 다시 요청하지 않는다
        if (!offer.origins().containsValue(ai())) RenameRecommender.start(lookup, element);
    }

    record Marker(Map<String, String> origins) implements LookupCellRenderer.ItemPresentationCustomizer {
        @Override
        public @NotNull LookupElementPresentation customizePresentation(@NotNull LookupElement item,
                                                                        @NotNull LookupElementPresentation presentation) {
            String origin = origins.get(item.getLookupString());
            if (origin == null) return presentation;
            LookupElementPresentation marked = new LookupElementPresentation();
            marked.copyFrom(presentation);
            marked.setIcon(ICON);
            marked.setTypeText(origin);
            return marked;
        }

        @Override
        public @NotNull Icon customizeEmptyIcon(@NotNull Icon emptyIcon) {
            return emptyIcon;
        }
    }
}
