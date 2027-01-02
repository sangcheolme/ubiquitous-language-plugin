package io.github.ubiquitous.ai;

/**
 * @param kind        what is being named (method, class, variable and so on); empty if unknown
 * @param currentName the current name; empty for a new one
 * @param code        the code around the target
 * @param focus       the comment and declaration right at the target, a part of {@code code}; weighs more when choosing related terms
 * @param intent      the description written by the user; empty if none
 * @param placeholder whether the IDE generated the current name for code it has just extracted
 */
public record NamingRequest(String kind, String currentName, String intent,
                            String language, String fileName, String code, String focus, boolean placeholder) {

    public NamingRequest(String kind, String currentName, String intent, String language, String fileName, String code, String focus) {
        this(kind, currentName, intent, language, fileName, code, focus, false);
    }
}
