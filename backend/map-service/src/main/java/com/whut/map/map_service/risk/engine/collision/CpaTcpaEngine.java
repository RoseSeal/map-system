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
        if (!AisProtocolConstants.isValidSog(ownShip.getSog())
                || !AisProtocolConstants.isValidSog(targetShip.getSog())) {
            return invalidCpa(targetId, currentDist);
        }
        // 获取经纬度
        // 以本船为原点的局部平面坐标
        double[] targetXY = GeoUtils.toLocalXY(
                ownShip.getLatitude(), ownShip.getLongitude(),
                targetShip.getLatitude(), targetShip.getLongitude());
        // 获取速度
        double[] ownV = GeoUtils.toVelocity(ownShip.getSog(), ownShip.getCog());
        double[] targetV = GeoUtils.toVelocity(targetShip.getSog(), targetShip.getCog());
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
            return invalidCpa(targetId, currentDist);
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

    private static CpaTcpaResult invalidCpa(String targetId, double currentDist) {
        return CpaTcpaResult.builder()
                .targetMmsi(targetId)
                .cpaDistance(currentDist)
                .tcpaTime(0)
                .isApproaching(false)
                .cpaValid(false)
                .build();
    }
}
