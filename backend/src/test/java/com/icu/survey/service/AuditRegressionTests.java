package com.icu.survey.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icu.survey.model.AutofillResult;
import com.icu.survey.model.FormDefinition;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 2026-12-29 全仓审计回归：口径防御、参数/确认校验、保存校验（纯函数，不连库） */
class AuditRegressionTests {

    @Test
    void cleanDeptCodesFiltersPlaceholderAndDuplicates() {
        assertThat(IndicatorSummaryRepository.cleanDeptCodes(
                java.util.Arrays.asList("3439", "配置时认真选择正确的科室", "3439", "2927", null, 123)))
                .containsExactly("3439", "2927");
        assertThat(IndicatorSummaryRepository.cleanDeptCodes(
                List.of("配置时认真选择正确的科室"))).isEmpty();
        assertThat(IndicatorSummaryRepository.isDirtyDeptCode("JJL000282")).isFalse();
    }

    @Test
    void icu05SummaryRequiresStrictBreakdown() {
        // 历史行：无严格分项 → 不填数，不拿旧口径充数
        Document legacy = new Document("numerator", 7).append("denominator", 177).append("value", 0.6);
        Map<String, Object> defended = IndicatorSummaryRepository.defendRow("ICU-05-1h", legacy);
        assertThat(defended.get("numerator")).isNull();
        assertThat(defended.get("denominator")).isNull();
        assertThat(defended.get("value")).isNull();
        assertThat(defended.get("strict_unavailable")).isEqualTo(true);

        // 严格行：取 formalCompleted/strictDenominator（pending_review 不进分母）
        Document strict = new Document("numerator", 7).append("denominator", 177).append("value", 0.6)
                .append("denominatorComplete", true).append("strictDenominator", 10)
                .append("formalCompleted", 7).append("formalRate", 70.0).append("ruleVersion", "V3");
        Map<String, Object> ok = IndicatorSummaryRepository.defendRow("ICU-05-1h", strict);
        assertThat(ok.get("numerator")).isEqualTo(7);
        assertThat(ok.get("denominator")).isEqualTo(10);
        assertThat(ok.get("value")).isEqualTo(70.0);
    }

    @Test
    void zeroDenominatorValueSuppressed() {
        Document row = new Document("numerator", 0).append("denominator", 0).append("value", 0);
        assertThat(IndicatorSummaryRepository.defendRow("ICU-06", row).get("value")).isNull();
    }

    @Test
    void fieldMapDoesNotFillArdsTotalsFromModerateSevereCohort() {
        // S4.I001 全部 ARDS、S4.I037 俯卧位总人数与 ICU-08 中重度口径不同，不得自动填
        assertThat(SurveyAutofillService.FIELD_MAP).doesNotContainKeys("P01.S4.I001", "P01.S4.I037");
        assertThat(SurveyAutofillService.FIELD_MAP).containsKey("P01.S4.I034");
        assertThat(SurveyAutofillService.STATIC_NOTES).containsKeys("P01.S4.I001", "P01.S4.I037");
    }

    @Test
    void asNumberRejectsNonFinite() {
        assertThat(SurveyAutofillService.asNumber("NaN")).isNull();
        assertThat(SurveyAutofillService.asNumber("Infinity")).isNull();
        assertThat(SurveyAutofillService.asNumber(Double.NaN)).isNull();
        assertThat(SurveyAutofillService.asNumber("12.5")).isEqualTo(12.5);
    }

