import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import {
  AutofillResponse,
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
