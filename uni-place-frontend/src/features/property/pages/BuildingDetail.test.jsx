import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { WeatherCard } from './BuildingDetail';
import { propertyApi } from '../api/propertyApi';

vi.mock('../../chat/config/chatConfig', () => ({ KAKAO_MAP_KEY: 'browser-map-key' }));
vi.mock('../../../app/layouts/components/Header', () => ({ default: () => null }));
vi.mock('../../../app/layouts/components/Footer', () => ({ default: () => null }));
vi.mock('../api/propertyApi', () => ({ propertyApi: { getWeather: vi.fn() } }));

beforeEach(() => {
  class Geocoder {
    addressSearch(address, callback) {
      callback([{ x: '126.978', y: '37.5665' }], 'OK');
    }
  }
  vi.stubGlobal('kakao', { maps: { services: { Status: { OK: 'OK' }, Geocoder } } });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.resetAllMocks();
});

it('requests weather from Spring using only the public grid coordinates', async () => {
  propertyApi.getWeather.mockResolvedValue({
    temperature: -2, feelsLike: -6, humidity: 50, precipitation: 7, sky: 4,
  });
  render(<WeatherCard addr="서울특별시청" />);
  expect(await screen.findByText('눈날림')).toBeInTheDocument();
  expect(screen.getByText('-2°C')).toBeInTheDocument();
  expect(screen.getByText('체감 -6°C')).toBeInTheDocument();
  expect(propertyApi.getWeather).toHaveBeenCalledExactlyOnceWith(60, 127, expect.any(AbortSignal));
});

it('hides the optional card when the server has no forecast', async () => {
  propertyApi.getWeather.mockResolvedValue(null);
  const { container } = render(<WeatherCard addr="서울특별시청" />);
  await waitFor(() => expect(container).toBeEmptyDOMElement());
  expect(propertyApi.getWeather).toHaveBeenCalledOnce();
});

it('cancels pending weather requests on navigation', async () => {
  propertyApi.getWeather.mockReturnValue(new Promise(() => {}));
  const { unmount } = render(<WeatherCard addr="서울특별시청" />);
  await waitFor(() => expect(propertyApi.getWeather).toHaveBeenCalledOnce());
  const signal = propertyApi.getWeather.mock.calls[0][2];
  unmount();
  expect(signal.aborted).toBe(true);
});
