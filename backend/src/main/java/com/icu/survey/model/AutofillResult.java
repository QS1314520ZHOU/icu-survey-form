package com.icu.survey.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public class AutofillResult {

    private String period;
    private String icuUnit;
    private boolean hasData;
    private Map<String, Object> values;
    private Map<String, String> sources;
    private Map<String, String> notes;
    private boolean reportHasData;
    private boolean cached;

    public String getPeriod() {
        return period;
    }

    public void setPeriod(String period) {
        this.period = period;
    }

    public String getIcuUnit() {
        return icuUnit;
    }

    public void setIcuUnit(String icuUnit) {
        this.icuUnit = icuUnit;
    }

    public boolean isHasData() {
        return hasData;
    }

    public void setHasData(boolean hasData) {
        this.hasData = hasData;
    }

    public Map<String, Object> getValues() {
        return values;
    }

    public void setValues(Map<String, Object> values) {
        this.values = values;
    }

    public Map<String, String> getSources() {
        return sources;
    }

    public void setSources(Map<String, String> sources) {
        this.sources = sources;
    }

    public Map<String, String> getNotes() {
        return notes;
    }

    public void setNotes(Map<String, String> notes) {
        this.notes = notes;
    }

    public boolean isReportHasData() {
        return reportHasData;
    }

    public void setReportHasData(boolean reportHasData) {
        this.reportHasData = reportHasData;
    }

    public boolean isCached() {
        return cached;
    }

    public void setCached(boolean cached) {
        this.cached = cached;
    }
}
