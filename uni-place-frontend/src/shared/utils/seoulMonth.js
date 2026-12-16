export const SEOUL = 'Asia/Seoul';

const monthFormatter = new Intl.DateTimeFormat('ko-KR', {
  timeZone: SEOUL, year: 'numeric', month: 'numeric',
});

export function currentSeoulMonth() {
  const parts = monthFormatter.formatToParts(new Date());
  return {
    year: Number(parts.find((part) => part.type === 'year').value),
    month: Number(parts.find((part) => part.type === 'month').value),
  };
}
