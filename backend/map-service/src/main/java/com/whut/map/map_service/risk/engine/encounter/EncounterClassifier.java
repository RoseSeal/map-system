package com.whut.map.map_service.risk.engine.encounter;

import com.whut.map.map_service.risk.config.EncounterProperties;
import com.whut.map.map_service.shared.domain.ShipStatus;
import com.whut.map.map_service.shared.util.AisProtocolConstants;
import com.whut.map.map_service.shared.util.GeoUtils;
import org.springframework.stereotype.Component;

/**
 * Classifier for encounter situations between two ships.
 */
@Component
public class EncounterClassifier {

    private final EncounterProperties props;

    public EncounterClassifier(EncounterProperties props) {
        this.props = props;
    }

    public EncounterClassificationResult classify(ShipStatus ownShip, ShipStatus targetShip) {
        double ownCog = ownShip.getCog();
        double tgtCog = targetShip.getCog();

        // COG 无效 → UNDEFINED（NaN / 负值 / >= 360.0）
        if (isInvalidCog(ownCog) || isInvalidCog(tgtCog)) {
            return EncounterClassificationResult.builder()
                    .targetId(targetShip.getId())
                    .encounterType(EncounterType.UNDEFINED)
                    .relativeBearingDeg(0.0)
                    .courseDifferenceDeg(0.0)
                    .build();
        }

        // 本船到目标船的真方位（[0, 360)）
        double bearingOwnToTarget = GeoUtils.trueBearing(
                ownShip.getLatitude(), ownShip.getLongitude(),
                targetShip.getLatitude(), targetShip.getLongitude());

        // 目标相对本船船头的方位角（[0, 360)，以本船 COG 为参考轴）
        double relBearing = normalizeAngle360(bearingOwnToTarget - ownCog);

        // 两船航向最小差（[0, 180]）
        double courseDiff = GeoUtils.angleDifference(ownCog, tgtCog);

        // ── HEAD-ON ──────────────────────────────────────────────────────────
        // 条件 1：两船航向差 >= headOnCourseDiffMinDeg（互为逆向）
        // 条件 2：目标在本船船头 ±headOnBowHalfAngleDeg 范围内
        // 条件 3：本船在目标船船头 ±headOnBowHalfAngleDeg 范围内（双向验证）
        if (courseDiff >= props.getHeadOnCourseDiffMinDeg()
                && isWithinBow(relBearing, props.getHeadOnBowHalfAngleDeg())) {
            double bearingTgtToOwn = normalizeAngle360(bearingOwnToTarget + 180.0);
            double relBearingFromTarget = normalizeAngle360(bearingTgtToOwn - tgtCog);
            if (isWithinBow(relBearingFromTarget, props.getHeadOnBowHalfAngleDeg())) {
                return build(targetShip.getId(), EncounterType.HEAD_ON, relBearing, courseDiff);
            }
        }

        // ── OVERTAKING ───────────────────────────────────────────────────────
        // 条件 1（几何）：目标在本船正后方 ±overtakingSternHalfAngleDeg
        // 条件 2（动力）：两船航向差 <= overtakingCourseDiffMaxDeg（大致同向）
        // 条件 2 排除"在船尾弧内但反向航行"的反向交叉场景
        // 条件 3（赶上）：后船确实在接近前船，见 isClosing
        if (isWithinStern(relBearing, props.getOvertakingSternHalfAngleDeg())
                && courseDiff <= props.getOvertakingCourseDiffMaxDeg()) {
            if (!isClosing(ownShip, targetShip)) {
                return build(targetShip.getId(), EncounterType.UNDEFINED, relBearing, courseDiff);
            }
            return build(targetShip.getId(), EncounterType.OVERTAKING, relBearing, courseDiff);
        }

        // ── OVERTAKING（本船追越目标）────────────────────────────────────────
        // 对称条件：本船在目标船正后方 ±overtakingSternHalfAngleDeg（即从目标正横后大于 22.5° 赶上，
        // COLREGS 第 13 条(b)、《内河避碰规则》第十一条），且两船大致同向。
        // 与上一分支一样要求后船确实在接近前船（isClosing）。
        double relBearingOfOwnFromTarget = normalizeAngle360(bearingOwnToTarget + 180.0 - tgtCog);
        if (isWithinStern(relBearingOfOwnFromTarget, props.getOvertakingSternHalfAngleDeg())
                && courseDiff <= props.getOvertakingCourseDiffMaxDeg()) {
            if (!isClosing(ownShip, targetShip)) {
                return build(targetShip.getId(), EncounterType.UNDEFINED, relBearing, courseDiff);
            }
            return EncounterClassificationResult.builder()
                    .targetId(targetShip.getId())
                    .encounterType(EncounterType.OVERTAKING)
                    .relativeBearingDeg(relBearing)
                    .courseDifferenceDeg(courseDiff)
                    .ownShipOvertaking(true)
                    .build();
        }

        // ── CROSSING ─────────────────────────────────────────────────────────
        // 兜底：几何上不满足对遇或追越条件的其余有效态势
        return build(targetShip.getId(), EncounterType.CROSSING, relBearing, courseDiff);
    }

