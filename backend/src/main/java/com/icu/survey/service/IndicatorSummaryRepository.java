package com.icu.survey.service;

import com.icu.survey.config.MongoConnectionProperties;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 直连 MongoDB 读取质控预聚合指标（icu_monthly_summary），
 * 不依赖 ICU 质控 HTTP 接口。
 *
 * 连接来自 application.yml 的 mongo.*（主库 SmartCare）。
 * 科室 all：与看板 rebuild 相同 —— department 全部干净 code 用逗号拼接作为 dept_code
 * （占位脏行「配置时认真选择正确的科室」等必须过滤，否则拼出的键与 rebuild 的干净键对不上）。
 *
 * 口径防御（与质控侧 summary_defense 一致）：
 * - data_available=false 的行不取数；
 * - ICU-05 只认严格分母分项（denominatorComplete + strictDenominator + ruleVersion），
 *   分子/分母取 formalCompleted/strictDenominator，pending_review 不进正式分母；
 *   分项不全时不填数并标记 strict_unavailable，绝不用旧口径 numerator/denominator 充数；
 * - 分母为 0/缺失时 value 抑制为 null，不可评估不显 0%。
 * 指定科室查不到汇总时返回空，不回退到全部 ICU 的数字冒充本科室。
 */
@Service
public class IndicatorSummaryRepository {

    private static final Logger log = LoggerFactory.getLogger(IndicatorSummaryRepository.class);

    public static final String SUMMARY_COLLECTION = "icu_monthly_summary";
    public static final String DEPARTMENT_COLLECTION = "department";

    private static final Pattern DEPT_CODE_TOKEN = Pattern.compile("[A-Za-z0-9_-]+");
    private static final String[] PLACEHOLDER_MARKERS = {
            "配置时认真选择", "请选择", "占位", "placeholder", "待配置", "未配置科室"
    };
    private static final Set<String> ICU05_CODES = Set.of("ICU-05-1h", "ICU-05-3h", "ICU-05-6h");

    private final MongoTemplate mongoTemplate;
    private final MongoConnectionProperties mongoProps;

    public IndicatorSummaryRepository(
            MongoTemplate mongoTemplate,
            MongoConnectionProperties mongoProps) {
        this.mongoTemplate = mongoTemplate;
        this.mongoProps = mongoProps;
    }

    /** period + dept → indicator code → {numerator, denominator, value[, strict_unavailable]} */
    public Map<String, Map<String, Object>> loadIndicators(String period, String icuUnit) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        try {
            String deptKey = resolveDeptKey(icuUnit);
            if (deptKey == null || deptKey.isEmpty()) {
                log.warn("empty dept key for icuUnit={}", icuUnit);
                return out;
            }
            List<Document> rows = mongoTemplate.getCollection(SUMMARY_COLLECTION)
                    .find(new Document("period", period).append("dept_code", deptKey))
                    .into(new ArrayList<>());
            for (Document row : rows) {
                String code = row.getString("indicator");
                if (code == null || code.isEmpty()) {
                    continue;
                }
                if (Boolean.FALSE.equals(row.get("data_available"))) {
                    continue;
                }
                out.put(code, defendRow(code, row));
            }
            log.info("loaded indicators period={} deptKey={} count={} db={}",
                    period, deptKey, out.size(), mongoProps.getDatabase());
        } catch (Exception e) {
            log.warn("loadIndicators failed: {}", e.getMessage());
        }
        return out;
    }

    /** 预聚合行出口防御：ICU-05 严格分项、零分母 value 抑制。 */
    static Map<String, Object> defendRow(String code, Document row) {
        Map<String, Object> parts = new LinkedHashMap<>();
        Object numerator = row.get("numerator");
        Object denominator = row.get("denominator");
        Object value = row.get("value");
        if (ICU05_CODES.contains(code)) {
            boolean strictComplete = Boolean.TRUE.equals(row.get("denominatorComplete"))
                    && row.get("strictDenominator") != null
                    && row.get("ruleVersion") != null
                    && !String.valueOf(row.get("ruleVersion")).trim().isEmpty();
            if (strictComplete) {
                numerator = row.get("formalCompleted");
                denominator = row.get("strictDenominator");
                value = row.get("formalRate") != null ? row.get("formalRate") : value;
            } else {
                numerator = null;
                denominator = null;
                value = null;
                parts.put("strict_unavailable", true);
            }
        }
        Double den = SurveyAutofillService.asNumber(denominator);
        if (den == null || den == 0 || numerator == null) {
            value = null;
        }
        parts.put("numerator", numerator);
        parts.put("denominator", denominator);
        parts.put("value", value);
        return parts;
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
        List<String> codes = resolveDeptCodes("all");
        return codes.isEmpty() ? "all" : String.join(",", codes);
    }

    /**
     * 科室范围解析为 code 列表：all → department 全部干净 code（保序去重）；
     * 指定科室 → 单元素。all 且 department 无干净 code 时返回空（调用方明示未知，不猜）。
     */
    public List<String> resolveDeptCodes(String icuUnit) {
        String unit = icuUnit == null || icuUnit.trim().isEmpty() ? "all" : icuUnit.trim();
        if (!"all".equalsIgnoreCase(unit)) {
            return List.of(unit);
        }
        try {
            List<Document> docs = mongoTemplate.getCollection(DEPARTMENT_COLLECTION)
                    .find(new Document())
                    .projection(new Document("code", 1).append("_id", 0))
                    .into(new ArrayList<>());
            List<Object> raw = new ArrayList<>();
            for (Document d : docs) {
                raw.add(d.get("code"));
            }
            return cleanDeptCodes(raw);
        } catch (Exception e) {
            log.warn("resolveDeptCodes all failed: {}", e.getMessage());
            return List.of();
        }
    }

    /** 过滤脏科室编码（占位串/非编码形态）、去重保序；与质控侧 clean_dept_codes 同口径。 */
    public static List<String> cleanDeptCodes(List<Object> values) {
        Set<String> seen = new LinkedHashSet<>();
        List<String> out = new ArrayList<>();
        if (values == null) {
            return out;
        }
        for (Object value : values) {
            if (!(value instanceof String)) {
                continue;
            }
            String code = ((String) value).trim();
            if (code.isEmpty() || isDirtyDeptCode(code) || !seen.add(code)) {
                continue;
            }
            out.add(code);
        }
        return out;
    }

    public static boolean isDirtyDeptCode(String value) {
        if (value == null || value.trim().isEmpty()) {
            return false;
        }
        String raw = value.trim();
        for (String marker : PLACEHOLDER_MARKERS) {
            if (raw.contains(marker)) {
                return true;
            }
        }
        for (String token : raw.split(",")) {
            if (!DEPT_CODE_TOKEN.matcher(token.trim()).matches()) {
                return true;
            }
        }
        return false;
    }
}
