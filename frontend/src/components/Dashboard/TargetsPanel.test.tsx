import { render, screen } from '@testing-library/react';
import { act } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { riskUpdateFixture } from '../../test/fixtures';
import type { DisplayConnectionState } from '../../types/connection';

const riskSubscribers = vi.hoisted(() => ({
  onRiskUpdate: undefined as ((payload: unknown) => void) | undefined,
  onEnvironmentUpdate: undefined as ((payload: unknown) => void) | undefined,
  onExplanation: undefined as ((payload: unknown) => void) | undefined,
  onAdvisory: undefined as ((payload: unknown) => void) | undefined,
  onError: undefined as ((payload: unknown) => void) | undefined,
  onConnectionStatusChange: undefined as ((state: DisplayConnectionState, error?: string | null) => void) | undefined,
}));

const riskSseServiceMock = vi.hoisted(() => ({
  onRiskUpdate: vi.fn((cb: (payload: unknown) => void) => {
    riskSubscribers.onRiskUpdate = cb;
    return vi.fn();
  }),
  onEnvironmentUpdate: vi.fn((cb: (payload: unknown) => void) => {
    riskSubscribers.onEnvironmentUpdate = cb;
    return vi.fn();
  }),
  onExplanation: vi.fn((cb: (payload: unknown) => void) => {
    riskSubscribers.onExplanation = cb;
    return vi.fn();
  }),
  onAdvisory: vi.fn((cb: (payload: unknown) => void) => {
    riskSubscribers.onAdvisory = cb;
    return vi.fn();
  }),
  onError: vi.fn((cb: (payload: unknown) => void) => {
    riskSubscribers.onError = cb;
    return vi.fn();
  }),
  onConnectionStatusChange: vi.fn((cb: (state: DisplayConnectionState, error?: string | null) => void) => {
    riskSubscribers.onConnectionStatusChange = cb;
    return vi.fn();
  }),
}));

const chatWsServiceMock = vi.hoisted(() => ({
  send: vi.fn(),
  sendClearHistory: vi.fn(),
  onChatReply: vi.fn(() => vi.fn()),
  onSpeechTranscript: vi.fn(() => vi.fn()),
  onError: vi.fn(() => vi.fn()),
  onClearHistoryAck: vi.fn(() => vi.fn()),
  onExpiredExplanationsCleared: vi.fn(() => vi.fn()),
  onConnectionStateChange: vi.fn(() => vi.fn()),
  onCapabilityState: vi.fn(() => vi.fn()),
  onLlmProviderSelection: vi.fn(() => vi.fn()),
  onAgentStep: vi.fn(() => vi.fn()),
}));

vi.mock('../../services/riskSseService', () => ({
  riskSseService: riskSseServiceMock,
}));

vi.mock('../../services/chatWsService', () => ({
  chatWsService: chatWsServiceMock,
}));

import { useAiCenterStore, useRiskStore } from '../../store';
import { TargetsPanel } from './TargetsPanel';

describe('TargetsPanel smoke', () => {
  beforeEach(() => {
    useRiskStore.getState().reset();
    useAiCenterStore.getState().reset();
  });

  it('renders targets from risk update callback and keeps risk-level sorting', () => {
    render(<TargetsPanel />);

    expect(screen.queryByText('周边目标')).toBeNull();
    expect(typeof riskSubscribers.onRiskUpdate).toBe('function');

    act(() => {
      riskSubscribers.onRiskUpdate?.(riskUpdateFixture);
    });

    expect(screen.getByText('周边目标')).toBeInTheDocument();
    expect(screen.getByText(/2\s+已追踪/)).toBeInTheDocument();
    expect(screen.getByText('警报')).toBeInTheDocument();
    expect(screen.getByText('注意')).toBeInTheDocument();

    const targetRows = screen.getAllByRole('button').map((element) => element.textContent ?? '');
    expect(targetRows[0]).toContain('TGT-ALARM');
    expect(targetRows[1]).toContain('TGT-CAUTION');
  });

  it('shows a grey data-insufficient tag instead of SAFE when risk is undeterminable', () => {
    render(<TargetsPanel />);

    act(() => {
      riskSubscribers.onRiskUpdate?.({
        ...riskUpdateFixture,
        targets: riskUpdateFixture.targets.map((target) => (
          target.id === 'TGT-CAUTION'
            ? {
              ...target,
              risk_assessment: {
                ...target.risk_assessment,
                risk_level: 'SAFE',
                risk_determinable: false,
              },
            }
            : target
        )),
      });
    });

    expect(screen.getByText('数据不足')).toBeInTheDocument();
    expect(screen.queryByText('安全')).toBeNull();
  });

  it('counts undeterminable targets as a grey segment in the risk distribution bar', () => {
    render(<TargetsPanel />);

    act(() => {
      riskSubscribers.onRiskUpdate?.({
        ...riskUpdateFixture,
        targets: riskUpdateFixture.targets.map((target) => (
          target.id === 'TGT-CAUTION'
            ? {
              ...target,
              risk_assessment: {
                ...target.risk_assessment,
                risk_level: 'SAFE',
                risk_determinable: false,
              },
            }
            : target
        )),
      });
    });

    expect(screen.getByTestId('risk-distribution-UNDETERMINABLE')).toBeInTheDocument();
    expect(screen.queryByTestId('risk-distribution-SAFE')).toBeNull();
    expect(screen.getByTestId('risk-distribution-ALARM')).toBeInTheDocument();
  });
});