    /**
     * 追越要求后船“赶上”前船（COLREGS 第 13 条 coming up with；《内河避碰规则》第十一条“赶上”）：
     * 两船距离在缩小，接近速度（距离变化率取负）大于 overtakingMinClosingSpeedKn。
     * 任一船 SOG 无效时无法判断，按原几何判定处理（返回 true）。
     * 同向几何但距离不变或在增大时不构成追越；规则对此未规定让路关系，分类为 UNDEFINED。
     */
    private boolean isClosing(ShipStatus ownShip, ShipStatus targetShip) {
        if (!AisProtocolConstants.isValidSog(ownShip.getSog())
                || !AisProtocolConstants.isValidSog(targetShip.getSog())) {
            return true;
        }
        double[] rel = GeoUtils.toLocalXY(ownShip.getLatitude(), ownShip.getLongitude(),
                targetShip.getLatitude(), targetShip.getLongitude());
        double range = Math.hypot(rel[0], rel[1]);
        if (range == 0.0) {
            return true;
        }
        double[] vOwn = GeoUtils.toVelocity(ownShip.getSog(), ownShip.getCog());
        double[] vTgt = GeoUtils.toVelocity(targetShip.getSog(), targetShip.getCog());
        double rangeRateMs = (rel[0] * (vTgt[0] - vOwn[0]) + rel[1] * (vTgt[1] - vOwn[1])) / range;
        double closingSpeedKn = -rangeRateMs / GeoUtils.METERS_PER_KNOT;
        return closingSpeedKn > props.getOvertakingMinClosingSpeedKn();
    }

    // target 在本船船头 ±halfAngle 范围（relBearing ∈ [0, halfAngle] ∪ [360-halfAngle, 360)）
    private static boolean isWithinBow(double relBearing, double halfAngle) {
        return relBearing <= halfAngle || relBearing >= (360.0 - halfAngle);
    }

    // target 在本船船尾 ±halfAngle 范围（relBearing ∈ [180-halfAngle, 180+halfAngle]）
    private static boolean isWithinStern(double relBearing, double halfAngle) {
        return relBearing >= (180.0 - halfAngle) && relBearing <= (180.0 + halfAngle);
    }

    private static double normalizeAngle360(double angle) {
        return ((angle % 360.0) + 360.0) % 360.0;
    }

    private static boolean isInvalidCog(double cog) {
        return !AisProtocolConstants.isValidCog(cog);
    }

    private static EncounterClassificationResult build(
            String targetId, EncounterType type, double relBearing, double courseDiff) {
        return EncounterClassificationResult.builder()
                .targetId(targetId)
                .encounterType(type)
                .relativeBearingDeg(relBearing)
                .courseDifferenceDeg(courseDiff)
                .build();
    }
}
