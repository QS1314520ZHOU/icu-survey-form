package com.icu.survey.service;

import com.icu.survey.config.SurveyCacheConfig;
import com.icu.survey.model.FormDefinition;
import com.icu.survey.model.SaveSurveyRequest;
import com.icu.survey.model.SurveyFormResponse;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOptions;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 调查表 Mongo 读写。
 *
 * 字段 code 含点号（P01.S2.I001），Spring Data 默认禁止 Map 键带点；
 * 这里用原生 Document 写入，键与 Python 后端 icu_survey_form 完全一致。
 */
@Service
public class SurveyFormService {

    private static final Logger log = LoggerFactory.getLogger(SurveyFormService.class);
    public static final String COLLECTION = "icu_survey_form";
    private static final Pattern AUTO_SOURCE = Pattern.compile(
            "indicator:ICU-[0-9]+(?:-[0-9]+h)?:(numerator|denominator)(:confirmed)?|default|system");
    private static final int MAX_TEXT_LENGTH = 2000;

    private final MongoTemplate mongoTemplate;
    private final FormDefinitionService definitionService;
    private final String collection;

    public SurveyFormService(MongoTemplate mongoTemplate,
                             FormDefinitionService definitionService,
                             SurveyCacheConfig.SurveyCacheProperties properties) {
        this.mongoTemplate = mongoTemplate;
        this.definitionService = definitionService;
        String configured = properties == null ? null : properties.getCollection();
        this.collection = configured == null || configured.trim().isEmpty()
                ? COLLECTION : configured.trim();
    }

    public static String docId(String formId, String deptCode) {
        return docId(formId, deptCode, "");
    }

    /** 按月存取：_id = form|dept|period。period 为空时兼容旧版无月份文档。 */
    public static String docId(String formId, String deptCode, String period) {
        String dept = (deptCode == null || deptCode.trim().isEmpty()) ? "all" : deptCode.trim();
        String form = (formId == null || formId.trim().isEmpty()) ? "P01" : formId.trim();
        String p = period == null ? "" : period.trim();
        return p.isEmpty() ? form + "|" + dept : form + "|" + dept + "|" + p;
    }

    static boolean isValidPeriod(String period) {
        return period != null && period.trim().matches("\\d{4}-(0[1-9]|1[0-2])");
    }

    public SurveyFormResponse load(String formId, String deptCode) {
        return load(formId, deptCode, "");
    }

    public SurveyFormResponse load(String formId, String deptCode, String period) {
        String dept = normalizeDept(deptCode);
        String p = period == null || period.trim().isEmpty() ? "" : period.trim();
        if (!p.isEmpty() && !isValidPeriod(p)) {
            throw new IllegalArgumentException("period 须为 YYYY-MM 格式");
        }
        SurveyFormResponse resp = new SurveyFormResponse();
        resp.setFormId(validateFormId(formId));
        resp.setDeptCode(dept);
        resp.setPeriod(p);
        resp.setValues(new LinkedHashMap<>());
        resp.setAutoSources(new LinkedHashMap<>());
        try {
            Document doc = mongoTemplate.getCollection(collection)
                    .find(Filters.eq("_id", docId(resp.getFormId(), dept, p))).first();
            if (doc == null && !p.isEmpty()) {
                // 旧版无月份文档：仅当其保存月份与所查月份一致时才作为该月数据读出，
                // 避免切月份时把上个月填报串过来；下次保存即落为按月文档。
                Document legacy = mongoTemplate.getCollection(collection)
                        .find(Filters.eq("_id", docId(resp.getFormId(), dept))).first();
                if (legacy != null && p.equals(monthOf(legacy.get("updated_at")))) {
                    doc = legacy;
                }
            }
            if (doc != null) {
                resp.setValues(toMap(doc.get("values")));
                resp.setAutoSources(toStringMap(doc.get("auto_sources")));
                Object updatedAt = doc.get("updated_at");
                if (updatedAt instanceof Date) {
                    resp.setUpdatedAt(((Date) updatedAt).toInstant());
                } else if (updatedAt instanceof Instant) {
                    resp.setUpdatedAt((Instant) updatedAt);
                }
                Object updatedBy = doc.get("updated_by");
                if (updatedBy != null) {
                    resp.setUpdatedBy(String.valueOf(updatedBy));
                }
            }
            resp.setDbReady(true);
        } catch (Exception e) {
            log.warn("survey form load failed: {}", e.getMessage());
            resp.setDbReady(false);
        }
        return resp;
    }

