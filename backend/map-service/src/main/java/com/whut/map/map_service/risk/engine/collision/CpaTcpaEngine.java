package com.whut.map.map_service.risk.engine.collision;


import com.whut.map.map_service.shared.domain.ShipStatus;
import com.whut.map.map_service.shared.util.AisProtocolConstants;
import com.whut.map.map_service.shared.util.GeoUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class CpaTcpaEngine {

    private static final double MIN_RELATIVE_SPEED_MS = 0.01; // 0.01 m/s

    public CpaTcpaResult calculate(ShipStatus ownShip, ShipStatus targetShip) {
        // 1. 获取相关数据
        String targetId = targetShip.getId();
        double currentDist = GeoUtils.distanceMetersByXY(
                ownShip.getLatitude(), ownShip.getLongitude(),
                targetShip.getLatitude(), targetShip.getLongitude()
        );
        if (!hasUsableMotion(ownShip) || !hasUsableMotion(targetShip)) {
            return invalidCpa(targetId, currentDist, CpaUnavailableReason.MOTION_DATA_UNAVAILABLE);
        }
        // 获取经纬度
        // 以本船为原点的局部平面坐标
        double[] targetXY = GeoUtils.toLocalXY(
                ownShip.getLatitude(), ownShip.getLongitude(),
                targetShip.getLatitude(), targetShip.getLongitude());
        // 获取速度
        double[] ownV = velocityOf(ownShip);
        double[] targetV = velocityOf(targetShip);
        // 获取相对位置和速度
        double dpx = targetXY[0];
        double dpy = targetXY[1];
        double dvx = targetV[0] - ownV[0];
        double dvy = targetV[1] - ownV[1];
        // 2. 计算CPA和TCPA
        double cpa;
        double tcpa;

        double vel2 = dvx * dvx + dvy * dvy; // 相对速度的平方
        if (vel2 < MIN_RELATIVE_SPEED_MS) {
            // 相对速度接近零（平行航行或相对静止），TCPA无意义；cpaValid=false 通知下游跳过风险分类。
            return invalidCpa(targetId, currentDist, CpaUnavailableReason.NO_RELATIVE_MOTION);
        } else {
            tcpa = - (dpx * dvx + dpy * dvy) / vel2;
            if(tcpa <= 0) {
                // 若TCPA为负，说明目标正在远离，保持当前CPA距离
                // 若TCPA为零，说明目标正在以当前距离交会，保持当前CPA距离
                cpa = currentDist;
            } else {
                // 计算CPA距离
                cpa = Math.sqrt(
                        (dpx + dvx * tcpa) * (dpx + dvx * tcpa) +
                        (dpy + dvy * tcpa) * (dpy + dvy * tcpa)
                );
            }
        }


        // 3. 返回结果
        return CpaTcpaResult.builder()
                .targetMmsi(targetId)
                .cpaDistance(cpa)
                .tcpaTime(tcpa)
                .isApproaching(tcpa > 0)
                .build();
    }

    /**
     * 速度矢量需要有效的 SOG 和 COG。SOG 为 0 时速度矢量与航向无关，
     * 静止船常报 COG 不可用（360），此时仍按零速度参与计算，与 CvPredictionEngine 的约定一致。
     */
    private static boolean hasUsableMotion(ShipStatus ship) {
        double sog = ship.getSog();
        if (!AisProtocolConstants.isValidSog(sog)) {
            return false;
        }
        return sog == 0.0 || AisProtocolConstants.isValidCog(ship.getCog());
    }

    private static double[] velocityOf(ShipStatus ship) {
        if (ship.getSog() == 0.0) {
            return new double[]{0.0, 0.0};
        }
        return GeoUtils.toVelocity(ship.getSog(), ship.getCog());
    }

    private static CpaTcpaResult invalidCpa(String targetId, double currentDist, CpaUnavailableReason reason) {
        return CpaTcpaResult.builder()
                .targetMmsi(targetId)
                .cpaDistance(currentDist)
                .tcpaTime(0)
                .isApproaching(false)
                .cpaValid(false)
                .unavailableReason(reason)
                .build();
    }
}
