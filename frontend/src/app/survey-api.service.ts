import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import {
  AutofillResponse,
  IndicatorDetail,
  SaveSurveyPayload,
  SaveSurveyResponse,
  SurveyDefinition,
  SurveyFormResponse,
} from './survey.types';

@Injectable({ providedIn: 'root' })
export class SurveyApiService {
  private readonly http = inject(HttpClient);
  private readonly base = '/api';

  getDefinition(): Observable<SurveyDefinition> {
    return this.http.get<SurveyDefinition>(`${this.base}/survey-form/definition`);
  }

  getForm(formId = 'P01', deptCode = '', period = ''): Observable<SurveyFormResponse> {
    let params = new HttpParams().set('form_id', formId);
    if (deptCode) {
      params = params.set('dept_code', deptCode);
    }
    if (period) {
      params = params.set('period', period);
    }
    return this.http.get<SurveyFormResponse>(`${this.base}/survey-form`, { params });
  }

  getIndicatorDetail(
    code: string,
    period: string,
    deptCode: string,
    part: string
  ): Observable<IndicatorDetail> {
    const params = new HttpParams()
      .set('period', period)
      .set('dept_code', deptCode)
      .set('part', part);
    return this.http.get<IndicatorDetail>(
      `${this.base}/survey-form/indicator/${encodeURIComponent(code)}/detail`,
      { params }
    );
  }

  saveIndicatorAlgorithm(
    code: string,
    params: Record<string, number>
  ): Observable<{ indicator: string; params: Record<string, number>; version: number }> {
    return this.http.put<{ indicator: string; params: Record<string, number>; version: number }>(
      `${this.base}/survey-form/indicator/${encodeURIComponent(code)}/algorithm`,
      { params }
    );
  }

  confirmIndicator(
    code: string,
    body: {
      period: string;
      dept_code: string;
      part: string;
      algorithm_version: number;
      included: string[];
      excluded: { id: string; reason: string }[];
    }
  ): Observable<{ count: number; algorithm_version: number }> {
    return this.http.post<{ count: number; algorithm_version: number }>(
      `${this.base}/survey-form/indicator/${encodeURIComponent(code)}/confirm`,
      body
    );
  }

  saveForm(body: SaveSurveyPayload): Observable<SaveSurveyResponse> {
    return this.http.post<SaveSurveyResponse>(`${this.base}/survey-form`, body);
  }

  getAutofill(period = '', icuUnit = 'all', nocache = false): Observable<AutofillResponse> {
    let params = new HttpParams().set('icu_unit', icuUnit);
    if (period) {
      params = params.set('period', period);
    }
    if (nocache) {
      params = params.set('nocache', 'true');
    }
    return this.http.get<AutofillResponse>(`${this.base}/survey-form/autofill`, { params });
  }
}
