package com.icu.survey.service;

import com.icu.survey.config.MongoConnectionProperties;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 直连 MongoDB 读取质控预聚合指标（icu_monthly_summary），
 * 不依赖 ICU 质控 HTTP 接口。
 *
 * 连接来自 application.yml 的 mongo.*（主库 SmartCare）。
 * 科室 all：与看板 rebuild 相同 —— department 全部 code 用逗号拼接作为 dept_code。
 */
@Service
public class IndicatorSummaryRepository {

    private static final Logger log = LoggerFactory.getLogger(IndicatorSummaryRepository.class);

    public static final String SUMMARY_COLLECTION = "icu_monthly_summary";
    public static final String DEPARTMENT_COLLECTION = "department";

    private final MongoTemplate mongoTemplate;
    private final MongoConnectionProperties mongoProps;

    public IndicatorSummaryRepository(
            MongoTemplate mongoTemplate,
            MongoConnectionProperties mongoProps) {
        this.mongoTemplate = mongoTemplate;
        this.mongoProps = mongoProps;
    }

    /** period + dept → indicator code → {numerator, denominator} */
    public Map<String, Map<String, Object>> loadIndicators(String period, String icuUnit) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        try {
            String deptKey = resolveDeptKey(icuUnit);
            if (deptKey == null || deptKey.isEmpty()) {
                log.warn("empty dept key for icuUnit={}", icuUnit);
                return out;
            }
            Query query = new Query(Criteria.where("period").is(period)
                    .and("dept_code").is(deptKey));
            List<Document> rows = mongoTemplate.getCollection(SUMMARY_COLLECTION)
                    .find(query.getQueryObject())
                    .into(new ArrayList<>());
            if (rows.isEmpty() && !"all".equals(icuUnit)) {
                String allKey = resolveDeptKey("all");
                if (allKey != null && !allKey.equals(deptKey)) {
                    rows = mongoTemplate.getCollection(SUMMARY_COLLECTION)
                            .find(new Document("period", period).append("dept_code", allKey))
                            .into(new ArrayList<>());
                }
            }
            for (Document row : rows) {
                String code = row.getString("indicator");
                if (code == null || code.isEmpty()) {
                    continue;
                }
                Map<String, Object> parts = new LinkedHashMap<>();
                parts.put("numerator", row.get("numerator"));
                parts.put("denominator", row.get("denominator"));
                parts.put("value", row.get("value"));
                out.put(code, parts);
            }
            log.info("loaded indicators period={} deptKey={} count={} db={}",
                    period, deptKey, out.size(), getDatabaseName());
        } catch (Exception e) {
            log.warn("loadIndicators failed: {}", e.getMessage());
        }
        return out;
    }

    public String resolveDeptKey(String icuUnit) {
        String unit = icuUnit == null || icuUnit.trim().isEmpty() ? "all" : icuUnit.trim();
        if (!"all".equalsIgnoreCase(unit)) {
            try {
                Document byCode = mongoTemplate.getCollection(DEPARTMENT_COLLECTION)
                        .find(new Document("code", unit)).first();
                if (byCode != null) {
                    return unit;
                }
                Document byName = mongoTemplate.getCollection(DEPARTMENT_COLLECTION)
                        .find(new Document("name", unit)).first();
                if (byName != null) {
                    Object code = byName.get("code");
                    return code == null ? unit : String.valueOf(code);
                }
            } catch (Exception e) {
                log.warn("resolveDeptKey lookup failed: {}", e.getMessage());
            }
            return unit;
        }

        try {
            List<Document> docs = mongoTemplate.getCollection(DEPARTMENT_COLLECTION)
                    .find(new Document())
                    .projection(new Document("code", 1).append("name", 1)
                            .append("shortName", 1).append("_id", 0))
                    .into(new ArrayList<>());
            List<String> codes = new ArrayList<>();
            for (Document d : docs) {
                Object c = d.get("code");
                if (c != null && !String.valueOf(c).trim().isEmpty()) {
                    codes.add(String.valueOf(c).trim());
                }
            }
            if (!codes.isEmpty()) {
                return String.join(",", codes);
            }
        } catch (Exception e) {
            log.warn("resolveDeptKey all failed: {}", e.getMessage());
        }
        return "all";
    }

    public List<Map<String, Object>> listDepartments() {
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            List<Document> docs = mongoTemplate.getCollection(DEPARTMENT_COLLECTION)
                    .find(new Document())
                    .into(new ArrayList<>());
            for (Document d : docs) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", d.get("code"));
                m.put("name", d.get("name"));
                m.put("shortName", d.get("shortName"));
                list.add(m);
            }
        } catch (Exception e) {
            log.warn("listDepartments failed: {}", e.getMessage());
        }
        return list;
    }

    public String getDatabaseName() {
        return mongoProps.getDatabase();
    }

    /** DataCenter 第二库名（VI_ICU_EXAM* / VI_ICU_ZYBR），当前配置保留，按需启用 */
    public String getCenterDatabaseName() {
        return mongoProps.getCenter() == null ? "DataCenter" : mongoProps.getCenter().getDatabase();
    }
}
