package com.icu.survey.web;

import com.icu.survey.model.AutofillResult;
import com.icu.survey.model.FormDefinition;
import com.icu.survey.model.SaveSurveyRequest;
import com.icu.survey.model.SurveyFormResponse;
import com.icu.survey.service.FormDefinitionService;
import com.icu.survey.service.IndicatorDetailService;
import com.icu.survey.service.SurveyAutofillService;
import com.icu.survey.service.SurveyFormService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api")
public class SurveyController {

    private static final Pattern PERIOD = Pattern.compile("\\d{4}-(0[1-9]|1[0-2])");

    private final SurveyFormService formService;
    private final SurveyAutofillService autofillService;
    private final FormDefinitionService definitionService;
    private final IndicatorDetailService indicatorDetailService;

    public SurveyController(SurveyFormService formService,
                            SurveyAutofillService autofillService,
                            FormDefinitionService definitionService,
                            IndicatorDetailService indicatorDetailService) {
        this.formService = formService;
        this.autofillService = autofillService;
        this.definitionService = definitionService;
        this.indicatorDetailService = indicatorDetailService;
    }

    /** 表单字段定义（153 项 / 5 分区） */
    @GetMapping("/survey-form/definition")
    public FormDefinition definition() {
        return definitionService.load();
    }

    /** 读取填报数据：GET /api/survey-form?form_id=P01&dept_code=all&period=YYYY-MM（按月存取） */
    @GetMapping("/survey-form")
    public SurveyFormResponse getSurveyForm(
            @RequestParam(name = "form_id", defaultValue = "P01") String formId,
            @RequestParam(name = "dept_code", defaultValue = "all") String deptCode,
            @RequestParam(name = "period", required = false) String period) {
        String p = period == null ? "" : period.trim();
        if (!p.isEmpty() && !PERIOD.matcher(p).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "period 须为 YYYY-MM 格式");
        }
        return formService.load(formId, deptCode, p);
    }

    /** 保存填报：POST /api/survey-form */
    @PostMapping("/survey-form")
    public Map<String, Object> saveSurveyForm(@RequestBody SaveSurveyRequest payload) {
        if (payload.getValues() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "values 须为对象");
        }
        try {
            return formService.save(payload);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
    }

    /** 自动填充：GET /api/survey-form/autofill?period=YYYY-MM&icu_unit=all&nocache=false */
    @GetMapping("/survey-form/autofill")
    public AutofillResult autofill(
            @RequestParam(name = "period", required = false) String period,
            @RequestParam(name = "icu_unit", defaultValue = "all") String icuUnit,
            @RequestParam(name = "nocache", defaultValue = "false") boolean nocache) {
        String p = (period == null || period.trim().isEmpty())
                ? LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM"))
                : period.trim();
        if (!PERIOD.matcher(p).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "period 须为 YYYY-MM 格式");
        }
        try {
            return autofillService.autofill(p, icuUnit, nocache);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "自动填充失败: " + e.getMessage());
        }
    }

    /** 指标明细：纳入条件 + 算法参数 + 病人清单 + 已确认快照 */
    @GetMapping("/survey-form/indicator/{code}/detail")
    public Map<String, Object> indicatorDetail(
            @PathVariable String code,
            @RequestParam(name = "period", required = false) String period,
            @RequestParam(name = "dept_code", defaultValue = "all") String deptCode,
            @RequestParam(name = "part", defaultValue = "denominator") String part) {
        String p = validPeriodOrCurrent(period);
        try {
            return indicatorDetailService.detail(code, p, deptCode, part);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /** 修改指标算法参数（版本递增） */
    @PutMapping("/survey-form/indicator/{code}/algorithm")
    public Map<String, Object> saveIndicatorAlgorithm(
            @PathVariable String code,
            @RequestBody Map<String, Object> body) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> params = body.get("params") instanceof Map
                    ? (Map<String, Object>) body.get("params") : null;
            String updatedBy = body.get("updated_by") == null
                    ? "" : String.valueOf(body.get("updated_by"));
            return indicatorDetailService.saveAlgorithm(code, params, updatedBy);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
    }

    /** 确认纳入快照：纳入/排除清单 + 算法版本，计数以纳入人数为准 */
    @PostMapping("/survey-form/indicator/{code}/confirm")
    public Map<String, Object> confirmIndicator(
            @PathVariable String code,
            @RequestBody Map<String, Object> body) {
        try {
            String p = validPeriodOrCurrent(
                    body.get("period") == null ? null : String.valueOf(body.get("period")));
            String dept = body.get("dept_code") == null
                    ? "all" : String.valueOf(body.get("dept_code"));
            int version = body.get("algorithm_version") instanceof Number
                    ? ((Number) body.get("algorithm_version")).intValue() : 0;
            @SuppressWarnings("unchecked")
            java.util.List<Object> included = body.get("included") instanceof java.util.List
                    ? (java.util.List<Object>) body.get("included") : null;
            @SuppressWarnings("unchecked")
            java.util.List<Object> excluded = body.get("excluded") instanceof java.util.List
                    ? (java.util.List<Object>) body.get("excluded") : null;
            String updatedBy = body.get("updated_by") == null
                    ? "" : String.valueOf(body.get("updated_by"));
            return indicatorDetailService.confirm(code, p, dept, version, included, excluded, updatedBy);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
    }

    private String validPeriodOrCurrent(String period) {
        String p = (period == null || period.trim().isEmpty())
                ? LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM"))
                : period.trim();
        if (!PERIOD.matcher(p).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "period 须为 YYYY-MM 格式");
        }
        return p;
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleStatus(ResponseStatusException ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("detail", ex.getReason());
        body.put("status", ex.getStatus().value());
        return ResponseEntity.status(ex.getStatus()).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleOther(Exception ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("detail", ex.getMessage() == null ? "internal error" : ex.getMessage());
        body.put("status", 500);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }
}
