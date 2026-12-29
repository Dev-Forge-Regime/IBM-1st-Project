import { isContractDay } from './spaceContracts';
import { slotMinute } from './slotTime';

export const spaceBookingFields = ['buildingId', 'spaceId', 'date', 'srNoPeople', 'people', 'startAt', 'endAt'];
const tourBookingFields = ['buildingId', 'roomId', 'date', 'startAt', 'endAt'];

function positiveInt(value) {
  if (typeof value !== 'number' && (typeof value !== 'string' || !/^\d+$/.test(value))) return undefined;
  const number = Number(value);
  return Number.isInteger(number) && number > 0 && number <= 2147483647 ? number : undefined;
}

function bookingTime({ date, startAt, endAt }, canSelect) {
  const start = slotMinute(startAt);
  const end = slotMinute(endAt);
  const day = date || (start || end).slice(0, 10);
  if (!isContractDay(day)) return {};
  // Legacy links use a single timestamp to open a date without choosing a slot.
  if (canSelect && start && end && start < end && start.slice(0, 10) === day && end.slice(0, 10) === day) {
    return { date: day, startAt: start, endAt: end };
  }
  return { date: day };
}

export function spaceBookingPrefill(fields) {
  const buildingId = positiveInt(fields.buildingId);
  const spaceId = positiveInt(fields.spaceId);
  const people = positiveInt(fields.people);
  if ((fields.buildingId != null && !buildingId) || (fields.spaceId != null && !spaceId) ||
      (fields.people != null && !people)) return {};
  return { buildingId, spaceId, people, ...bookingTime(fields, buildingId && spaceId) };
}

export function tourBookingPrefill(fields) {
  const buildingId = positiveInt(fields.buildingId);
  const roomId = positiveInt(fields.roomId);
  if ((fields.buildingId != null && !buildingId) || (fields.roomId != null && !roomId)) return {};
  // A room-only link resolves its building from the public room detail.
  return { buildingId, roomId, ...bookingTime(fields, roomId) };
}

export function readTourBookingLink(params) {
  if (!tourBookingFields.some(key => params.has(key))) return null;
  if (tourBookingFields.some(key => params.getAll(key).length > 1)) return {};
  return tourBookingPrefill({
    buildingId: params.get('buildingId'), roomId: params.get('roomId'), date: params.get('date'),
    startAt: params.get('startAt'), endAt: params.get('endAt'),
  });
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
