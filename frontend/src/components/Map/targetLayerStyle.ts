import { getTargetRiskColor } from '../../config/constants';
import type { LonLat, RGBColor, RiskTarget } from '../../types/schema';

/** 目标船图标层的数据点。color 已按“数据不足”处理，不再由 risk_level 直接取色。 */
export interface TargetIconDatum {
  id: string;
  position: LonLat;
  heading: number;
  color: RGBColor;
}

export function buildTargetIconData(targets: readonly RiskTarget[]): TargetIconDatum[] {
  return targets.map((target) => ({
    id: target.id,
    position: [target.position.lon, target.position.lat],
    heading: target.vector.course_deg,
    color: getTargetRiskColor(target.risk_assessment),
  }));
}

/** 预测轨迹颜色：风险无法判断时为灰色。 */
export function targetTrajectoryColor(target: Pick<RiskTarget, 'risk_assessment'>): RGBColor {
  return getTargetRiskColor(target.risk_assessment);
}

export function targetIconDescriptor(url: string) {
  return { url, width: 48, height: 48, anchorY: 24, mask: true };
}
