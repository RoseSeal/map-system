import { describe, expect, it } from 'vitest';
import { countRiskDistribution, riskDistributionKey } from './riskDisplay';

describe('risk distribution', () => {
  it('counts undeterminable targets separately from SAFE', () => {
    const counts = countRiskDistribution([
      { risk_assessment: { risk_level: 'SAFE' } },
      { risk_assessment: { risk_level: 'SAFE', risk_determinable: false } },
      { risk_assessment: { risk_level: 'SAFE', risk_determinable: false } },
      { risk_assessment: { risk_level: 'WARNING', risk_determinable: true } },
    ]);

    expect(counts).toEqual({ SAFE: 1, UNDETERMINABLE: 2, WARNING: 1 });
  });

  it('keeps the risk level when the flag is true or absent', () => {
    expect(riskDistributionKey({ risk_level: 'CAUTION' })).toBe('CAUTION');
    expect(riskDistributionKey({ risk_level: 'SAFE', risk_determinable: true })).toBe('SAFE');
  });
});
