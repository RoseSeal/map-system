package com.whut.map.map_service.llm.context;

import com.whut.map.map_service.llm.config.LlmProperties;
import com.whut.map.map_service.llm.context.ExplanationCache.CachedExplanationEntry;
import com.whut.map.map_service.llm.service.SelectedExplanationRef;
import com.whut.map.map_service.shared.domain.RiskLevel;
import com.whut.map.map_service.llm.dto.LlmRiskContext;
import com.whut.map.map_service.llm.dto.LlmRiskOwnShipContext;
import com.whut.map.map_service.llm.dto.LlmRiskTargetContext;
import com.whut.map.map_service.llm.dto.LlmRiskWeatherContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class RiskContextFormatter {

    private final LlmProperties llmProperties;

    public String formatSummary(LlmRiskContext context, Instant updatedAt) {
        if (context == null || context.getOwnShip() == null) {
            return null;
        }

        List<LlmRiskTargetContext> allTargets = context.getTargets() == null ? List.of() : context.getTargets();
        List<LlmRiskTargetContext> visibleTargets = allTargets.stream()
                .filter(this::isVisibleTarget)
                .sorted(targetComparator())
                .limit(Math.max(1, llmProperties.getChatContextMaxTargets()))
                .toList();

        int totalTargets = allTargets.size();
        int hiddenTargets = Math.max(0, totalTargets - visibleTargets.size());

        StringBuilder builder = new StringBuilder();
        builder.append("【当前态势】更新时间: ")
                .append(updatedAt == null ? "未知" : updatedAt)
                .append('\n');
        appendOwnShip(builder, context.getOwnShip());
        appendWeather(builder, context.getWeather());
        builder.append("-----").append('\n');
        if (totalTargets == 0) {
            builder.append("当前未追踪到目标船。").append('\n');
        } else if (visibleTargets.isEmpty()) {
            builder.append("当前无非SAFE目标船，全部目标船风险等级均为 SAFE。").append('\n');
        } else {
            for (LlmRiskTargetContext target : visibleTargets) {
                appendTarget(builder, target);
            }
        }
        builder.append("共追踪 ")
                .append(totalTargets)
                .append(" 艘目标船，展示 ")
                .append(visibleTargets.size())
                .append(" 艘，未展示 ")
                .append(hiddenTargets)
                .append(" 艘。");
        return builder.toString();
    }

    public String formatSelectedTargets(LlmRiskContext context, List<String> targetIds, Instant updatedAt) {
        if (context == null || context.getOwnShip() == null || context.getTargets() == null
                || targetIds == null || targetIds.isEmpty()) {
            return null;
        }

        Map<String, LlmRiskTargetContext> targetById = new LinkedHashMap<>();
        for (LlmRiskTargetContext target : context.getTargets()) {
            if (target != null && StringUtils.hasText(target.getTargetId())) {
                targetById.put(target.getTargetId(), target);
            }
        }

        List<String> distinctTargetIds = targetIds.stream()
                .distinct()
                .toList();

        List<LlmRiskTargetContext> matched = distinctTargetIds.stream()
                .filter(targetById::containsKey)
                .map(targetById::get)
                .toList();

        if (matched.isEmpty()) {
            return null;
        }

        StringBuilder builder = new StringBuilder();
        builder.append("【选中目标详情】更新时间: ")
                .append(updatedAt == null ? "未知" : updatedAt)
                .append('\n');
        appendOwnShip(builder, context.getOwnShip());
        builder.append("-----").append('\n');
        for (LlmRiskTargetContext target : matched) {
            appendTargetDetail(builder, target);
        }
        builder.append("共选中 ")
                .append(distinctTargetIds.size())
                .append(" 艘，匹配 ")
                .append(matched.size())
                .append(" 艘。");
        return builder.toString();
    }

    public String formatConsolidated(LlmRiskContext context, List<String> selectedTargetIds, Instant updatedAt) {
        return formatConsolidated(context, selectedTargetIds, updatedAt, null, List.of());
    }

    public String formatConsolidated(
            LlmRiskContext context,
            List<String> selectedTargetIds,
            Instant updatedAt,
            ExplanationCache explanationCache
    ) {
        return formatConsolidated(context, selectedTargetIds, updatedAt, explanationCache, List.of());
    }

    public String formatConsolidated(
            LlmRiskContext context,
            List<String> selectedTargetIds,
            Instant updatedAt,
            ExplanationCache explanationCache,
            List<SelectedExplanationRef> selectedExplanationRefs
    ) {
        if (context == null || context.getOwnShip() == null) {
            return null;
        }

        List<LlmRiskTargetContext> allTargets = context.getTargets() == null ? List.of() : context.getTargets();
        List<LlmRiskTargetContext> summaryTargets = allTargets.stream()
                .filter(this::isVisibleTarget)
                .sorted(targetComparator())
                .limit(Math.max(1, llmProperties.getChatContextMaxTargets()))
                .toList();

        Map<String, LlmRiskTargetContext> targetById = targetById(allTargets);
        List<String> distinctSelectedIds = distinctSelectedIds(selectedTargetIds);
        Set<String> selectedSet = new LinkedHashSet<>(distinctSelectedIds);

        LinkedHashMap<String, LlmRiskTargetContext> orderedTargets = new LinkedHashMap<>();
        for (LlmRiskTargetContext target : summaryTargets) {
            orderedTargets.put(target.getTargetId(), target);
        }

        List<LlmRiskTargetContext> extraSelectedTargets = distinctSelectedIds.stream()
                .filter(targetById::containsKey)
                .filter(id -> !orderedTargets.containsKey(id))
                .map(targetById::get)
                .toList();

        StringBuilder builder = new StringBuilder();
        builder.append("【当前态势】更新时间: ")
                .append(updatedAt == null ? "未知" : updatedAt)
                .append('\n');
        appendOwnShip(builder, context.getOwnShip());
        appendWeather(builder, context.getWeather());
        builder.append("-----").append('\n');

        if (allTargets.isEmpty()) {
            builder.append("当前未追踪到目标船。").append('\n');
        } else if (summaryTargets.isEmpty()) {
            builder.append("当前无非SAFE目标船，全部目标船风险等级均为 SAFE。").append('\n');
        } else {
            for (LlmRiskTargetContext target : summaryTargets) {
                if (selectedSet.contains(target.getTargetId())) {
                    appendTargetDetail(builder, target, explanationCache);
                } else {
                    appendTarget(builder, target);
                }
            }
        }

        if (!extraSelectedTargets.isEmpty()) {
            builder.append("-----").append('\n');
            builder.append("【用户关注目标】").append('\n');
            for (LlmRiskTargetContext target : extraSelectedTargets) {
                appendTargetDetail(builder, target, explanationCache);
            }
        }

        int injectedTargets = summaryTargets.size() + extraSelectedTargets.size();
        builder.append("共追踪 ")
                .append(allTargets.size())
                .append(" 艘目标船，当前注入 ")
                .append(injectedTargets)
                .append(" 艘，未注入 ")
                .append(Math.max(0, allTargets.size() - injectedTargets))
                .append(" 艘。");

        if (explanationCache != null && selectedExplanationRefs != null && !selectedExplanationRefs.isEmpty()) {
            appendResolvedExplanations(builder, context, explanationCache, selectedExplanationRefs, targetById);
        }

        return builder.toString();
    }

    public String formatResolvedExplanations(
            LlmRiskContext context,
            ExplanationCache explanationCache,
            List<SelectedExplanationRef> refs
    ) {
        if (refs == null || refs.isEmpty() || explanationCache == null) {
            return null;
        }
        List<LlmRiskTargetContext> allTargets = context == null || context.getTargets() == null
                ? List.of() : context.getTargets();
        Map<String, LlmRiskTargetContext> targetById = targetById(allTargets);
        StringBuilder builder = new StringBuilder();
        appendResolvedExplanations(builder, context, explanationCache, refs, targetById);
        return builder.toString();
    }

    private void appendResolvedExplanations(
            StringBuilder builder,
            LlmRiskContext context,
            ExplanationCache explanationCache,
            List<SelectedExplanationRef> refs,
            Map<String, LlmRiskTargetContext> targetById
    ) {
        builder.append('\n').append("-----").append('\n');
        builder.append("【已解除风险解释】该 explanation 对应的风险已解除；不得把它当作当前活动风险。").append('\n');

        for (SelectedExplanationRef ref : refs) {
            Optional<CachedExplanationEntry> cached = explanationCache.findForChatContext(ref.targetId(), ref.explanationEventId());
            builder.append('\n');
            builder.append("引用目标: ").append(defaultText(ref.targetId())).append('\n');
            if (cached.isPresent()) {
                CachedExplanationEntry entry = cached.get();
                builder.append("历史风险等级: ").append(org.springframework.util.StringUtils.hasText(entry.riskLevel()) ? entry.riskLevel() : "未知").append('\n');
                builder.append("解释时间: ").append(defaultText(entry.timestamp())).append('\n');
                builder.append("解除时间: ").append(defaultText(entry.resolvedAt())).append('\n');
                builder.append("历史解释内容: ").append(defaultText(entry.text())).append('\n');
            } else {
                builder.append("用户引用的历史风险解释已过期，当前仅可依据实时态势回答。").append('\n');
            }
            LlmRiskTargetContext currentTarget = targetById.get(ref.targetId());
            if (currentTarget != null && !currentTarget.isRiskDeterminable()) {
                builder.append("目标当前状态: 风险无法判断（本船或该目标船的航速/航向数据不可用，无法计算 DCPA/TCPA，不代表安全）, 现距 ")
                        .append(formatDistanceNm(currentTarget.getCurrentDistanceNm()))
                        .append("海里").append('\n');
            } else if (currentTarget != null) {
                builder.append("目标当前状态: 风险等级 ").append(formatRiskLevel(currentTarget.getRiskLevel()))
                        .append(", 现距 ").append(formatDistanceNm(currentTarget.getCurrentDistanceNm()))
                        .append("海里, DCPA ").append(formatDecimal(currentTarget.getDcpaNm(), 2))
                        .append("海里, TCPA ").append(formatDecimal(currentTarget.getTcpaSec(), 0))
                        .append("秒").append('\n');
            } else {
                builder.append("目标当前不在最新风险快照中。").append('\n');
            }
        }
    }

    private void appendTargetDetail(StringBuilder builder, LlmRiskTargetContext target) {
        appendTargetDetail(builder, target, null);
    }

    private void appendTargetDetail(StringBuilder builder, LlmRiskTargetContext target, ExplanationCache explanationCache) {
        if (!target.isRiskDeterminable()) {
            appendUndeterminableTarget(builder, target, true);
            return;
        }
        builder.append("目标船 ")
                .append(defaultText(target.getTargetId()))
                .append(": 风险等级 ")
                .append(formatRiskLevel(target.getRiskLevel()))
                .append(", 现距 ")
                .append(formatDistanceNm(target.getCurrentDistanceNm()))
                .append("海里, DCPA ")
                .append(formatDecimal(target.getDcpaNm(), 2))
                .append("海里, TCPA ")
                .append(formatDecimal(target.getTcpaSec(), 0))
                .append("秒, ")
                .append(target.isApproaching() ? "正在接近" : "未接近")
                .append(", 位置: (")
                .append(formatDecimal(target.getLongitude(), 4))
                .append(", ")
                .append(formatDecimal(target.getLatitude(), 4))
                .append("), 航速: ")
                .append(formatDecimal(target.getSpeedKn(), 1))
                .append("节, 航向: ")
                .append(formatDecimal(target.getCourseDeg(), 1))
                .append("°");
        if (StringUtils.hasText(target.getRuleExplanation())) {
            builder.append(", 说明: ").append(target.getRuleExplanation());
        }
        builder.append('\n');

        if (explanationCache != null && target.getRiskLevel() != RiskLevel.SAFE) {
            String explanation = explanationCache.getText(target.getTargetId());
            if (StringUtils.hasText(explanation)) {
                String timestamp = explanationCache.getTimestamp(target.getTargetId());
                builder.append("（AI 解释，生成于 ")
                        .append(StringUtils.hasText(timestamp) ? timestamp : "未知")
                        .append("）：")
                        .append(explanation)
                        .append('\n');
            }
        }
    }

    private void appendWeather(StringBuilder builder, LlmRiskWeatherContext weather) {
        if (weather == null) return;
        String code = weather.getWeatherCode();
        boolean isClear = "CLEAR".equals(code);
        List<String> alerts = weather.getActiveAlerts();
        boolean hasAlerts = alerts != null && !alerts.isEmpty();
        if (isClear && !hasAlerts) return;

        StringBuilder line = new StringBuilder("当前气象：");
        if (code != null) line.append(code).append("，");
        if (weather.getVisibilityNm() != null) line.append("能见度 ").append(String.format("%.1f", weather.getVisibilityNm())).append(" nm，");
        if (weather.getWindSpeedKn() != null) {
            line.append("风");
            if (weather.getWindDirectionFromDeg() != null) line.append(" ").append(weather.getWindDirectionFromDeg()).append("°");
            line.append(" ").append(String.format("%.0f", weather.getWindSpeedKn())).append(" 节，");
        }
        if (weather.getSurfaceCurrentSpeedKn() != null) {
            line.append("水流");
            if (weather.getSurfaceCurrentSetDeg() != null) line.append(" ").append(weather.getSurfaceCurrentSetDeg()).append("°");
            line.append(" ").append(String.format("%.1f", weather.getSurfaceCurrentSpeedKn())).append(" 节，");
            if (weather.getSurfaceCurrentSpeedKn() >= 2.5) line.append("（流场偏移较强），");
        }
        if (weather.getSeaState() != null) line.append("海况 ").append(weather.getSeaState()).append(" 级，");
        if (hasAlerts) line.append(alerts);

        String result = line.toString().replaceAll("，$", "");
        builder.append(result).append('\n');
    }

    private void appendOwnShip(StringBuilder builder, LlmRiskOwnShipContext ownShip) {
        builder.append("本船 ID: ")
                .append(defaultText(ownShip.getId()))
                .append(", 位置: (")
                .append(formatDecimal(ownShip.getLongitude(), 4))
                .append(", ")
                .append(formatDecimal(ownShip.getLatitude(), 4))
                .append("), 航速: ")
                .append(formatDecimal(ownShip.getSog(), 1))
                .append("节, 航向: ")
                .append(formatDecimal(ownShip.getCog(), 1))
                .append("°")
                .append('\n');
    }

    private void appendTarget(StringBuilder builder, LlmRiskTargetContext target) {
        if (!target.isRiskDeterminable()) {
            appendUndeterminableTarget(builder, target, false);
            return;
        }
        builder.append("目标船 ")
                .append(defaultText(target.getTargetId()))
                .append(": 风险等级 ")
                .append(formatRiskLevel(target.getRiskLevel()))
                .append(", 现距 ")
                .append(formatDistanceNm(target.getCurrentDistanceNm()))
                .append("海里, DCPA ")
                .append(formatDecimal(target.getDcpaNm(), 2))
                .append("海里, TCPA ")
                .append(formatDecimal(target.getTcpaSec(), 0))
                .append("秒, ")
                .append(target.isApproaching() ? "正在接近" : "未接近")
                .append('\n');
    }

    /**
     * 风险无法判断的目标：CPA/TCPA 未计算，风险等级 SAFE 只是占位。
     * 不输出风险等级、DCPA、TCPA、是否接近以及航速航向原始值（可能是 AIS 不可用标记），
     * 只给出可靠的现距和位置，并说明原因，避免与“无法判断”相矛盾。
     */
    private void appendUndeterminableTarget(StringBuilder builder, LlmRiskTargetContext target, boolean withPosition) {
        builder.append("目标船 ")
                .append(defaultText(target.getTargetId()))
                .append(": 风险无法判断（本船或该目标船的航速/航向数据不可用，无法计算 DCPA/TCPA，不代表安全）, 现距 ")
                .append(formatDistanceNm(target.getCurrentDistanceNm()))
                .append("海里");
        if (withPosition) {
            builder.append(", 位置: (")
                    .append(formatDecimal(target.getLongitude(), 4))
                    .append(", ")
                    .append(formatDecimal(target.getLatitude(), 4))
                    .append(")");
        }
        builder.append('\n');
    }

    private boolean isVisibleTarget(LlmRiskTargetContext target) {
        if (target == null || !StringUtils.hasText(target.getTargetId()) || target.getRiskLevel() == null) {
            return false;
        }
        // 风险无法判断的目标船（航速/航向数据缺失）同样展示，避免被当作 SAFE 隐藏
        return riskLevelOrder(target.getRiskLevel()) > riskLevelOrder(RiskLevel.SAFE)
                || !target.isRiskDeterminable();
    }

    private Comparator<LlmRiskTargetContext> targetComparator() {
        return Comparator
                .comparingInt((LlmRiskTargetContext target) -> riskLevelOrder(target.getRiskLevel()))
                .reversed()
                .thenComparingDouble(target -> target.getCurrentDistanceNm() == null
                        ? Double.POSITIVE_INFINITY
                        : target.getCurrentDistanceNm());
    }

    private int riskLevelOrder(RiskLevel riskLevel) {
        if (riskLevel == null) {
            return 0;
        }
        return switch (riskLevel) {
            case ALARM -> 4;
            case WARNING -> 3;
            case CAUTION -> 2;
            case SAFE -> 1;
        };
    }

    private String defaultText(String value) {
        return StringUtils.hasText(value) ? value : "未知";
    }

    private Map<String, LlmRiskTargetContext> targetById(List<LlmRiskTargetContext> targets) {
        Map<String, LlmRiskTargetContext> targetById = new LinkedHashMap<>();
        for (LlmRiskTargetContext target : targets) {
            if (target != null && StringUtils.hasText(target.getTargetId())) {
                targetById.put(target.getTargetId(), target);
            }
        }
        return targetById;
    }

    private List<String> distinctSelectedIds(List<String> selectedTargetIds) {
        if (selectedTargetIds == null || selectedTargetIds.isEmpty()) {
            return List.of();
        }
        return selectedTargetIds.stream()
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
    }

    private String formatDecimal(double value, int scale) {
        return String.format("%." + scale + "f", value);
    }

    private String formatDistanceNm(Double value) {
        return value == null ? "未知" : formatDecimal(value, 2);
    }

    private String formatRiskLevel(RiskLevel riskLevel) {
        return riskLevel == null ? "未知" : riskLevel.name();
    }
}
