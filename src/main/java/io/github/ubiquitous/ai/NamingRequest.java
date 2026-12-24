package io.github.ubiquitous.ai;

/**
 * @param kind        이름을 붙일 대상의 종류 (method, class, variable 등). 모르면 빈 문자열
 * @param currentName 현재 이름. 새로 짓는 경우 빈 문자열
 * @param code       대상 앞뒤의 코드
 * @param focus      code 중 대상 바로 앞의 주석과 선언부. 관련 용어를 고를 때 더 중요하게 본다
 * @param intent      사용자가 적은 설명. 없으면 빈 문자열
 */
public record NamingRequest(String kind, String currentName, String intent,
                            String language, String fileName, String code, String focus) {
}
