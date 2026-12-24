package com.icu.survey.service;

import com.icu.survey.model.AutofillResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 调查表自动填充 —— 仅直连 MongoDB（icu_monthly_summary），不调用质控 HTTP。
 *
 * 数据源：
 *   SmartCare.icu_monthly_summary  指标分子/分母（与看板预聚合同表）
 *   SmartCare.department           科室列表（all 拼接 dept_key）
 *
 * values 缺省为空 = 系统无明细拆分，由人工填写；不编造。
 */
@Service
public class SurveyAutofillService {

    private static final Logger log = LoggerFactory.getLogger(SurveyAutofillService.class);

    /** 调查表字段 → 指标 code + 分子/分母 */
    public static final Map<String, IndicatorRef> FIELD_MAP = buildFieldMap();

    public static final Map<String, String> STATIC_NOTES = buildStaticNotes();

    private final IndicatorSummaryRepository repository;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public SurveyAutofillService(IndicatorSummaryRepository repository) {
        this.repository = repository;
    }

    public AutofillResult autofill(String period, String icuUnit, boolean nocache) {
        String unit = (icuUnit == null || icuUnit.trim().isEmpty()) ? "all" : icuUnit.trim();
        String cacheKey = period + "|" + unit;
        if (nocache) {
            cache.remove(cacheKey);
        } else {
            CacheEntry hit = cache.get(cacheKey);
            if (hit != null && !hit.isExpired()) {
                AutofillResult copy = copyResult(hit.result);
                copy.setCached(true);
                return copy;
            }
        }

        Map<String, Map<String, Object>> indicators = repository.loadIndicators(period, unit);

        Map<String, Object> values = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();

        for (Map.Entry<String, IndicatorRef> e : FIELD_MAP.entrySet()) {
            String code = e.getKey();
            IndicatorRef ref = e.getValue();
            Map<String, Object> row = indicators.get(ref.indicatorCode);
            if (row == null) {
                continue;
            }
            Object raw = row.get(ref.part);
            Double num = asNumber(raw);
            if (num != null) {
                put(values, sources, code, num,
                        "indicator:" + ref.indicatorCode + ":" + ref.part);
            }
        }

        // S1 固定
        if (!values.containsKey("P01.S1.I001")) {
            put(values, sources, "P01.S1.I001", "是", "default");
        }

        boolean hasData = !indicators.isEmpty();
        Map<String, String> notes = new LinkedHashMap<>(STATIC_NOTES);
        // 仅汇总、无明细拆分的字段
        notes.putIfAbsent("P01.S2.I016", "微生物/G·GM 拆分需明细，汇总表仅有 ICU-06 总送检，未自动填");
        notes.putIfAbsent("P01.S2.I017", "微生物/G·GM 拆分需明细，汇总表仅有 ICU-06 总送检，未自动填");
        notes.putIfAbsent("P01.S2.I019", "药物/机械/滤器分项需明细，汇总表仅有 ICU-07 总预防数");
        notes.putIfAbsent("P01.S2.I020", "药物/机械/滤器分项需明细，汇总表仅有 ICU-07 总预防数");
        notes.putIfAbsent("P01.S2.I021", "药物/机械/滤器分项需明细，汇总表仅有 ICU-07 总预防数");
        notes.putIfAbsent("P01.S3.I006", "年龄分层需患者明细，汇总表无此拆分");
        notes.putIfAbsent("P01.S3.I007", "年龄分层需患者明细，汇总表无此拆分");
        notes.putIfAbsent("P01.S3.I008", "年龄分层需患者明细，汇总表无此拆分");
        notes.putIfAbsent("P01.S4.I002", "ARDS 人口学分层需患者明细，汇总表无此拆分");
        notes.putIfAbsent("P01.S2.I036", "预计病死率需 APACHE 明细，汇总表仅有 ICU-11 SMR");

        AutofillResult result = new AutofillResult();
        result.setPeriod(period);
        result.setIcuUnit(unit);
        result.setHasData(hasData);
        result.setReportHasData(hasData);
        result.setValues(values);
        result.setSources(sources);
        result.setNotes(notes);
        result.setCached(false);

        cache.put(cacheKey, new CacheEntry(result, System.currentTimeMillis()));
        pruneCache();
        return result;
    }

