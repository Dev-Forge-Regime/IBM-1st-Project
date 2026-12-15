import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, expect, it, vi } from 'vitest';

afterEach(() => {
  delete window.__APP_CONFIG__;
  vi.resetModules();
});

it('writes only public browser settings and quotes their values as data', () => {
  const directory = mkdtempSync(join(tmpdir(), 'public-config-'));
  const filename = join(directory, 'app-config.js');
  const kakao = 'map-key"with\nquotes';
  try {
    execFileSync(process.execPath, ['scripts/write-app-config.mjs', filename], {
      env: {
        APP_CONFIG_BACKEND_BASE_URL: '/test-api',
        VITE_KAKAO_MAP_KEY: kakao,
        APP_CONFIG_GEMINI_API_KEY: 'fixture-private',
        VITE_KMA_KEY: 'fixture-private',
        REACT_APP_GEMINI_API_KEY: 'fixture-private',
        KMA_KEY: 'fixture-private',
      },
    });
    const script = readFileSync(filename, 'utf8');
    expect(script).not.toContain('fixture-private');
    const data = script.match(/^window\.__APP_CONFIG__ = (.*);\n$/s)[1];
    expect(JSON.parse(data)).toEqual({ BACKEND_BASE_URL: '/test-api', KAKAO_MAP_KEY: kakao });
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
});

it('ignores server settings from an older runtime configuration', async () => {
  window.__APP_CONFIG__ = { GEMINI_API_KEY: 'fixture', KMA_KEY: 'fixture', KAKAO_MAP_KEY: 'map' };
  const { getAppConfig, getAppConfigValue } = await import('./appConfigReader');
  expect(getAppConfig()).toEqual({ BACKEND_BASE_URL: '/api', KAKAO_MAP_KEY: 'map' });
  expect(getAppConfigValue('GEMINI_API_KEY')).toBe('');
});
