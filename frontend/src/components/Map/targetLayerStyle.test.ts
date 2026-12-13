import { describe, expect, it } from 'vitest';
import { COLORS_RGB } from '../../config/constants';
import { riskUpdateFixture } from '../../test/fixtures';
import type { RiskTarget } from '../../types/schema';
import { buildTargetIconData, targetIconDescriptor, targetTrajectoryColor } from './targetLayerStyle';

function withAssessment(target: RiskTarget, patch: Partial<RiskTarget['risk_assessment']>): RiskTarget {
  return { ...target, risk_assessment: { ...target.risk_assessment, ...patch } };
}

describe('target map layer colors', () => {
  const base = riskUpdateFixture.targets[0];

  it('uses the SVG as a mask so deck.gl applies the target risk color', () => {
    expect(targetIconDescriptor('ship.svg')).toMatchObject({ url: 'ship.svg', mask: true });
  });

  it('paints an undeterminable target icon grey, not SAFE green', () => {
    const [icon] = buildTargetIconData([
      withAssessment(base, { risk_level: 'SAFE', risk_determinable: false }),
    ]);

    expect(icon.color).toEqual(COLORS_RGB.UNDETERMINABLE);
    expect(icon.color).not.toEqual(COLORS_RGB.SAFE);
    expect(icon.id).toBe(base.id);
    expect(icon.position).toEqual([base.position.lon, base.position.lat]);
  });

  it('paints an undeterminable predicted trajectory grey, not SAFE green', () => {
    const color = targetTrajectoryColor(withAssessment(base, { risk_level: 'SAFE', risk_determinable: false }));

    expect(color).toEqual(COLORS_RGB.UNDETERMINABLE);
  });

  it('keeps level colors for determinable targets and when the field is absent', () => {
    expect(buildTargetIconData([withAssessment(base, { risk_level: 'SAFE', risk_determinable: true })])[0].color)
      .toEqual(COLORS_RGB.SAFE);
    expect(targetTrajectoryColor(withAssessment(base, { risk_level: 'ALARM', risk_determinable: undefined })))
      .toEqual(COLORS_RGB.ALARM);
  });
});
