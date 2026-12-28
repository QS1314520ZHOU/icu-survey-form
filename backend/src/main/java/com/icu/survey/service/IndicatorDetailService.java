package com.icu.survey.service;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOptions;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 指标明细与算法配置。
 *
 * 流程（按业务要求）：按纳入条件检索具体病人 → 人工确认纳入/排除 → 计数。
 * 算法条件可改：参数存 Mongo，版本递增，保存快照时带算法版本留痕。
 *
 * 病人清单直连 SmartCare（patient 在科队列 + score APACHEⅡ），目前支持 ICU-04；
 * 其余指标返回 note 说明清单逻辑暂未实现，不编造病人。
 */
@Service
public class IndicatorDetailService {

    private static final Logger log = LoggerFactory.getLogger(IndicatorDetailService.class);
    public static final String ALGORITHM_COLLECTION = "icu_survey_indicator_algorithm";
    public static final String SNAPSHOT_COLLECTION = "icu_survey_indicator_snapshot";

    private final MongoTemplate mongoTemplate;
    private final IndicatorSummaryRepository summaryRepository;

    public IndicatorDetailService(MongoTemplate mongoTemplate,
                                  IndicatorSummaryRepository summaryRepository) {
        this.mongoTemplate = mongoTemplate;
        this.summaryRepository = summaryRepository;
    }

    /** 指标定义：名称、纳入条件说明、可调算法参数 */
    public static final Map<String, Definition> DEFINITIONS = buildDefinitions();

    public Map<String, Object> detail(String indicator, String period, String deptCode, String part) {
        Definition def = DEFINITIONS.get(indicator);
        if (def == null) {
            throw new IllegalArgumentException("未知指标: " + indicator);
        }
        String dept = deptCode == null || deptCode.trim().isEmpty() ? "all" : deptCode.trim();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("indicator", indicator);
        out.put("name", def.name);
        out.put("condition", def.condition);
        out.put("period", period);
        out.put("dept_code", dept);
        out.put("params", paramViews(def));
        Map<String, Object> algorithm = loadAlgorithm(def);
        out.put("algorithm", algorithm);

        Map<String, Object> summary = summaryRepository.loadIndicators(period, dept).get(indicator);
        Map<String, Object> summaryView = new LinkedHashMap<>();
        summaryView.put("numerator", summary == null ? null : summary.get("numerator"));
        summaryView.put("denominator", summary == null ? null : summary.get("denominator"));
        summaryView.put("value", summary == null ? null : summary.get("value"));
        out.put("summary", summaryView);

        List<Map<String, Object>> patients;
        boolean configured = true;
        String note = null;
        try {
            patients = loadPatients(indicator, part, period, apacheThreshold(algorithm));
            if (patients == null) {
                patients = new ArrayList<>();
                note = "该指标的病人清单暂未实现，目前支持「同期ICU收治」清单。";
            }
        } catch (Exception e) {
            log.warn("loadPatients failed indicator={} : {}", indicator, e.getMessage());
            patients = new ArrayList<>();
            configured = false;
            note = "暂未接入患者明细，当前仅显示分子/分母汇总结果。";
        }
        out.put("patients", patients);
        out.put("patient_source_configured", configured);
        out.put("patient_list_needed", patientListNeeded(indicator));
        if (note != null) {
            out.put("note", note);
        }
        out.put("snapshot", loadSnapshot(indicator, dept, period));
        return out;
    }