    private void put(Map<String, Object> values, Map<String, String> sources,
                     String code, Object val, String src) {
        if (val == null) {
            return;
        }
        if (val instanceof String && ((String) val).trim().isEmpty()) {
            return;
        }
        values.put(code, asIntIfWhole(val));
        sources.put(code, src);
    }

    public static Object asIntIfWhole(Object v) {
        if (v == null || v instanceof Boolean || v instanceof String) {
            return v;
        }
        double num;
        if (v instanceof Number) {
            num = ((Number) v).doubleValue();
        } else {
            try {
                num = Double.parseDouble(String.valueOf(v));
            } catch (NumberFormatException e) {
                return v;
            }
        }
        if (Math.abs(num - Math.round(num)) < 1e-9) {
            long n = Math.round(num);
            if (n >= Integer.MIN_VALUE && n <= Integer.MAX_VALUE) {
                return (int) n;
            }
            return n;
        }
        return num;
    }

    static Double asNumber(Object v) {
        if (v == null || v instanceof Boolean) {
            return null;
        }
        if (v instanceof Number) {
            return ((Number) v).doubleValue();
        }
        try {
            String s = String.valueOf(v).trim();
            if (s.isEmpty()) {
                return null;
            }
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private AutofillResult copyResult(AutofillResult src) {
        AutofillResult r = new AutofillResult();
        r.setPeriod(src.getPeriod());
        r.setIcuUnit(src.getIcuUnit());
        r.setHasData(src.isHasData());
        r.setReportHasData(src.isReportHasData());
        r.setCached(true);
        r.setValues(src.getValues() == null ? new LinkedHashMap<>() : new LinkedHashMap<>(src.getValues()));
        r.setSources(src.getSources() == null ? new LinkedHashMap<>() : new LinkedHashMap<>(src.getSources()));
        r.setNotes(src.getNotes() == null ? new LinkedHashMap<>() : new LinkedHashMap<>(src.getNotes()));
        return r;
    }

    private void pruneCache() {
        if (cache.size() <= 64) {
            return;
        }
        long now = System.currentTimeMillis();
        cache.entrySet().removeIf(e -> e.getValue().isExpiredAt(now));
        if (cache.size() > 64) {
            cache.clear();
        }
    }

    private static Map<String, IndicatorRef> buildFieldMap() {
        Map<String, IndicatorRef> m = new LinkedHashMap<>();
        // S2 综合
        m.put("P01.S2.I001", IndicatorRef.of("ICU-04", "denominator")); // 同期 ICU 收治总人数
        m.put("P01.S2.I003", IndicatorRef.of("ICU-01", "numerator"));   // 实际占用床日
        m.put("P01.S2.I004", IndicatorRef.of("ICU-01", "denominator")); // 实际开放床日
        m.put("P01.S2.I005", IndicatorRef.of("ICU-02", "numerator"));   // 医师数
        m.put("P01.S2.I006", IndicatorRef.of("ICU-03", "numerator"));   // 护士数
        m.put("P01.S2.I007", IndicatorRef.of("ICU-04", "numerator"));   // APACHEⅡ≥15
        m.put("P01.S2.I008", IndicatorRef.of("ICU-05-1h", "numerator"));
        m.put("P01.S2.I009", IndicatorRef.of("ICU-05-3h", "numerator"));
        m.put("P01.S2.I010", IndicatorRef.of("ICU-05-6h", "numerator"));
        m.put("P01.S2.I011", IndicatorRef.of("ICU-05-1h", "denominator")); // 感染性休克总人数
        m.put("P01.S2.I013", IndicatorRef.of("ICU-06", "denominator")); // 抗菌治疗 ICU 患者
        m.put("P01.S2.I015", IndicatorRef.of("ICU-06", "numerator"));   // 用药前病原学送检 ICU
        m.put("P01.S2.I018", IndicatorRef.of("ICU-07", "numerator"));   // DVT 预防总人数
        m.put("P01.S2.I030", IndicatorRef.of("ICU-09", "numerator"));   // 镇痛评估
        m.put("P01.S2.I031", IndicatorRef.of("ICU-10", "numerator"));   // 镇静评估
        m.put("P01.S2.I032", IndicatorRef.of("ICU-18", "numerator"));   // 脑损伤意识评估
        m.put("P01.S2.I033", IndicatorRef.of("ICU-18", "denominator")); // 脑损伤总人数
        m.put("P01.S2.I034", IndicatorRef.of("ICU-19", "numerator"));   // 48h 内 EN
        m.put("P01.S2.I035", IndicatorRef.of("ICU-19", "denominator")); // >48h 患者
        m.put("P01.S2.I037", IndicatorRef.of("ICU-11", "numerator"));   // 死亡人数
        m.put("P01.S2.I038", IndicatorRef.of("ICU-12", "numerator"));   // 非计划拔管
        m.put("P01.S2.I039", IndicatorRef.of("ICU-12", "denominator")); // 拔管总例数
        m.put("P01.S2.I042", IndicatorRef.of("ICU-13", "numerator"));   // 48h 再插管
        m.put("P01.S2.I043", IndicatorRef.of("ICU-12", "denominator")); // 拔管总例数（分母）
        m.put("P01.S2.I044", IndicatorRef.of("ICU-14", "numerator"));   // 非计划转入
        m.put("P01.S2.I045", IndicatorRef.of("ICU-14", "denominator")); // 转入手术总数
        m.put("P01.S2.I046", IndicatorRef.of("ICU-15", "numerator"));   // 48h 重返
        m.put("P01.S2.I047", IndicatorRef.of("ICU-15", "denominator")); // 转出总数
        m.put("P01.S2.I048", IndicatorRef.of("ICU-16", "numerator"));   // VAP 新发
        m.put("P01.S2.I049", IndicatorRef.of("ICU-16", "denominator")); // 有创通气天数
        m.put("P01.S2.I061", IndicatorRef.of("ICU-17", "numerator"));   // 血流感染新发
        m.put("P01.S2.I062", IndicatorRef.of("ICU-17", "denominator")); // 导管天数

        // S4 ARDS
        m.put("P01.S4.I001", IndicatorRef.of("ICU-08", "denominator")); // ARDS 总人数
        m.put("P01.S4.I034", IndicatorRef.of("ICU-08", "denominator")); // 中重度应俯卧位
        m.put("P01.S4.I037", IndicatorRef.of("ICU-08", "numerator"));   // 俯卧位通气人数
        return m;
    }

    private static Map<String, String> buildStaticNotes() {
        Map<String, String> notes = new LinkedHashMap<>();
        notes.put("P01.S2.I012", "全院抗菌药物使用人数无系统数据源，请人工填报");
        notes.put("P01.S2.I014", "全院用药前病原学送检无系统数据源，请人工填报");
        notes.put("P01.S3.I001", "全院脓毒症休克年龄构成无系统数据源，请人工填报");
        notes.put("P01.S3.I002", "全院年龄分层无系统数据源");
        notes.put("P01.S3.I003", "全院年龄分层无系统数据源");
        notes.put("P01.S3.I004", "全院年龄分层无系统数据源");
        notes.put("P01.S4.I020", "肺外严重感染等病因需病案/人工核对");
        notes.put("P01.S4.I026", "病原微生物排名无系统排名数据");
        return notes;
    }

    public static final class IndicatorRef {
        public final String indicatorCode;
        public final String part;

        private IndicatorRef(String indicatorCode, String part) {
            this.indicatorCode = indicatorCode;
            this.part = part;
        }

        public static IndicatorRef of(String indicatorCode, String part) {
            return new IndicatorRef(indicatorCode, part);
        }
    }

    private static final class CacheEntry {
        final AutofillResult result;
        final long createdAt;

        CacheEntry(AutofillResult result, long createdAt) {
            this.result = result;
            this.createdAt = createdAt;
        }

        boolean isExpired() {
            return isExpiredAt(System.currentTimeMillis());
        }

        boolean isExpiredAt(long now) {
            return now - createdAt >= Duration.ofSeconds(300).toMillis();
        }
    }
}
