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

/** 风险分布条的分类：在四个等级之外，把“数据不足”单独算一类。 */
export type RiskDistributionKey = RiskAssessment['risk_level'] | 'UNDETERMINABLE';

/** 分布条从左到右的顺序：安全、数据不足、注意、警告、警报。 */
export const RISK_DISTRIBUTION_ORDER: readonly RiskDistributionKey[] = [
  'SAFE',
  'UNDETERMINABLE',
  'CAUTION',
  'WARNING',
  'ALARM',
];

export function riskDistributionKey(
  assessment: Pick<RiskAssessment, 'risk_level' | 'risk_determinable'>,
): RiskDistributionKey {
  return isRiskUndeterminable(assessment) ? 'UNDETERMINABLE' : assessment.risk_level;
}

export function countRiskDistribution(
  targets: ReadonlyArray<{ risk_assessment: Pick<RiskAssessment, 'risk_level' | 'risk_determinable'> }>,
): Partial<Record<RiskDistributionKey, number>> {
  return targets.reduce<Partial<Record<RiskDistributionKey, number>>>((counts, target) => {
    const key = riskDistributionKey(target.risk_assessment);
    counts[key] = (counts[key] ?? 0) + 1;
    return counts;
  }, {});
}
