import { reservationTimestamp } from './slotTime';

export function spaceCalendarEvent(item, now) {
  const id = item.reservationId ?? item.id;
  const state = item.srSt ?? item.status;
  if (!Number.isSafeInteger(id) || id <= 0 || !['requested', 'confirmed'].includes(state)) return null;
  const start = reservationTimestamp(item.srStartAt ?? item.startAt);
  const end = reservationTimestamp(item.srEndAt ?? item.endAt);
  if (!(start > now && end > start)) return null;
  return {
    id, start, end, tentative: state === 'requested',
    space: item.spaceNm || '공용공간',
    building: item.buildingNm || '',
  };
}

function utcTime(timestamp) {
  return new Date(timestamp).toISOString().slice(0, 19).replace(/[-:]/g, '') + 'Z';
}

function escapeText(value) {
  return String(value).replace(/[\\;,]/g, '\\$&').replace(/\r\n?|\n/g, '\\n');
}

// iCalendar folds at 75 UTF-8 octets, counting the continuation space.
const encoder = new TextEncoder();
function foldLine(line) {
  let bytes = 0;
  let result = '';
  for (const character of line) {
    const length = encoder.encode(character).length;
    if (bytes + length > 75) {
      result += '\r\n ';
      bytes = 1;
    }
    result += character;
    bytes += length;
  }
  return result;
}

function eventLines(event, now) {
  const location = [event.building, event.space].filter(Boolean).join(' · ');
  return [
    'BEGIN:VEVENT',
    'UID:uniplace-space-' + event.id,
    'SEQUENCE:' + (event.tentative ? '0' : '1'),
    'DTSTAMP:' + utcTime(now),
    'DTSTART:' + utcTime(event.start),
    'DTEND:' + utcTime(event.end),
    'SUMMARY:' + (event.tentative ? '[대기] ' : '') + escapeText(event.space) + ' 예약',
    'LOCATION:' + escapeText(location),
    'STATUS:' + (event.tentative ? 'TENTATIVE' : 'CONFIRMED'),
    'CLASS:PRIVATE',
    'END:VEVENT',
  ];
}

export function spaceCalendarText(selection, now) {
  const events = Array.isArray(selection) ? selection : [selection];
  return [
    'BEGIN:VCALENDAR',
    'VERSION:2.0',
    'PRODID:-//UniPlace//Space Reservations//KO',
    ...events.flatMap(event => eventLines(event, now)),
    'END:VCALENDAR',
    '',
  ].map(foldLine).join('\r\n');
}

export function downloadSpaceCalendar(selection, now) {
  const file = new Blob([spaceCalendarText(selection, now)], { type: 'text/calendar;charset=utf-8' });
  const link = document.createElement('a');
  const url = URL.createObjectURL(file);
  try {
    link.href = url;
    link.download = Array.isArray(selection) ? 'uniplace-spaces.ics' : 'uniplace-space.ics';
    document.body.append(link);
    link.click();
  } finally {
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
}
