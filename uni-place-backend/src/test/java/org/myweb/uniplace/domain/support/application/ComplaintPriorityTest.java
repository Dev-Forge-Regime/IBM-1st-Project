package org.myweb.uniplace.domain.support.application;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class ComplaintPriorityTest {
    @ParameterizedTest
    @CsvSource({
        "공용 주방, 가스  냄새가  납니다, true",
        "가스 누출 의심, , true",
        "복도에 불이 났어요, , true",
        "문의, 사람이 쓰러져서 의식이 없어요, true",
        "화재 발생, 확인해주세요, true",
        "시설, 콘센트에서 감전됐어요, true",
        "가스 냄새, 나지 않습니다. 다만 복도에 불이 났어요, true",
        "가스 냄새, 나지 않습니다, false",
        "가스 요금 문의, , false",
        "점검, 가스 누출 경보기 점검 문의, false",
        "교육, 화재 발생 시 대피 훈련 일정, false",
        "점검, 화재가 발생하지 않았습니다, false",
        "교육, 불이 났을 경우 행동 지침, false",
        "주방, 가스 냄새가 안 납니다, false"
    })
    void onlyExplicitHazardsBypassRemoteClassification(String title, String content, boolean urgent) {
        assertThat(ComplaintPriority.urgent(title, content)).isEqualTo(urgent);
    }
}