    @Test
    void algorithmParamsValidated() {
        IndicatorDetailService.Definition icu04 = IndicatorDetailService.DEFINITIONS.get("ICU-04");
        assertThat(IndicatorDetailService.validateAlgorithmParams(icu04, Map.of("apacheThreshold", 20)))
                .containsEntry("apacheThreshold", 20);
        assertThatThrownBy(() -> IndicatorDetailService.validateAlgorithmParams(icu04, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> IndicatorDetailService.validateAlgorithmParams(icu04, Map.of("bogus", 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> IndicatorDetailService.validateAlgorithmParams(icu04, Map.of("apacheThreshold", 999)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> IndicatorDetailService.validateAlgorithmParams(icu04, Map.of("apacheThreshold", "x")))
                .isInstanceOf(IllegalArgumentException.class);
        // 无可调参数的指标拒绝保存（不空增版本）
        IndicatorDetailService.Definition icu06 = IndicatorDetailService.DEFINITIONS.get("ICU-06");
        assertThatThrownBy(() -> IndicatorDetailService.validateAlgorithmParams(icu06, Map.of("windowHours", 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void confirmListsMustCoverCurrentPatientsExactly() {
        Set<String> current = Set.of("a", "b");
        var ok = IndicatorDetailService.validateConfirmLists(
                List.of("a"), List.of(Map.of("id", "b", "reason", "重复入科")), current);
        assertThat(ok.includedIds).containsExactly("a");

        // 排除无原因
        assertThatThrownBy(() -> IndicatorDetailService.validateConfirmLists(
                List.of("a"), List.of(Map.of("id", "b", "reason", "")), current))
                .isInstanceOf(IllegalArgumentException.class);
        // 编造/过期 id
        assertThatThrownBy(() -> IndicatorDetailService.validateConfirmLists(
                List.of("a", "zzz"), List.of(), current))
                .isInstanceOf(IllegalArgumentException.class);
        // 重复计数
        assertThatThrownBy(() -> IndicatorDetailService.validateConfirmLists(
                List.of("a", "a"), List.of(Map.of("id", "b", "reason", "x")), current))
                .isInstanceOf(IllegalArgumentException.class);
        // 既纳入又排除
        assertThatThrownBy(() -> IndicatorDetailService.validateConfirmLists(
                List.of("a", "b"), List.of(Map.of("id", "b", "reason", "x")), current))
                .isInstanceOf(IllegalArgumentException.class);
        // 不完整覆盖
        assertThatThrownBy(() -> IndicatorDetailService.validateConfirmLists(
                List.of("a"), List.of(), current))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void snapshotIdSeparatesNumeratorAndDenominator() {
        assertThat(IndicatorDetailService.snapshotId("ICU-04", "all", "2026-11", "numerator"))
                .isNotEqualTo(IndicatorDetailService.snapshotId("ICU-04", "all", "2026-11", "denominator"));
    }

    @Test
    void patientListOnlyIcu04Implemented() {
        assertThat(IndicatorDetailService.isPatientListImplemented("ICU-04")).isTrue();
        assertThat(IndicatorDetailService.isPatientListImplemented("ICU-06")).isFalse();
        assertThat(IndicatorDetailService.patientListNeeded("ICU-01")).isFalse();
        assertThat(IndicatorDetailService.patientListNeeded("ICU-06")).isTrue();
        assertThat(IndicatorDetailService.DEFINITIONS).hasSize(21);
    }

    @Test
    void personKeyFallsBackToHisPid() {
        Document a = new Document("mrn", "").append("hisPid", "H1").append("_id", "x1");
        Document b = new Document("hisPid", "H1").append("_id", "x2");
        assertThat(IndicatorDetailService.personKey(a)).isEqualTo(IndicatorDetailService.personKey(b));
    }

    @Test
    void deptAndPartValidated() {
        assertThat(IndicatorDetailService.normalizeDept(null)).isEqualTo("all");
        assertThatThrownBy(() -> IndicatorDetailService.normalizeDept("a|2026-11"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> IndicatorDetailService.validatePart("bogus"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void saveValueValidatedAgainstDefinition() {
        FormDefinition.Field numeric = new FormDefinition.Field();
        numeric.setCode("P01.S2.I001");
        numeric.setName("同期ICU收治患者总人数");
        numeric.setType("数值");
        assertThat(SurveyFormService.validateValue(numeric, "120")).isEqualTo(120);
        assertThatThrownBy(() -> SurveyFormService.validateValue(numeric, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SurveyFormService.validateValue(numeric, "abc"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SurveyFormService.validateValue(numeric, Map.of("x", 1)))
                .isInstanceOf(IllegalArgumentException.class);

        FormDefinition.Field radio = new FormDefinition.Field();
        radio.setName("是否有管理团队？");
        radio.setType("单选");
        radio.setOptions(List.of("是", "否"));
        assertThat(SurveyFormService.validateValue(radio, "是")).isEqualTo("是");
        assertThatThrownBy(() -> SurveyFormService.validateValue(radio, "也许"))
                .isInstanceOf(IllegalArgumentException.class);

        FormDefinition.Field skipped = new FormDefinition.Field();
        skipped.setName("上升值");
        skipped.setType("数值");
        skipped.setSkip(true);
        assertThat(SurveyFormService.validateValue(skipped, 5)).isEqualTo("");
    }

    @Test
    void autofillResultSerializesSnakeCase() throws Exception {
        AutofillResult result = new AutofillResult();
        result.setPeriod("2026-11");
        result.setIcuUnit("all");
        result.setHasData(true);
        String json = new ObjectMapper().writeValueAsString(result);
        assertThat(json).contains("\"icu_unit\":\"all\"").contains("\"has_data\":true");
    }

    @Test
    void apacheThresholdOutOfRangeFallsBackToDefault() {
        assertThat(IndicatorDetailService.apacheThreshold(
                Map.of("params", Map.of("apacheThreshold", 999)))).isEqualTo(15.0);
    }
}
