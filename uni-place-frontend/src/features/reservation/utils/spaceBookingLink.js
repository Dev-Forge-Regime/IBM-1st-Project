import { isContractDay } from './spaceContracts';
import { slotMinute } from './slotTime';

export const spaceBookingFields = ['buildingId', 'spaceId', 'date', 'srNoPeople', 'people', 'startAt', 'endAt'];

function positiveInt(value) {
  if (typeof value !== 'number' && (typeof value !== 'string' || !/^\d+$/.test(value))) return undefined;
  const number = Number(value);
  return Number.isInteger(number) && number > 0 && number <= 2147483647 ? number : undefined;
}

export function spaceBookingPrefill({ buildingId, spaceId, date, people, startAt, endAt }) {
  const action = {
    buildingId: positiveInt(buildingId),
    spaceId: positiveInt(spaceId),
    date: isContractDay(date) ? date : undefined,
    people: positiveInt(people),
  };
  if ((buildingId != null && !action.buildingId) || (spaceId != null && !action.spaceId) ||
      (people != null && !action.people)) return {};

  const start = slotMinute(startAt);
  const end = slotMinute(endAt);
  // Legacy links use a single timestamp to open a date without choosing a slot.
  if (!date && (start || end)) action.date = (start || end).slice(0, 10);
  if (action.buildingId && action.spaceId && start && end && start < end &&
      start.slice(0, 10) === end.slice(0, 10) && (!date || start.slice(0, 10) === date)) {
    action.startAt = start;
    action.endAt = end;
  }
  return action;
}

// null means no booking link. A malformed link opens an empty form.
export function readSpaceBookingLink(params) {
  if (!spaceBookingFields.some(key => params.has(key))) return null;
  if (spaceBookingFields.some(key => params.getAll(key).length > 1)) return {};
  const people = params.get('people');
  const srNoPeople = params.get('srNoPeople');
  if (people !== null && srNoPeople !== null && people !== srNoPeople) return {};
  return spaceBookingPrefill({
    buildingId: params.get('buildingId'), spaceId: params.get('spaceId'), date: params.get('date'),
    people: srNoPeople ?? people,
    startAt: params.get('startAt'), endAt: params.get('endAt'),
  });
}
