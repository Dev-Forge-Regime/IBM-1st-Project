import React from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { api } from '../../../app/http/axiosInstance';
import PolicySources from './PolicySources';

vi.mock('../../../app/http/axiosInstance', () => ({ api: { post: vi.fn() } }));

it('shows the returned policy title and version', () => {
  render(<PolicySources sources={[{ path: 'tenant/안내.md', title: '입주 안내', version: '2026.12' }]} />);
  expect(screen.getByText('조회한 정책 문서')).toBeInTheDocument();
  expect(screen.getByRole('listitem')).toHaveTextContent('입주 안내 버전 2026.12');
});

it('omits the source section when there are no documents', () => {
  const { container } = render(<PolicySources sources={[]} />);
  expect(container).toBeEmptyDOMElement();
});

it('labels entries with the same title and opens the requested entry from the cited revision', async () => {
  const source = { path: 'tenant/시설.json', title: '시설 이용', version: '1', revision: 'b'.repeat(64) };
  api.post.mockResolvedValueOnce({ data: { data: { answer: '두 번째 항목 원문' } } });
  render(<PolicySources sources={[{ ...source, entry: 0 }, { ...source, entry: 1 }]} />);
  expect(screen.getByRole('button', { name: /시설 이용.*항목 1/ })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /시설 이용.*항목 2/ }));
  expect(await screen.findByText('두 번째 항목 원문')).toBeInTheDocument();
  expect(api.post).toHaveBeenLastCalledWith('/ai/policies/source',
    { path: source.path, revision: source.revision, entry: 1 }, { signal: expect.any(AbortSignal) });
});

it('opens the cited revision as text and checks again when reopened', async () => {
  const source = { path: 'tenant/안내.json', title: '입주 안내', version: '1', revision: 'a'.repeat(64), entry: 1 };
  api.post.mockResolvedValueOnce({ data: { data: { answer: '문서 원문 <b>표시</b>' } } })
    .mockRejectedValueOnce({ response: { status: 409 } });
  render(<PolicySources sources={[source]} />);
  const button = screen.getByRole('button', { name: '입주 안내 버전 1' });
  expect(button).toHaveAttribute('aria-expanded', 'false');

  fireEvent.click(button);
  expect(button).toHaveAttribute('aria-expanded', 'true');
  expect(await screen.findByText('문서 원문 <b>표시</b>')).toBeInTheDocument();
  expect(api.post).toHaveBeenLastCalledWith('/ai/policies/source',
    { path: source.path, revision: source.revision, entry: source.entry }, { signal: expect.any(AbortSignal) });

  fireEvent.click(button);
  expect(screen.queryByText('문서 원문 <b>표시</b>')).not.toBeInTheDocument();
  fireEvent.click(button);
  expect(await screen.findByRole('alert')).toHaveTextContent('정책 문서가 개정되었습니다');
});
