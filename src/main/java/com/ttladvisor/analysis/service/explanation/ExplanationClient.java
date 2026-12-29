package com.ttladvisor.analysis.service.explanation;

/** 설명을 써 주는 AI. 제공자를 바꿀 때는 이 인터페이스만 새로 구현한다. */
public interface ExplanationClient {

    /** 키가 있어 쓸 수 있는지 */
    boolean enabled();

    String model();

    /**
     * @throws com.ttladvisor.global.error.ApiException AI_RATE_LIMITED(제공자 한도), AI_UNAVAILABLE(그 밖의 실패)
     */
    Draft explain(String facts);

    /** AI가 쓴 글. 저장하기 전에 {@link ExplanationFacts#supports}로 숫자를 확인한다 */
    record Draft(String summary, String reasoning, String caution) {

        String text() {
            return summary + "\n" + reasoning + "\n" + caution;
        }
    }
}
