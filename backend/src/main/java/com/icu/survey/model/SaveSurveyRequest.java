package com.icu.survey.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public class SaveSurveyRequest {

    @JsonProperty("form_id")
    private String formId = "P01";

    @JsonProperty("dept_code")
    private String deptCode = "all";

    private String period;

    private Map<String, Object> values;

    @JsonProperty("auto_sources")
    private Map<String, String> autoSources;

    @JsonProperty("updated_by")
    private String updatedBy;

    public String getFormId() {
        return formId;
    }

    public void setFormId(String formId) {
        this.formId = formId;
    }

    public String getDeptCode() {
        return deptCode;
    }

    public void setDeptCode(String deptCode) {
        this.deptCode = deptCode;
    }

    public String getPeriod() {
        return period;
    }

    public void setPeriod(String period) {
        this.period = period;
    }

    public Map<String, Object> getValues() {
        return values;
    }

    public void setValues(Map<String, Object> values) {
        this.values = values;
    }

    public Map<String, String> getAutoSources() {
        return autoSources;
    }

    public void setAutoSources(Map<String, String> autoSources) {
        this.autoSources = autoSources;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }
}
