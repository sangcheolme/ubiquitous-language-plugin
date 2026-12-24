package io.github.ubiquitous.glossary;

/** 용어 사전의 한 행. line은 파일 안의 0부터 시작하는 줄 번호다. */
public record Term(String korean, String english, String description, String avoid, int line) {

    public Term(String korean, String english, String description) {
        this(korean, english, description, "", -1);
    }

    /** AI에 보내는 한 줄. */
    public String toLine() {
        return "- " + korean + " = " + english + (description.isEmpty() ? "" : " : " + description)
                + (avoid.isEmpty() ? "" : " (비권장: " + avoid + ")");
    }
}
