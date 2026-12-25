package com.icu.survey.service;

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

    private final MongoTemplate mongoTemplate;

    public SurveyFormService(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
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
        String p = isValidPeriod(period) ? period.trim() : "";
        SurveyFormResponse resp = new SurveyFormResponse();
        resp.setFormId(formId == null || formId.trim().isEmpty() ? "P01" : formId.trim());
        resp.setDeptCode(dept);
        resp.setPeriod(p);
        resp.setValues(new LinkedHashMap<>());
        resp.setAutoSources(new LinkedHashMap<>());
        try {
            Document doc = mongoTemplate.getCollection(COLLECTION)
                    .find(Filters.eq("_id", docId(resp.getFormId(), dept, p))).first();
            if (doc == null && !p.isEmpty()) {
                // 旧版无月份文档：仅当其保存月份与所查月份一致时才作为该月数据读出，
                // 避免切月份时把上个月填报串过来；下次保存即落为按月文档。
                Document legacy = mongoTemplate.getCollection(COLLECTION)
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
        String formId = payload.getFormId() == null || payload.getFormId().trim().isEmpty()
                ? "P01" : payload.getFormId().trim();
        String dept = normalizeDept(payload.getDeptCode());
        String period = payload.getPeriod() == null ? "" : payload.getPeriod().trim();
        if (!period.isEmpty() && !isValidPeriod(period)) {
            throw new IllegalArgumentException("period 须为 YYYY-MM 格式");
        }

        Document valuesDoc = new Document();
        for (Map.Entry<String, Object> entry : payload.getValues().entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            if (key.isEmpty()) {
                continue;
            }
            valuesDoc.put(key, normalizeValue(entry.getValue()));
        }

        Document sourcesDoc = new Document();
        if (payload.getAutoSources() != null) {
            for (Map.Entry<String, String> entry : payload.getAutoSources().entrySet()) {
                if (entry.getKey() != null && !entry.getKey().trim().isEmpty()) {
                    sourcesDoc.put(entry.getKey().trim(), entry.getValue() == null ? "" : entry.getValue());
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
        doc.put("updated_by", payload.getUpdatedBy() == null ? "" : payload.getUpdatedBy().trim());
        doc.put("updated_at", Date.from(now));

        try {
            mongoTemplate.getCollection(COLLECTION).replaceOne(
                    Filters.eq("_id", doc.get("_id")),
                    doc,
                    new ReplaceOptions().upsert(true)
            );
        } catch (Exception e) {
            log.warn("survey form save failed: {}", e.getMessage());
            throw new IllegalStateException("调查表写入失败: " + e.getMessage(), e);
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
        return java.time.YearMonth.from(instant.atZone(java.time.ZoneId.systemDefault())).toString();
    }

    private String normalizeDept(String deptCode) {
        String dept = deptCode == null ? "" : deptCode.trim();
        return dept.isEmpty() ? "all" : dept;
    }

    private Object normalizeValue(Object v) {
        if (v == null) {
            return "";
        }
        if (v instanceof Boolean || v instanceof Integer || v instanceof Long
                || v instanceof Double || v instanceof Float) {
            return v;
        }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) {
            return "";
        }
        try {
            if (s.contains(".")) {
                return Double.parseDouble(s);
            }
            if (s.matches("-?\\d+")) {
                long n = Long.parseLong(s);
                if (n >= Integer.MIN_VALUE && n <= Integer.MAX_VALUE) {
                    return (int) n;
                }
                return n;
            }
        } catch (NumberFormatException ignored) {
            // keep string
        }
        return s;
    }
}
