import { expect, it } from 'vitest';
import { slotTimestamp } from './slotTime';
import { spaceCalendarEvent, spaceCalendarText } from './spaceCalendar';

const now = Date.parse('2099-01-01T04:30:15Z');
const item = {
  reservationId: 802, srSt: 'requested', userId: 'tenant-test', userNm: '비공개이름',
  buildingNm: '하늘관', spaceNm: '회의실', srNoPeople: 8,
  srStartAt: '2099-01-05T08:00:00', srEndAt: '2099-01-05T01:00:00Z',
};

it('keeps a stable private event across confirmation and midnight in UTC', () => {
  const event = spaceCalendarEvent(item, now);
  const text = spaceCalendarText(event, now);
  expect(text.split('\r\n')).toEqual(expect.arrayContaining([
    'UID:uniplace-space-802', 'DTSTAMP:20990101T043015Z', 'DTSTART:20990104T230000Z',
    'DTEND:20990105T010000Z', 'STATUS:TENTATIVE', 'SEQUENCE:0', 'CLASS:PRIVATE',
    'SUMMARY:[대기] 회의실 예약', 'LOCATION:하늘관 · 회의실',
  ]));
  expect(text).not.toMatch(/비공개이름|tenant-test|ATTENDEE|ORGANIZER|8명/);
  expect(text.endsWith('END:VCALENDAR\r\n')).toBe(true);
  const confirmed = spaceCalendarText(spaceCalendarEvent({ ...item, srSt: 'confirmed' }, now), now + 5000);
  expect(confirmed).toContain('UID:uniplace-space-802\r\n');
  expect(confirmed).toContain('STATUS:CONFIRMED\r\n');
  expect(confirmed).toContain('SEQUENCE:1\r\n');
  expect(confirmed).not.toContain('[대기]');
});

it('folds long Korean text on character boundaries and keeps punctuation and line breaks inside the name', () => {
  const spaceNm = '🪴한글'.repeat(22) + ',;\\이름\r\nBEGIN:VALARM\nEND:VEVENT';
  const text = spaceCalendarText(spaceCalendarEvent({ ...item, spaceNm }, now), now);
  const lines = text.split('\r\n');
  for (const line of lines) expect(new TextEncoder().encode(line).length).toBeLessThanOrEqual(75);
  expect(lines.filter(line => line === 'END:VEVENT')).toHaveLength(1);
  expect(lines).not.toContain('BEGIN:VALARM');
  expect(text.replaceAll('\r\n ', '')).toContain(
    'SUMMARY:[대기] ' + '🪴한글'.repeat(22) + '\\,\\;\\\\이름\\nBEGIN:VALARM\\nEND:VEVENT 예약\r\n',
  );
});

it.each([
  { reservationId: null }, { reservationId: 0 }, { srSt: 'cancelled' }, { srSt: 'ended' },
  { srStartAt: '2099-02-30T08:00' }, { srEndAt: '2099-01-04T19:00Z' },
  { srStartAt: '2099-01-01T04:30Z' }, { srEndAt: 'invalid' },
])('rejects a non-exportable booking %o', change => {
  expect(spaceCalendarEvent({ ...item, ...change }, now)).toBeNull();
});

it('preserves stored seconds without accepting partial minutes in timetable links', () => {
  const srStartAt = '2099-01-05T08:00:30';
  const event = spaceCalendarEvent({ ...item, srStartAt }, now);
  expect(event).not.toBeNull();
  expect(spaceCalendarText(event, now)).toContain('DTSTART:20990104T230030Z');
  expect(slotTimestamp(srStartAt)).toBeNaN();
  expect(slotTimestamp('2099-01-05T08:00:00.000001')).toBeNaN();
});

it('wraps each upcoming reservation in its own private event within one calendar', () => {
  const first = spaceCalendarEvent(item, now);
  const second = spaceCalendarEvent({ ...item, reservationId: 803, srSt: 'confirmed', spaceNm: '음악실' }, now);
  const text = spaceCalendarText([first, second], now);
  const lines = text.split('\r\n');
  expect(lines.filter(line => line === 'BEGIN:VCALENDAR')).toHaveLength(1);
  expect(lines.filter(line => line === 'END:VCALENDAR')).toHaveLength(1);
  expect(lines.filter(line => line === 'BEGIN:VEVENT')).toHaveLength(2);
  expect(lines.filter(line => line === 'END:VEVENT')).toHaveLength(2);
  expect(lines.filter(line => line === 'CLASS:PRIVATE')).toHaveLength(2);
  expect(lines.filter(line => line.startsWith('UID:'))).toEqual(['UID:uniplace-space-802', 'UID:uniplace-space-803']);
  expect(lines.filter(line => line.startsWith('STATUS:'))).toEqual(['STATUS:TENTATIVE', 'STATUS:CONFIRMED']);
  expect(text).not.toMatch(/비공개이름|tenant-test|ATTENDEE|ORGANIZER/);
});
