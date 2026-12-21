export const inspectionStatusLabels = {
  completed: { text: '완료', color: '#16a34a' },
  issue_detected: { text: '문제 감지', color: '#dc2626' },
  no_change: { text: '변화 없음', color: '#6b7280' },
  analysis_pending: { text: '분석 대기', color: '#4b5563' },
  analysis_running: { text: '분석 중', color: '#1d4ed8' },
  analysis_cancelled: { text: '분석 취소', color: '#6b7280' },
  analysis_failed: { text: '분석 실패', color: '#b45309' },
};

export function isAnalysisActive(status) {
  return status === 'analysis_pending' || status === 'analysis_running';
}