    public Map<String, Object> save(SaveSurveyRequest payload) {
        if (payload == null || payload.getValues() == null) {
            throw new IllegalArgumentException("values 须为对象");
        }
        String formId = validateFormId(payload.getFormId());
        String dept = normalizeDept(payload.getDeptCode());
        String period = payload.getPeriod() == null ? "" : payload.getPeriod().trim();
        if (!period.isEmpty() && !isValidPeriod(period)) {
            throw new IllegalArgumentException("period 须为 YYYY-MM 格式");
        }
        if (!period.isEmpty() && isFuturePeriod(period)) {
            throw new IllegalArgumentException("不能填报未来月份");
        }
        String updatedBy = payload.getUpdatedBy() == null ? "" : payload.getUpdatedBy().trim();
        if (updatedBy.length() > 64) {
            throw new IllegalArgumentException("填报人过长");
        }

        Map<String, FormDefinition.Field> fields = definitionService.fieldMap();
        Document valuesDoc = new Document();
        for (Map.Entry<String, Object> entry : payload.getValues().entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            FormDefinition.Field field = fields.get(key);
            if (field == null) {
                throw new IllegalArgumentException("未知字段: " + key);
            }
            valuesDoc.put(key, validateValue(field, entry.getValue()));
        }

        Document sourcesDoc = new Document();
        if (payload.getAutoSources() != null) {
            for (Map.Entry<String, String> entry : payload.getAutoSources().entrySet()) {
                String key = entry.getKey() == null ? "" : entry.getKey().trim();
                if (!fields.containsKey(key)) {
                    throw new IllegalArgumentException("未知字段: " + key);
                }
                String source = entry.getValue() == null ? "" : entry.getValue().trim();
                if (!source.isEmpty() && !AUTO_SOURCE.matcher(source).matches()) {
                    throw new IllegalArgumentException("自动填充来源不合法: " + key);
                }
                if (!source.isEmpty()) {
                    sourcesDoc.put(key, source);
                }
            }
        }

        Instant now = Instant.now();
        Document doc = new Document();
        doc.put("_id", docId(formId, dept, period));
        doc.put("form_id", formId);
        doc.put("dept_code", dept);
        doc.put("period", period);
        doc.put("values", valuesDoc);
        doc.put("auto_sources", sourcesDoc);
        doc.put("updated_by", updatedBy);
        doc.put("updated_at", Date.from(now));

        try {
            mongoTemplate.getCollection(collection).replaceOne(
                    Filters.eq("_id", doc.get("_id")),
                    doc,
                    new ReplaceOptions().upsert(true)
            );
        } catch (Exception e) {
            log.warn("survey form save failed: {}", e.getMessage());
            throw new IllegalStateException("调查表写入失败", e);
        }

        int filled = 0;
        for (Object v : valuesDoc.values()) {
            if (v == null) {
                continue;
            }
            if (v instanceof String && ((String) v).trim().isEmpty()) {
                continue;
            }
            filled++;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "ok");
        result.put("success", true);
        result.put("form_id", formId);
        result.put("dept_code", dept);
        result.put("period", period);
        result.put("count", valuesDoc.size());
        result.put("filled", filled);
        result.put("updated_at", now.toString());
        return result;
    }

    static String validateFormId(String formId) {
        String form = formId == null || formId.trim().isEmpty() ? "P01" : formId.trim();
        if (!"P01".equals(form)) {
            throw new IllegalArgumentException("未知表单: " + form);
        }
        return form;
    }

    public static boolean isFuturePeriod(String period) {
        return java.time.YearMonth.parse(period)
                .isAfter(java.time.YearMonth.now(java.time.ZoneId.of("Asia/Shanghai")));
    }

    /** 按字段定义校验填报值：跳过项强制为空，数值须为非负有限数，单选须在选项内，文本限长 */
    static Object validateValue(FormDefinition.Field field, Object raw) {
        if (field.isSkip()) {
            return "";
        }
        if (raw == null) {
            return "";
        }
        if (raw instanceof Map || raw instanceof Iterable) {
            throw new IllegalArgumentException("字段 " + field.getName() + " 须为单值");
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return "";
        }
        if ("数值".equals(field.getType())) {
            Double num = SurveyAutofillService.asNumber(raw);
            if (num == null || num < 0) {
                throw new IllegalArgumentException("字段 " + field.getName() + " 须为非负数值");
            }
            return SurveyAutofillService.asIntIfWhole(num);
        }
        if ("单选".equals(field.getType())
                && field.getOptions() != null && !field.getOptions().isEmpty()
                && !field.getOptions().contains(text)) {
            throw new IllegalArgumentException("字段 " + field.getName() + " 选项不合法");
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("字段 " + field.getName() + " 内容过长");
        }
        return text;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(Object raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw instanceof Map) {
            ((Map<String, Object>) raw).forEach((k, v) -> out.put(k, v));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> toStringMap(Object raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw instanceof Map) {
            ((Map<String, Object>) raw).forEach((k, v) -> out.put(k, v == null ? "" : String.valueOf(v)));
        }
        return out;
    }

    private String monthOf(Object updatedAt) {
        Instant instant = null;
        if (updatedAt instanceof Date) {
            instant = ((Date) updatedAt).toInstant();
        } else if (updatedAt instanceof Instant) {
            instant = (Instant) updatedAt;
        }
        if (instant == null) {
            return "";
        }
        return java.time.YearMonth.from(instant.atZone(java.time.ZoneId.of("Asia/Shanghai"))).toString();
    }

    private String normalizeDept(String deptCode) {
        return IndicatorDetailService.normalizeDept(deptCode);
    }

}
