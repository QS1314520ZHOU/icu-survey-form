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
 * 患者明细数据源（DataCenter VI_ICU_*）尚未接通：detail 返回
 * patient_source_configured=false 与空清单，不编造病人；
 * 接通后在 {@link #loadPatients} 按指标条件查询即可，接口与前端不变。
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

    public Map<String, Object> detail(String indicator, String period, String deptCode) {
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
        out.put("algorithm", loadAlgorithm(def));

        Map<String, Object> summary = summaryRepository.loadIndicators(period, dept).get(indicator);
        Map<String, Object> summaryView = new LinkedHashMap<>();
        summaryView.put("numerator", summary == null ? null : summary.get("numerator"));
        summaryView.put("denominator", summary == null ? null : summary.get("denominator"));
        summaryView.put("value", summary == null ? null : summary.get("value"));
        out.put("summary", summaryView);

        List<Map<String, Object>> patients = loadPatients(def, period, dept);
        out.put("patients", patients);
        out.put("patient_source_configured", patientSourceConfigured());
        if (!patientSourceConfigured()) {
            out.put("note", "患者明细数据源未接通（DataCenter VI_ICU_* 未启用），"
                    + "当前仅有预聚合分子/分母，无法列出具体病人");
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

    private boolean patientSourceConfigured() {
        // DataCenter 患者明细（VI_ICU_ZYBR 等）字段字典确认后在此启用
        return false;
    }

    private List<Map<String, Object>> loadPatients(Definition def, String period, String dept) {
        // TODO: 接通 DataCenter 后，按 def.condition 与当前算法参数检索病人：
        // 每行 {id, name, bed, visit_no, hit_reason}，供前端勾选确认纳入。
        return new ArrayList<>();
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
