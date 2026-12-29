package com.icu.survey.service;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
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
import java.util.Set;
import java.util.HashSet;

/**
 * 指标明细与算法配置。
 *
 * 流程（按业务要求）：按纳入条件检索具体病人 → 人工确认纳入/排除 → 计数。
 * 算法条件可改：参数存 Mongo，版本递增，保存快照时带算法版本留痕。
 *
 * 病人清单直连 SmartCare（patient 在科队列 + score APACHEⅡ），目前仅 ICU-04 接通；
 * 其余需清单的指标返回 note 说明暂未实现，不编造病人，其算法参数保存仅留痕、不重算汇总；
 * ICU-01/02/03 为资源类指标，不对应病人队列。
 * 算法参数按指标全局保存（不分科室/月份），改动影响之后所有月份的清单检索；
 * 确认快照按 指标|科室|月份|分子或分母 分开存，分子与分母互不覆盖。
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
        String dept = normalizeDept(deptCode);
        String checkedPart = validatePart(part);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("indicator", indicator);
        out.put("name", def.name);
        out.put("condition", def.condition);
        out.put("period", period);
        out.put("dept_code", dept);
        out.put("part", checkedPart);
        out.put("params", paramViews(def));
        Map<String, Object> algorithm = loadAlgorithm(def);
        out.put("algorithm", algorithm);

        Map<String, Object> summary = summaryRepository.loadIndicators(period, dept).get(indicator);
        Map<String, Object> summaryView = new LinkedHashMap<>();
        summaryView.put("numerator", summary == null ? null : summary.get("numerator"));
        summaryView.put("denominator", summary == null ? null : summary.get("denominator"));
        summaryView.put("value", summary == null ? null : summary.get("value"));
        out.put("summary", summaryView);

        boolean implemented = isPatientListImplemented(indicator);
        boolean needed = patientListNeeded(indicator);
        List<Map<String, Object>> patients = new ArrayList<>();
        boolean configured = implemented;
        String note = null;
        if (implemented) {
            try {
                patients = loadPatients(indicator, checkedPart, period, dept, apacheThreshold(algorithm));
                if (apacheThreshold(algorithm) != 15) {
                    note = "清单已按保存的 APACHEⅡ 阈值检索；上方分子/分母为预聚合汇总（阈值 15 分口径），"
                            + "与清单人数不一致时以确认纳入人数为准。";
                }
            } catch (Exception e) {
                log.warn("loadPatients failed indicator={} : {}", indicator, e.getMessage());
                patients = new ArrayList<>();
                configured = false;
                note = "暂未接入患者明细，当前仅显示分子/分母汇总结果。";
            }
        } else if (needed) {
            note = "该指标的病人清单暂未实现，当前仅显示分子/分母汇总结果，不编造病人；"
                    + "算法参数保存仅留痕，不会重算汇总数。";
        }
        if (summary != null && Boolean.TRUE.equals(summary.get("strict_unavailable"))) {
            String strictNote = "该指标汇总尚未按严格分母重建（待复核病例未排除），分子/分母暂不显示。";
            note = note == null ? strictNote : note + strictNote;
        }
        out.put("patients", patients);
        out.put("patient_source_configured", configured);
        out.put("patient_list_needed", needed);
        out.put("patient_list_implemented", implemented);
        if (note != null) {
            out.put("note", note);
        }
        out.put("snapshot", loadSnapshot(indicator, dept, period, checkedPart));
        return out;
    }

    static String validatePart(String part) {
        String p = part == null || part.trim().isEmpty() ? "denominator" : part.trim();
        if (!"numerator".equals(p) && !"denominator".equals(p)) {
            throw new IllegalArgumentException("part 须为 numerator 或 denominator");
        }
        return p;
    }

    static String normalizeDept(String deptCode) {
        String dept = deptCode == null || deptCode.trim().isEmpty() ? "all" : deptCode.trim();
        if (!"all".equals(dept) && !dept.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("科室编码不合法");
        }
        return dept;
    }

    /** 病人清单已接通的指标（其余不编造） */
    public static boolean isPatientListImplemented(String indicator) {
        return "ICU-04".equals(indicator);
    }

    /** 保存算法参数：与已存参数合并、版本原子递增；参数按指标全局生效（不分科室/月份） */
    public Map<String, Object> saveAlgorithm(String indicator, Map<String, Object> params,
                                             String updatedBy) {
        Definition def = DEFINITIONS.get(indicator);
        if (def == null) {
            throw new IllegalArgumentException("未知指标: " + indicator);
        }
        Map<String, Object> clean = validateAlgorithmParams(def, params);
        int version;
        Map<String, Object> merged = new LinkedHashMap<>();
        try {
            Document existing = mongoTemplate.getCollection(ALGORITHM_COLLECTION)
                    .find(Filters.eq("_id", indicator)).first();
            if (existing != null && existing.get("params") instanceof Map) {
                for (Param param : def.params) {
                    Object v = ((Map<?, ?>) existing.get("params")).get(param.key);
                    if (v != null) {
                        merged.put(param.key, v);
                    }
                }
            }
            merged.putAll(clean);
            Document updated = mongoTemplate.getCollection(ALGORITHM_COLLECTION).findOneAndUpdate(
                    Filters.eq("_id", indicator),
                    Updates.combine(
                            Updates.set("indicator", indicator),
                            Updates.set("params", new Document(merged)),
                            Updates.set("updated_by", updatedBy == null ? "" : updatedBy.trim()),
                            Updates.set("updated_at", Date.from(Instant.now())),
                            Updates.inc("version", 1)),
                    new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
            Object v = updated == null ? null : updated.get("version");
            version = v instanceof Number ? ((Number) v).intValue() : 1;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.warn("saveAlgorithm failed: {}", e.getMessage());
            throw new IllegalStateException("算法保存失败", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("indicator", indicator);
        out.put("params", merged);
        out.put("version", version);
        out.put("patient_list_implemented", isPatientListImplemented(indicator));
        return out;
    }

    /** 算法参数校验：须至少含一个已知参数、为有限数值且在合理范围内，未知键拒绝而非静默忽略 */
    static Map<String, Object> validateAlgorithmParams(Definition def, Map<String, Object> params) {
        if (def.params.isEmpty()) {
            throw new IllegalArgumentException("该指标没有可调算法参数");
        }
        if (params == null || params.isEmpty()) {
            throw new IllegalArgumentException("算法参数不能为空");
        }
        Set<String> known = new HashSet<>();
        for (Param param : def.params) {
            known.add(param.key);
        }
        for (String key : params.keySet()) {
            if (!known.contains(key)) {
                throw new IllegalArgumentException("未知算法参数: " + key);
            }
        }
        Map<String, Object> clean = new LinkedHashMap<>();
        for (Param param : def.params) {
            Object v = params.get(param.key);
            if (v == null) {
                continue;
            }
            Double num = SurveyAutofillService.asNumber(v);
            if (num == null) {
                throw new IllegalArgumentException("参数 " + param.label + " 须为数值");
            }
            if ("apacheThreshold".equals(param.key) && (num < 0 || num > 71)) {
                throw new IllegalArgumentException("参数 " + param.label + " 须在 0–71 分之间");
            }
            if ("windowHours".equals(param.key) && (num <= 0 || num > 720)) {
                throw new IllegalArgumentException("参数 " + param.label + " 须在 0–720 小时之间");
            }
            clean.put(param.key, SurveyAutofillService.asIntIfWhole(num));
        }
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("算法参数不能为空");
        }
        return clean;
    }

    /**
     * 确认纳入快照：月份 + 分子/分母 + 算法版本 + 纳入/排除清单，计数以纳入人数为准。
     * 仅病人清单已接通的指标可确认；纳入/排除须完整覆盖当前清单、互不重叠，
     * 排除必填原因，算法版本须与当前保存版本一致，防止拿旧清单/编造 id 计数。
     */
    public Map<String, Object> confirm(String indicator, String period, String deptCode, String part,
                                       int algorithmVersion, List<Object> included,
                                       List<Object> excluded, String updatedBy) {
        Definition def = DEFINITIONS.get(indicator);
        if (def == null) {
            throw new IllegalArgumentException("未知指标: " + indicator);
        }
        if (!isPatientListImplemented(indicator)) {
            throw new IllegalArgumentException("该指标病人清单暂未实现，不能确认纳入");
        }
        String dept = normalizeDept(deptCode);
        String checkedPart = validatePart(part);
        Map<String, Object> algorithm = loadAlgorithm(def);
        int currentVersion = algorithm.get("version") instanceof Number
                ? ((Number) algorithm.get("version")).intValue() : 0;
        if (algorithmVersion != currentVersion) {
            throw new IllegalArgumentException("算法版本已变更，请重新检索后再确认");
        }
        List<Map<String, Object>> patients;
        try {
            patients = loadPatients(indicator, checkedPart, period, dept, apacheThreshold(algorithm));
        } catch (Exception e) {
            log.warn("confirm loadPatients failed: {}", e.getMessage());
            throw new IllegalStateException("患者清单检索失败", e);
        }
        Set<String> currentIds = new HashSet<>();
        for (Map<String, Object> row : patients) {
            currentIds.add(String.valueOf(row.get("id")));
        }
        ConfirmLists lists = validateConfirmLists(included, excluded, currentIds);
        String id = snapshotId(indicator, dept, period, checkedPart);
        try {
            Document doc = new Document();
            doc.put("_id", id);
            doc.put("indicator", indicator);
            doc.put("dept_code", dept);
            doc.put("period", period);
            doc.put("part", checkedPart);
            doc.put("algorithm_version", algorithmVersion);
            doc.put("included", lists.includedIds);
            List<Document> excludedDocs = new ArrayList<>();
            for (Map<String, Object> ex : lists.excluded) {
                excludedDocs.add(new Document(ex));
            }
            doc.put("excluded", excludedDocs);
            doc.put("count", lists.includedIds.size());
            doc.put("updated_by", updatedBy == null ? "" : updatedBy.trim());
            doc.put("updated_at", Date.from(Instant.now()));
            mongoTemplate.getCollection(SNAPSHOT_COLLECTION).replaceOne(
                    Filters.eq("_id", id), doc, new ReplaceOptions().upsert(true));
        } catch (Exception e) {
            log.warn("confirm snapshot failed: {}", e.getMessage());
            throw new IllegalStateException("纳入确认保存失败", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("indicator", indicator);
        out.put("period", period);
        out.put("dept_code", dept);
        out.put("part", checkedPart);
        out.put("algorithm_version", algorithmVersion);
        out.put("count", lists.includedIds.size());
        return out;
    }

    static String snapshotId(String indicator, String dept, String period, String part) {
        return indicator + "|" + dept + "|" + period + "|" + part;
    }

    static final class ConfirmLists {
        final List<String> includedIds;
        final List<Map<String, Object>> excluded;

        ConfirmLists(List<String> includedIds, List<Map<String, Object>> excluded) {
            this.includedIds = includedIds;
            this.excluded = excluded;
        }
    }

    /** 纳入/排除清单校验：id 须为当前清单内病人、去重、互斥、完整覆盖，排除原因必填 */
    static ConfirmLists validateConfirmLists(List<Object> included, List<Object> excluded,
                                             Set<String> currentIds) {
        List<String> includedIds = new ArrayList<>();
        Set<String> includedSet = new HashSet<>();
        if (included != null) {
            for (Object raw : included) {
                if (!(raw instanceof String) || ((String) raw).trim().isEmpty()) {
                    throw new IllegalArgumentException("纳入清单 id 不合法");
                }
                String id = ((String) raw).trim();
                if (!includedSet.add(id)) {
                    throw new IllegalArgumentException("纳入清单有重复病人");
                }
                includedIds.add(id);
            }
        }
        List<Map<String, Object>> excludedList = new ArrayList<>();
        Set<String> excludedSet = new HashSet<>();
        if (excluded != null) {
            for (Object raw : excluded) {
                if (!(raw instanceof Map)) {
                    throw new IllegalArgumentException("排除清单格式不合法");
                }
                Map<?, ?> ex = (Map<?, ?>) raw;
                Object rawId = ex.get("id");
                Object rawReason = ex.get("reason");
                if (!(rawId instanceof String) || ((String) rawId).trim().isEmpty()) {
                    throw new IllegalArgumentException("排除清单 id 不合法");
                }
                String id = ((String) rawId).trim();
                String reason = rawReason == null ? "" : String.valueOf(rawReason).trim();
                if (reason.isEmpty()) {
                    throw new IllegalArgumentException("排除的病人须填写原因");
                }
                if (reason.length() > 200) {
                    throw new IllegalArgumentException("排除原因过长");
                }
                if (!excludedSet.add(id)) {
                    throw new IllegalArgumentException("排除清单有重复病人");
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", id);
                row.put("reason", reason);
                excludedList.add(row);
            }
        }
        for (String id : includedSet) {
            if (excludedSet.contains(id)) {
                throw new IllegalArgumentException("同一病人不能既纳入又排除");
            }
        }
        Set<String> covered = new HashSet<>(includedSet);
        covered.addAll(excludedSet);
        if (!covered.equals(currentIds)) {
            throw new IllegalArgumentException("清单已变化或不完整，请重新检索后再确认");
        }
        return new ConfirmLists(includedIds, excludedList);
    }

    /** 资源类指标（床日、医师数、护士数）不对应病人队列，不展示病人清单 */
    static boolean patientListNeeded(String indicator) {
        return !"ICU-01".equals(indicator) && !"ICU-02".equals(indicator) && !"ICU-03".equals(indicator);
    }

    /**
     * 病人清单：直连 SmartCare（patient + score），与看板同口径。
     * 队列按科室过滤（all=全部干净科室 code，指定科室只查本科室），
     * 人数口径按 mrn>hisPid>_id 去重，与质控侧 dedup_persons 一致。
     *
     * @return 病人列表（每行 id/name/bed/visit_no/hit_reason）
     */
    private List<Map<String, Object>> loadPatients(String indicator, String part, String period,
                                                   String dept, double apacheThreshold) {
        Date start = periodStart(period);
        Date end = periodEnd(period);

        // 分母队列：统计期内在科患者（入出科时间与统计期有交集、排除 invalid），与看板一致
        Document filter = new Document("status", new Document("$ne", "invalid"))
                .append("icuAdmissionTime", new Document("$lte", end))
                .append("$or", java.util.Arrays.asList(
                        new Document("icuDischargeTime", null),
                        new Document("icuDischargeTime", new Document("$gte", start))));
        List<String> deptCodes = summaryRepository.resolveDeptCodes(dept);
        if (!deptCodes.isEmpty()) {
            filter.append("deptCode", new Document("$in", deptCodes));
        } else if (!"all".equals(dept)) {
            filter.append("deptCode", dept);
        }
        // all 且 department 无干净 code 时无法按科室过滤，队列为全部在科患者（汇总同样无数据）
        List<Document> stays = mongoTemplate.getCollection("patient")
                .find(filter)
                .projection(new Document("name", 1).append("hisBed", 1).append("mrn", 1)
                        .append("hisPid", 1).append("deptCode", 1)
                        .append("icuAdmissionTime", 1).append("icuDischargeTime", 1))
                .sort(Sorts.ascending("icuAdmissionTime"))
                .into(new ArrayList<>());
        if (stays.isEmpty()) {
            return new ArrayList<>();
        }

        List<Document> cohort = stays;
        if ("numerator".equals(part)) {
            cohort = apacheHighPatients(stays, start, end, apacheThreshold);
        }

        // 人数口径：同一患者多条在科记录只保留一条（分母取最早入科，分子取最早达标评分）
        Map<String, Document> best = new LinkedHashMap<>();
        for (Document d : cohort) {
            String key = personKey(d);
            Document cur = best.get(key);
            if (cur == null || cohortTime(d, part).before(cohortTime(cur, part))) {
                best.put(key, d);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document d : best.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", stringValue(d.get("_id")));
            row.put("name", d.getString("name"));
            row.put("bed", d.get("hisBed") == null ? "" : String.valueOf(d.get("hisBed")));
            row.put("visit_no", stringValue(d.get("mrn")));
            row.put("hit_reason", hitReason(d, part));
            out.add(row);
        }
        return out;
    }

    /** 人数去重键：mrn 优先，其次 hisPid，最后记录 id；全空时不合并不同患者 */
    static String personKey(Document d) {
        for (String field : new String[]{"mrn", "hisPid", "_id"}) {
            String v = stringValue(d.get(field)).trim();
            if (!v.isEmpty()) {
                return v;
            }
        }
        return "unkeyed:" + System.identityHashCode(d);
    }

    private static Date cohortTime(Document d, String part) {
        Object v = "numerator".equals(part) ? d.get("apache_time") : d.get("icuAdmissionTime");
        return v instanceof Date ? (Date) v : new Date(Long.MAX_VALUE);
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
                Document score = cursor.next();
                Document stay = byPid.get(String.valueOf(score.get("_id")));
                if (stay != null) {
                    Document copy = new Document(stay);
                    copy.put("apache_total", score.get("total"));
                    copy.put("apache_time", score.get("score_time"));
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
        if (admit == null) {
            return "期内在科";
        }
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy-MM-dd");
        fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return "期内在科 · 入科 " + fmt.format(admit);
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
            if (num != null && num >= 0 && num <= 71) {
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
            throw new IllegalStateException("算法参数读取失败", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("params", values);
        out.put("version", version);
        return out;
    }

    private Map<String, Object> loadSnapshot(String indicator, String dept, String period, String part) {
        try {
            // 快照按分子/分母分开存；旧版不分 part 的快照口径不明，不再套用到任一侧
            Document doc = mongoTemplate.getCollection(SNAPSHOT_COLLECTION)
                    .find(Filters.eq("_id", snapshotId(indicator, dept, period, part))).first();
            if (doc == null) {
                return null;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("algorithm_version", doc.get("algorithm_version"));
            out.put("part", doc.get("part"));
            out.put("included", doc.get("included"));
            out.put("excluded", doc.get("excluded"));
            out.put("count", doc.get("count"));
            return out;
        } catch (Exception e) {
            log.warn("loadSnapshot failed: {}", e.getMessage());
            throw new IllegalStateException("确认快照读取失败", e);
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
                "分子=当月 ICU 在岗执业医师人数；分母=实际开放床位数"));
        m.put("ICU-03", def("ICU-03", "ICU 护士人数",
                "分子=当月 ICU 在岗执业护士人数；分母=实际开放床位数"));
        m.put("ICU-04", def("ICU-04", "APACHEⅡ评分≥15 分患者收治率",
                "分母=同期 ICU 在科收治总人数（按人去重）；分子=其中期内首次 APACHEⅡ评分达到阈值的患者",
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
                "分母=同期 ICU 在科收治总人数；分子=接受 DVT 预防（药物/机械/滤器）的患者数"));
        m.put("ICU-08", def("ICU-08", "ARDS 俯卧位通气实施率",
                "分母=中重度 ARDS 患者；分子=其中实施俯卧位通气的人数"));
        m.put("ICU-09", def("ICU-09", "镇痛评估率",
                "分母=同期 ICU 在科收治总人数；分子=完成镇痛评估的患者数"));
        m.put("ICU-10", def("ICU-10", "镇静评估率",
                "分母=同期 ICU 在科收治总人数；分子=完成镇静评估的患者数"));
        m.put("ICU-11", def("ICU-11", "ICU 患者标准化病死指数",
                "分子=ICU 死亡人数；分母=预计死亡概率累计（SMR 折算）"));
        m.put("ICU-12", def("ICU-12", "非计划气管插管拔管率",
                "分母=气管插管拔管总例数；分子=非计划拔管例数"));
        m.put("ICU-13", def("ICU-13", "气管插管拔管后 48h 内再插管率",
                "分母=气管插管拔管总例数；分子=拔管后时窗内再插管例数",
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
