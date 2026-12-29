package com.icu.survey;

import com.icu.survey.service.FormDefinitionService;
import com.icu.survey.service.IndicatorDetailService;
import com.icu.survey.service.IndicatorSummaryRepository;
import com.icu.survey.service.SurveyAutofillService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class SurveyFormApplicationTests {

    @Autowired
    private FormDefinitionService definitionService;

    @Autowired
    private SurveyAutofillService autofillService;

    @Autowired
    private IndicatorSummaryRepository indicatorRepository;

    @Test
    void formDefinitionHas153FieldsIn5Sections() {
        var def = definitionService.load();
        assertThat(def.getMeta()).isNotNull();
        assertThat(def.getMeta().getFormId()).isEqualTo("P01");
        assertThat(def.getSections()).hasSize(5);
        assertThat(definitionService.countFields(def)).isEqualTo(153);
        assertThat(definitionService.emptyValues()).hasSize(153);
    }

    @Test
    void fieldMapCoversCoreSurveyCodes() {
        assertThat(SurveyAutofillService.FIELD_MAP).containsKey("P01.S2.I001");
        assertThat(SurveyAutofillService.FIELD_MAP).containsKey("P01.S2.I008");
        assertThat(SurveyAutofillService.FIELD_MAP).containsKey("P01.S4.I034");
        // 定义接口带字段-指标映射，前端明细入口不依赖自动填充是否命中
        assertThat(definitionService.load().getFieldIndicators())
                .containsKey("P01.S2.I007");
        assertThat(definitionService.load().getFieldIndicators().get("P01.S2.I007"))
                .containsEntry("indicator", "ICU-04").containsEntry("part", "numerator");
        assertThat(SurveyAutofillService.FIELD_MAP.get("P01.S2.I008").indicatorCode)
                .isEqualTo("ICU-05-1h");
        assertThat(SurveyAutofillService.FIELD_MAP.get("P01.S2.I008").part)
                .isEqualTo("numerator");
    }

    @Test
    void asIntIfWholeConvertsWholeNumbers() {
        assertThat(SurveyAutofillService.asIntIfWhole(12.0)).isEqualTo(12);
        assertThat(SurveyAutofillService.asIntIfWhole(12.5)).isEqualTo(12.5);
        assertThat(SurveyAutofillService.asIntIfWhole("abc")).isEqualTo("abc");
        assertThat(SurveyAutofillService.asIntIfWhole(null)).isNull();
    }

    @Test
    void resolveDeptKeyAllReturnsCommaJoinedCodes() {
        String key = indicatorRepository.resolveDeptKey("all");
        assertThat(key).isNotBlank();
        // all 应是逗号拼接的科室编码（与 summary.rebuild 一致），不是 HTTP 接口
        if (!"all".equals(key)) {
            assertThat(key).contains(",");
        }
    }

    @Test
    void apacheThresholdFollowsSavedAlgorithmParam() {
        // 抽屉改过的阈值必须进清单查询，不能写死 15
        assertThat(IndicatorDetailService.apacheThreshold(
                java.util.Map.of("params", java.util.Map.of("apacheThreshold", 20)))).isEqualTo(20.0);
        assertThat(IndicatorDetailService.apacheThreshold(
                java.util.Map.of("params", java.util.Map.of()))).isEqualTo(15.0);
        assertThat(IndicatorDetailService.apacheThreshold(null)).isEqualTo(15.0);
    }

    @Test
    void autofillReadsMongoSummaryWithoutHttp() {
        // 直连汇总表；ICU 后端未启动也应能出数（有预聚合时）
        var result = autofillService.autofill("2026-11", "all", true);
        assertThat(result.getPeriod()).isEqualTo("2026-11");
        assertThat(result.getValues()).isNotNull();
        assertThat(result.getSources()).isNotNull();
        // 至少 S1 常量应存在
        assertThat(result.getValues()).containsKey("P01.S1.I001");
    }
}
