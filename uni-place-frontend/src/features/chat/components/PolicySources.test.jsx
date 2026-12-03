import React from 'react';
import { render, screen } from '@testing-library/react';
import { expect, it } from 'vitest';
import PolicySources from './PolicySources';

it('shows the returned policy title and version', () => {
  render(<PolicySources sources={[{ path: 'tenant/안내.md', title: '입주 안내', version: '2026.12' }]} />);
  expect(screen.getByText('조회한 정책 문서')).toBeInTheDocument();
  expect(screen.getByRole('listitem')).toHaveTextContent('입주 안내 버전 2026.12');
});

it('omits the source section when there are no documents', () => {
  const { container } = render(<PolicySources sources={[]} />);
  expect(container).toBeEmptyDOMElement();
});
