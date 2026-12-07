import React from 'react';
import { formatBuildingDisplay } from '../../../shared/utils/branchLabel';

/**
 * buildings: [{ buildingId, buildingNm, ... }]
 * selectedId: number | null
 */
export default function BuildingSlotButtons({
  buildings = [],
  selectedId,
  onSelect,
  labelledBy,
}) {
  if (!buildings.length) return <div style={{ opacity: 0.7 }}>빌딩 없음</div>;

  return (
    <div role={labelledBy ? 'group' : undefined} aria-labelledby={labelledBy}
      style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
      {buildings.map((b) => {
        const id = b.buildingId;
        const active = Number(selectedId) === Number(id);
        return (
          <button
            key={id}
            type="button"
            aria-pressed={active}
            onClick={() => onSelect?.(b)}
            style={{
              padding: '10px 12px',
              maxWidth: '100%',
              overflowWrap: 'anywhere',
              borderRadius: 10,
              border: '1px solid #ddd',
              background: active ? '#111' : '#fff',
              color: active ? '#fff' : '#111',
              cursor: 'pointer',
            }}
            title={formatBuildingDisplay(b)}
          >
            {formatBuildingDisplay(b)}
          </button>
        );
      })}
    </div>
  );
}
