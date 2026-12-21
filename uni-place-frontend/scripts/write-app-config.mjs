import { writeFileSync } from 'node:fs';

function setting(...names) {
  for (const name of names) {
    const value = process.env[name]?.trim();
    if (value) return value;
  }
  return '';
}

// Every field in this file is public. Keep the same list for all static deployments.
const config = {
  BACKEND_BASE_URL: setting(
    'APP_CONFIG_BACKEND_BASE_URL', 'BACKEND_BASE_URL', 'REACT_APP_BACKEND_BASE_URL', 'VITE_BACKEND_BASE_URL'
  ) || '/api',
  KAKAO_MAP_KEY: setting(
    'APP_CONFIG_KAKAO_MAP_KEY', 'KAKAO_MAP_KEY', 'VITE_KAKAO_MAP_KEY', 'REACT_APP_KAKAO_MAP_KEY'
  ),
};

writeFileSync(process.argv[2], `window.__APP_CONFIG__ = ${JSON.stringify(config, null, 2)};\n`);
