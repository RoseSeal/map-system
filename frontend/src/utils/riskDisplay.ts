import type { EncounterType, RiskAssessment } from '../types/schema';

/**
 * Translates encounter type to Chinese.
 */
export function translateEncounterType(type: EncounterType | string | undefined): string | undefined {
  if (!type || type === 'UNDEFINED') return undefined;
  switch (type) {
    case 'HEAD_ON': return '对遇';
    case 'OVERTAKING': return '追越';
    case 'CROSSING': return '交叉';
    default: return type;
  }
}

/** 航速/航向数据缺失、风险无法判断时的灰色标签。 */
export const UNDETERMINABLE_RISK_COLOR = 'oklch(0.68 0 0)';
export const UNDETERMINABLE_RISK_LABEL = '数据不足';

/**
 * 后端 risk_determinable 为 false 时，risk_level 只是占位的 SAFE，不能当作安全显示。
 * 字段缺失（旧版后端）按可判断处理。
 */
export function isRiskUndeterminable(assessment: Pick<RiskAssessment, 'risk_determinable'> | undefined): boolean {
  return assessment?.risk_determinable === false;
}