    /** 保存算法参数：版本递增，旧版本不覆盖留痕由快照引用版本号 */
    public Map<String, Object> saveAlgorithm(String indicator, Map<String, Object> params,
                                             String updatedBy) {
        Definition def = DEFINITIONS.get(indicator);
        if (def == null) {
            throw new IllegalArgumentException("未知指标: " + indicator);
        }
        Map<String, Object> clean = new LinkedHashMap<>();
        if (params != null) {
            for (Param p : def.params) {
                Object v = params.get(p.key);
                if (v == null) {
                    continue;
                }
                Double num = SurveyAutofillService.asNumber(v);
                if (num == null) {
                    throw new IllegalArgumentException("参数 " + p.label + " 须为数值");
                }
                clean.put(p.key, SurveyAutofillService.asIntIfWhole(num));
            }
        }
        int version = 1;
        try {
            Document existing = mongoTemplate.getCollection(ALGORITHM_COLLECTION)
                    .find(Filters.eq("_id", indicator)).first();
            if (existing != null && existing.get("version") instanceof Number) {
                version = ((Number) existing.get("version")).intValue() + 1;
            }
            Document doc = new Document();
            doc.put("_id", indicator);
            doc.put("indicator", indicator);
            doc.put("params", new Document(clean));
            doc.put("version", version);
            doc.put("updated_by", updatedBy == null ? "" : updatedBy.trim());
            doc.put("updated_at", Date.from(Instant.now()));
            mongoTemplate.getCollection(ALGORITHM_COLLECTION).replaceOne(
                    Filters.eq("_id", indicator), doc, new ReplaceOptions().upsert(true));
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.warn("saveAlgorithm failed: {}", e.getMessage());
            throw new IllegalStateException("算法保存失败: " + e.getMessage(), e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("indicator", indicator);
        out.put("params", clean);
        out.put("version", version);
        return out;
    }

    /** 确认纳入快照：月份 + 算法版本 + 纳入/排除清单，计数以纳入人数为准 */
    public Map<String, Object> confirm(String indicator, String period, String deptCode,
                                       int algorithmVersion, List<Object> included,
                                       List<Object> excluded, String updatedBy) {
        if (!DEFINITIONS.containsKey(indicator)) {
            throw new IllegalArgumentException("未知指标: " + indicator);
        }
        String dept = deptCode == null || deptCode.trim().isEmpty() ? "all" : deptCode.trim();
        List<Object> inc = included == null ? new ArrayList<>() : included;
        List<Object> exc = excluded == null ? new ArrayList<>() : excluded;
        String id = indicator + "|" + dept + "|" + period;
        try {
            Document doc = new Document();
            doc.put("_id", id);
            doc.put("indicator", indicator);
            doc.put("dept_code", dept);
            doc.put("period", period);
            doc.put("algorithm_version", algorithmVersion);
            doc.put("included", inc);
            doc.put("excluded", exc);
            doc.put("count", inc.size());
            doc.put("updated_by", updatedBy == null ? "" : updatedBy.trim());
            doc.put("updated_at", Date.from(Instant.now()));
            mongoTemplate.getCollection(SNAPSHOT_COLLECTION).replaceOne(
                    Filters.eq("_id", id), doc, new ReplaceOptions().upsert(true));
        } catch (Exception e) {
            log.warn("confirm snapshot failed: {}", e.getMessage());
            throw new IllegalStateException("纳入确认保存失败: " + e.getMessage(), e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("indicator", indicator);
        out.put("period", period);
        out.put("dept_code", dept);
        out.put("algorithm_version", algorithmVersion);
        out.put("count", inc.size());
        return out;
    }

    /** 资源类指标（床日、医师数、护士数）不对应病人队列，不展示病人清单 */
    private boolean patientListNeeded(String indicator) {
        return !"ICU-01".equals(indicator) && !"ICU-02".equals(indicator) && !"ICU-03".equals(indicator);
    }

    /**
     * 病人清单：直连 SmartCare（patient + score），与看板同口径。
     *
     * @return 病人列表（每行 id/name/bed/visit_no/hit_reason）；null = 该指标清单逻辑暂未实现
     */
    private List<Map<String, Object>> loadPatients(String indicator, String part, String period, double apacheThreshold) {
        if (!"ICU-04".equals(indicator)) {
            return null;
        }
        Date start = periodStart(period);
        Date end = periodEnd(period);

        // 分母队列：统计期内在科患者（入出科时间与统计期有交集、排除 invalid），与看板一致
        Document filter = new Document("status", new Document("$ne", "invalid"))
                .append("icuAdmissionTime", new Document("$lte", end))
                .append("$or", java.util.Arrays.asList(
                        new Document("icuDischargeTime", null),
                        new Document("icuDischargeTime", new Document("$gte", start))));
        List<Document> stays = mongoTemplate.getCollection("patient")
                .find(filter)
                .projection(new Document("name", 1).append("hisBed", 1).append("mrn", 1)
                        .append("icuAdmissionTime", 1).append("icuDischargeTime", 1))
                .into(new ArrayList<>());
        if (stays.isEmpty()) {
            return new ArrayList<>();
        }

        List<Document> cohort = stays;
        if ("numerator".equals(part)) {
            cohort = apacheHighPatients(stays, start, end, apacheThreshold);
        }

        // 人数口径：按 mrn 去重，一人一行
        Map<String, Map<String, Object>> dedup = new LinkedHashMap<>();
        for (Document d : cohort) {
            String key = stringValue(d.get("mrn"));
            if (key.isEmpty()) {
                key = stringValue(d.get("_id"));
            }
            if (key.isEmpty() || dedup.containsKey(key)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", stringValue(d.get("_id")));
            row.put("name", d.getString("name"));
            row.put("bed", d.get("hisBed") == null ? "" : String.valueOf(d.get("hisBed")));
            row.put("visit_no", stringValue(d.get("mrn")));
            row.put("hit_reason", hitReason(d, part));
            dedup.put(key, row);
        }
        return new ArrayList<>(dedup.values());
    }

    /** 分子：分母队列中期内首次 APACHEⅡ 达到算法阈值（默认 15，可在抽屉改）的患者（score 表），返回其在科记录 */
    private List<Document> apacheHighPatients(List<Document> stays, Date start, Date end, double apacheThreshold) {
        List<String> pids = new ArrayList<>();
        Map<String, Document> byPid = new LinkedHashMap<>();
        for (Document d : stays) {
            String hex = stringValue(d.get("_id"));
            pids.add(hex);
            byPid.put(hex, d);
        }
        List<Document> pipeline = new ArrayList<>();
        pipeline.add(new Document("$match", new Document("pid", new Document("$in", pids))
                .append("scoreType", "apacheII")
                .append("valid", true)
                .append("time", new Document("$gte", start).append("$lte", end))));
        pipeline.add(new Document("$sort", new Document("time", 1)));
        pipeline.add(new Document("$group", new Document("_id", "$pid")
                .append("total", new Document("$first", "$total"))
                .append("score_time", new Document("$first", "$time"))));
        pipeline.add(new Document("$match", new Document("total", new Document("$gte", apacheThreshold))));

        List<Document> out = new ArrayList<>();
        try (com.mongodb.client.MongoCursor<Document> cursor =
                     mongoTemplate.getCollection("score").aggregate(pipeline).iterator()) {
            while (cursor.hasNext()) {
                Document s = cursor.next();
                Document stay = byPid.get(String.valueOf(s.get("_id")));
                if (stay != null) {
                    Document copy = new Document(stay);
                    copy.put("apache_total", s.get("total"));
                    out.add(copy);
                }
            }
        }
        return out;
    }

    private String hitReason(Document d, String part) {
        if ("numerator".equals(part)) {
            Object total = d.get("apache_total");
            return "首次APACHEⅡ " + (total == null ? "?" : total) + " 分";
        }
        Date admit = d.getDate("icuAdmissionTime");
        return admit == null ? "期内在科"
                : "期内在科 · 入科 " + new java.text.SimpleDateFormat("yyyy-MM-dd").format(admit);
    }

    private static Date periodStart(String period) {
        java.time.YearMonth ym = java.time.YearMonth.parse(period);
        return Date.from(ym.atDay(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant());
    }

    private static Date periodEnd(String period) {
        java.time.YearMonth ym = java.time.YearMonth.parse(period);
        return Date.from(ym.atEndOfMonth()
                .atTime(java.time.LocalTime.of(23, 59, 59))
                .atZone(java.time.ZoneOffset.UTC).toInstant());
    }

    private static String stringValue(Object v) {
        if (v == null) {
            return "";
        }
        if (v instanceof org.bson.types.ObjectId) {
            return ((org.bson.types.ObjectId) v).toHexString();
        }
        return String.valueOf(v);
    }

    /** 算法参数里的 APACHEⅡ 阈值；缺失或非数值时回退默认 15，清单查询必须与抽屉所改参数一致 */
    public static double apacheThreshold(Map<String, Object> algorithm) {
        if (algorithm != null && algorithm.get("params") instanceof Map) {
            Object v = ((Map<?, ?>) algorithm.get("params")).get("apacheThreshold");
            Double num = SurveyAutofillService.asNumber(v);
            if (num != null) {
                return num;
            }
        }
        return 15;
    }

    private Map<String, Object> loadAlgorithm(Definition def) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (Param p : def.params) {
            values.put(p.key, p.defaultValue);
        }
        int version = 0;
        try {
            Document doc = mongoTemplate.getCollection(ALGORITHM_COLLECTION)
                    .find(Filters.eq("_id", def.code)).first();
            if (doc != null) {
                Object raw = doc.get("params");
                if (raw instanceof Map) {
                    for (Param p : def.params) {
                        Object v = ((Map<?, ?>) raw).get(p.key);
                        if (v != null) {
                            values.put(p.key, v);
                        }
                    }
                }
                if (doc.get("version") instanceof Number) {
                    version = ((Number) doc.get("version")).intValue();
                }
            }
        } catch (Exception e) {
            log.warn("loadAlgorithm failed: {}", e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("params", values);
        out.put("version", version);
        return out;
    }

    private Map<String, Object> loadSnapshot(String indicator, String dept, String period) {
        try {
            Document doc = mongoTemplate.getCollection(SNAPSHOT_COLLECTION)
                    .find(Filters.eq("_id", indicator + "|" + dept + "|" + period)).first();
            if (doc == null) {
                return null;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("algorithm_version", doc.get("algorithm_version"));
            out.put("included", doc.get("included"));
            out.put("excluded", doc.get("excluded"));
            out.put("count", doc.get("count"));
            return out;
        } catch (Exception e) {
            log.warn("loadSnapshot failed: {}", e.getMessage());
            return null;
        }
    }

    private List<Map<String, Object>> paramViews(Definition def) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Param p : def.params) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", p.key);
            m.put("label", p.label);
            m.put("unit", p.unit);
            m.put("default", p.defaultValue);
            out.add(m);
        }
        return out;
    }

    public static final class Param {
        public final String key;
        public final String label;
        public final String unit;
        public final Object defaultValue;

        Param(String key, String label, String unit, Object defaultValue) {
            this.key = key;
            this.label = label;
            this.unit = unit;
            this.defaultValue = defaultValue;
        }
    }

    public static final class Definition {
        public final String code;
        public final String name;
        public final String condition;
        public final List<Param> params;

        Definition(String code, String name, String condition, List<Param> params) {
            this.code = code;
            this.name = name;
            this.condition = condition;
            this.params = params;
        }
    }

    private static Param param(String key, String label, String unit, Object def) {
        return new Param(key, label, unit, def);
    }

    private static Definition def(String code, String name, String condition, Param... params) {
        List<Param> list = new ArrayList<>();
        java.util.Collections.addAll(list, params);
        return new Definition(code, name, condition, list);
    }

    private static Map<String, Definition> buildDefinitions() {
        Map<String, Definition> m = new LinkedHashMap<>();
        m.put("ICU-01", def("ICU-01", "ICU 床位使用率",
                "分子=当月实际占用床日；分母=实际开放床日"));
        m.put("ICU-02", def("ICU-02", "ICU 医师人数",
                "当月 ICU 在岗医师数"));
        m.put("ICU-03", def("ICU-03", "ICU 护士人数",
                "当月 ICU 在岗护士数"));
        m.put("ICU-04", def("ICU-04", "APACHEⅡ评分≥15 分患者收治率",
                "分母=同期 ICU 收治总人数；分子=其中 APACHEⅡ评分达到阈值的患者",
                param("apacheThreshold", "APACHEⅡ阈值", "分", 15)));
        m.put("ICU-05-1h", def("ICU-05-1h", "感染性休克 1h 集束化治疗完成率",
                "分母=感染性休克总人数；分子=确诊后时窗内完成集束化治疗的人数",
                param("windowHours", "完成时窗", "小时", 1)));
        m.put("ICU-05-3h", def("ICU-05-3h", "感染性休克 3h 集束化治疗完成率",
                "分母=感染性休克总人数；分子=确诊后时窗内完成集束化治疗的人数",
                param("windowHours", "完成时窗", "小时", 3)));
        m.put("ICU-05-6h", def("ICU-05-6h", "感染性休克 6h 集束化治疗完成率",
                "分母=感染性休克总人数；分子=确诊后时窗内完成集束化治疗的人数",
                param("windowHours", "完成时窗", "小时", 6)));
        m.put("ICU-06", def("ICU-06", "抗菌药物治疗前病原学送检率",
                "分母=使用抗菌药物的 ICU 患者；分子=用药前已送病原学检验的人数"));
        m.put("ICU-07", def("ICU-07", "深静脉血栓（DVT）预防率",
                "分子=接受 DVT 预防（药物/机械/滤器）的 ICU 患者数"));
        m.put("ICU-08", def("ICU-08", "ARDS 俯卧位通气实施率",
                "分母=中重度 ARDS 患者；分子=实施俯卧位通气的人数"));
        m.put("ICU-09", def("ICU-09", "镇痛评估率",
                "分子=完成镇痛评估的 ICU 患者数"));
        m.put("ICU-10", def("ICU-10", "镇静评估率",
                "分子=完成镇静评估的 ICU 患者数"));
        m.put("ICU-11", def("ICU-11", "ICU 患者标准化病死指数",
                "分子=ICU 死亡人数；分母按预计病死率折算"));
        m.put("ICU-12", def("ICU-12", "非计划气管插管拔管率",
                "分母=气管插管拔管总例数；分子=非计划拔管例数"));
        m.put("ICU-13", def("ICU-13", "气管插管拔管后 48h 内再插管率",
                "分子=拔管后时窗内再插管例数",
                param("windowHours", "再插管时窗", "小时", 48)));
        m.put("ICU-14", def("ICU-14", "非计划转入 ICU 率",
                "分母=转入 ICU 手术患者总数；分子=非计划转入例数"));
        m.put("ICU-15", def("ICU-15", "转出 ICU 后 48h 内重返率",
                "分母=转出 ICU 总数；分子=转出后时窗内重返例数",
                param("windowHours", "重返时窗", "小时", 48)));
        m.put("ICU-16", def("ICU-16", "呼吸机相关性肺炎（VAP）发病率",
                "分母=有创机械通气天数；分子=VAP 新发例数"));
        m.put("ICU-17", def("ICU-17", "血管内导管相关血流感染发病率",
                "分母=血管内导管留置天数；分子=导管相关血流感染新发例数"));
        m.put("ICU-18", def("ICU-18", "急性脑损伤意识评估率",
                "分母=急性脑损伤患者总数；分子=完成意识评估的人数"));
        m.put("ICU-19", def("ICU-19", "48h 内肠内营养（EN）启动率",
                "分母=ICU 住院超过时窗的患者；分子=时窗内启动 EN 的人数",
                param("windowHours", "启动时窗", "小时", 48)));
        return m;
    }
}
