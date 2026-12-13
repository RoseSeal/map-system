package com.whut.map.map_service.risk.engine.risk;

import com.whut.map.map_service.chart.dto.HydrologyContext;
import com.whut.map.map_service.chart.service.HydrologyContextService;
import com.whut.map.map_service.chart.service.SafetyContourStateHolder;
import com.whut.map.map_service.risk.config.RiskAssessmentProperties;
import com.whut.map.map_service.risk.config.RiskScoringProperties;
import com.whut.map.map_service.risk.engine.collision.CpaTcpaResult;
import com.whut.map.map_service.risk.engine.collision.CpaUnavailableReason;
import com.whut.map.map_service.risk.engine.encounter.EncounterClassificationResult;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.safety.ShipDomainResult;
import com.whut.map.map_service.risk.engine.trajectoryprediction.CvPredictionResult;
import com.whut.map.map_service.risk.hydrology.HydrologyRiskAdjustment;
import com.whut.map.map_service.risk.hydrology.HydrologyRiskAdjustmentEvaluator;
import com.whut.map.map_service.risk.weather.WeatherRiskAdjustment;
import com.whut.map.map_service.risk.weather.WeatherRiskAdjustmentEvaluator;
import com.whut.map.map_service.shared.context.WeatherContextHolder;
import com.whut.map.map_service.shared.domain.ShipStatus;
import com.whut.map.map_service.shared.util.GeoUtils;
import com.whut.map.map_service.shared.util.MathUtils;
import com.whut.map.map_service.source.weather.RegionalWeatherResolver;
import com.whut.map.map_service.source.weather.config.WeatherAlertProperties;
import com.whut.map.map_service.source.weather.dto.WeatherContext;
import com.whut.map.map_service.source.weather.dto.WeatherZoneContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Component
public class RiskAssessmentEngine {
    // TCPA容差：允许轻微负值，避免数值抖动导致“刚刚错过”被误判为远离。
    private static final double TCPA_CPA_EPS_SEC = 1.0;
    private static final double DOMAIN_PENETRATION_EPS = 1e-6;

    private final RiskAssessmentProperties riskProperties;
    private final RiskScoringProperties scoringProperties;
    private final DomainPenetrationCalculator domainPenetrationCalculator;
    private final PredictedCpaCalculator predictedCpaCalculator;
    private final WeatherContextHolder weatherContextHolder;
    private final RegionalWeatherResolver regionalWeatherResolver;
    private final WeatherAlertProperties weatherAlertProperties;
    private final WeatherRiskAdjustmentEvaluator weatherRiskAdjustmentEvaluator;
    private final HydrologyContextService hydrologyContextService;
    private final SafetyContourStateHolder safetyContourStateHolder;
    private final HydrologyRiskAdjustmentEvaluator hydrologyRiskAdjustmentEvaluator;

    @Autowired
    public RiskAssessmentEngine(
            RiskAssessmentProperties riskProperties,
            RiskScoringProperties scoringProperties,
            DomainPenetrationCalculator domainPenetrationCalculator,
            PredictedCpaCalculator predictedCpaCalculator,
            WeatherContextHolder weatherContextHolder,
            RegionalWeatherResolver regionalWeatherResolver,
            WeatherAlertProperties weatherAlertProperties,
            WeatherRiskAdjustmentEvaluator weatherRiskAdjustmentEvaluator,
            HydrologyContextService hydrologyContextService,
            SafetyContourStateHolder safetyContourStateHolder,
            HydrologyRiskAdjustmentEvaluator hydrologyRiskAdjustmentEvaluator) {
        this.riskProperties = riskProperties;
        this.scoringProperties = scoringProperties;
        this.domainPenetrationCalculator = domainPenetrationCalculator;
        this.predictedCpaCalculator = predictedCpaCalculator;
        this.weatherContextHolder = weatherContextHolder;
        this.regionalWeatherResolver = regionalWeatherResolver;
        this.weatherAlertProperties = weatherAlertProperties;
        this.weatherRiskAdjustmentEvaluator = weatherRiskAdjustmentEvaluator;
        this.hydrologyContextService = hydrologyContextService;
        this.safetyContourStateHolder = safetyContourStateHolder;
        this.hydrologyRiskAdjustmentEvaluator = hydrologyRiskAdjustmentEvaluator;
    }

    public RiskAssessmentEngine(
            RiskAssessmentProperties riskProperties,
            RiskScoringProperties scoringProperties,
            DomainPenetrationCalculator domainPenetrationCalculator,
            PredictedCpaCalculator predictedCpaCalculator,
            WeatherContextHolder weatherContextHolder,
            RegionalWeatherResolver regionalWeatherResolver,
            WeatherAlertProperties weatherAlertProperties,
            WeatherRiskAdjustmentEvaluator weatherRiskAdjustmentEvaluator) {
        this(
                riskProperties,
                scoringProperties,
                domainPenetrationCalculator,
                predictedCpaCalculator,
                weatherContextHolder,
                regionalWeatherResolver,
                weatherAlertProperties,
                weatherRiskAdjustmentEvaluator,
                null,
                null,
                null
        );
    }

    public RiskAssessmentResult consume(
            ShipStatus ownShip,
            Collection<ShipStatus> allShips,
            Map<String, CpaTcpaResult> cpaResults,
            ShipDomainResult shipDomainResult,
            Map<String, CvPredictionResult> cvPredictionResults,
            Map<String, EncounterClassificationResult> encounterResults
    ) {
        // 输入不完整时返回空结果，避免下游空指针。
        if (ownShip == null || allShips == null) {
            return RiskAssessmentResult.empty();
        }

        log.debug("Aggregating risk assessment for ownShip={}, targets={}", ownShip.getId(), allShips.size());

        double safetyContourMeters = currentSafetyContourMeters();
        HydrologyContext hydrology = resolveHydrologyContext(ownShip, safetyContourMeters);
        HydrologyRiskAdjustment hydrologyAdjustment = hydrologyRiskAdjustmentEvaluator == null
                ? HydrologyRiskAdjustment.zero()
                : hydrologyRiskAdjustmentEvaluator.evaluate(hydrology, safetyContourMeters);

        Map<String, TargetRiskAssessment> assessments = new LinkedHashMap<>();
        for (ShipStatus ship : allShips) {
            // 跳过空目标、无ID目标和本船自身。
            if (ship == null || ship.getId() == null || ship.getId().equals(ownShip.getId())) {
                continue;
            }
            // 每个目标ID分别拉取CPA/预测/会遇结果，再聚合为单目标风险评估。
            CpaTcpaResult cpaResult = cpaResults == null ? null : cpaResults.get(ship.getId());
            CvPredictionResult predictionResult = cvPredictionResults == null ? null : cvPredictionResults.get(ship.getId());
            EncounterClassificationResult encounterResult = encounterResults == null ? null : encounterResults.get(ship.getId());
            
            TargetRiskAssessment assessment = buildTargetAssessment(
                    ship.getId(), 
                    cpaResult,
                    ownShip,
                    ship,
                    shipDomainResult,
                    predictionResult,
                    encounterResult,
                    hydrologyAdjustment
            );
            assessments.put(ship.getId(), assessment);
        }

        return RiskAssessmentResult.builder()
                .targetAssessments(assessments)
                .build();
    }

    public TargetRiskAssessment buildTargetAssessment(
            String targetId, 
            CpaTcpaResult cpaResult,
            ShipStatus ownShip,
            ShipStatus targetShip,
            ShipDomainResult domainResult,
            CvPredictionResult predictionResult,
            EncounterClassificationResult encounterResult
    ) {
        return buildTargetAssessment(
                targetId,
                cpaResult,
                ownShip,
                targetShip,
                domainResult,
                predictionResult,
                encounterResult,
                HydrologyRiskAdjustment.zero()
        );
    }

    private TargetRiskAssessment buildTargetAssessment(
            String targetId,
            CpaTcpaResult cpaResult,
            ShipStatus ownShip,
            ShipStatus targetShip,
            ShipDomainResult domainResult,
            CvPredictionResult predictionResult,
            EncounterClassificationResult encounterResult,
            HydrologyRiskAdjustment hydrologyAdjustment
    ) {
        // 无cpa/tcap直接返回，解释文本为等待cpa
        if (cpaResult == null) {
            return TargetRiskAssessment.builder()
                    .targetId(targetId)
                    .riskLevel(RiskConstants.SAFE)
                    .cpaDistanceMeters(0.0)
                    .tcpaSeconds(0.0)
                    .approaching(false)
                    .explanationSource(RiskConstants.EXPLANATION_SOURCE_RULE)
                    .explanationText(RiskConstants.EXPLANATION_TEXT_AWAITING_CPA)
                    .build();
        }

        // 几何风险基础量：DCPA(最近会遇距离) + TCPA(到最近会遇时间)。
        double cpaDistanceMeters = cpaResult.getCpaDistance();
        double dcpaNm = GeoUtils.metersToNm(cpaDistanceMeters);
        double rawTcpaSec = cpaResult.getTcpaTime();
        WeatherContext weather = resolveEffectiveWeather(ownShip).orElse(null);
        WeatherRiskAdjustment weatherAdjustment = weatherRiskAdjustmentEvaluator.evaluate(weather);
        double effectiveAlarmDcpaNm = riskProperties.getAlarmDcpaNm() * weatherAdjustment.visibilityScale();
        double effectiveWarningDcpaNm = riskProperties.getWarningDcpaNm() * weatherAdjustment.visibilityScale();
        double effectiveCautionDcpaNm = riskProperties.getCautionDcpaNm() * weatherAdjustment.visibilityScale();
        
        String riskLevel;
        double tcpaScore = 0.0;
        boolean approaching = false;

        if (!cpaResult.isCpaValid()) {
            // NO_RELATIVE_MOTION: no approaching trend → SAFE regardless of current separation.
            // MOTION_DATA_UNAVAILABLE: risk cannot be judged; level stays SAFE for compatibility and
            // riskDeterminable=false tells consumers not to treat it as a cleared encounter.
            // riskScore still captures proximity via dcpaScore (tcpaScore = 0 by default above).
            riskLevel = RiskConstants.SAFE;
        } else {
            // 离散等级由阈值规则决定。
            riskLevel = classifyRisk(
                    dcpaNm,
                    rawTcpaSec,
                    effectiveAlarmDcpaNm,
                    riskProperties.getAlarmTcpaSec(),
                    effectiveWarningDcpaNm,
                    riskProperties.getWarningTcpaSec(),
                    effectiveCautionDcpaNm,
                    riskProperties.getCautionTcpaSec()
            );
            approaching = (rawTcpaSec >= -TCPA_CPA_EPS_SEC);
            if (approaching) {
                // TCPA越小越危险，线性映射到[0,1]。
                tcpaScore = 1.0 - MathUtils.clamp(rawTcpaSec / riskProperties.getCautionTcpaSec(), 0, 1);
            }
        }

        // DCPA越小越危险，几何分取DCPA与TCPA均值。
        double dcpaScore = 1.0 - MathUtils.clamp(dcpaNm / riskProperties.getCautionDcpaNm(), 0, 1);
        double geometryScore = (dcpaScore + tcpaScore) / 2.0;

        if (cpaResult.isCpaValid() && predictionResult != null) {
            // 用轨迹预测对几何分做微调：变危险加分幅度大于变安全减分幅度。
            double[] predictedCpa = predictedCpaCalculator.calculate(ownShip, predictionResult);
            if (predictedCpa != null) {
                double predictedCpaNm = predictedCpa[0];
                if ("GRU".equalsIgnoreCase(predictionResult.getPredictionSource())) {
                    String predictedRiskLevel = classifyRisk(
                            predictedCpaNm,
                            predictedCpa[1],
                            effectiveAlarmDcpaNm,
                            riskProperties.getAlarmTcpaSec(),
                            effectiveWarningDcpaNm,
                            riskProperties.getWarningTcpaSec(),
                            effectiveCautionDcpaNm,
                            riskProperties.getCautionTcpaSec()
                    );
                    riskLevel = maxRiskLevel(riskLevel, predictedRiskLevel);
                }
                double denominator = Math.max(dcpaNm, 0.001);
                if (dcpaNm > 0) {
                    if (predictedCpaNm < dcpaNm) {
                        double worseningRatio = MathUtils.clamp((dcpaNm - predictedCpaNm) / denominator, 0, 0.3);
                        geometryScore = MathUtils.clamp(geometryScore + worseningRatio, 0, 1);
                    } else {
                        double easingRatio = MathUtils.clamp((predictedCpaNm - dcpaNm) / denominator, 0, 0.15);
                        geometryScore = MathUtils.clamp(geometryScore - easingRatio, 0, 1);
                    }
                }
            }
        }

        // 船域侵入分量：用于描述“空间压迫”风险。
        Double penetration = domainPenetrationCalculator.calculate(ownShip, targetShip, domainResult);
        if (penetration != null && penetration > DOMAIN_PENETRATION_EPS) {
            boolean separating = cpaResult.isCpaValid() && rawTcpaSec < -TCPA_CPA_EPS_SEC;
            riskLevel = separating
                    ? maxRiskLevel(riskLevel, RiskConstants.WARNING)
                    : RiskConstants.ALARM;
        }
        double domainScore = 0.0;
        double finalRiskScore;
        // 会遇修正因子：不同会遇类型对应不同风险放大/缩小权重。
        double encounterModifier = scoringProperties.getUndefinedModifier();
        
        EncounterType encounterType = encounterResult != null ? encounterResult.getEncounterType() : null;
        if (encounterType != null && encounterType != EncounterType.UNDEFINED) {
            switch (encounterType) {
                case HEAD_ON:
                    encounterModifier = scoringProperties.getHeadOnModifier();
                    break;
                case CROSSING:
                    encounterModifier = scoringProperties.getCrossingModifier();
                    break;
                case OVERTAKING:
                    encounterModifier = scoringProperties.getOvertakingModifier();
                    break;
                default:
                    break;
            }
        }

        if (domainResult != null && penetration != null) {
            domainScore = MathUtils.clamp(penetration, 0, 1);
            // 几何风险与船域风险按权重融合，再乘会遇修正。
            finalRiskScore = (scoringProperties.getGeometryWeight() * geometryScore + scoringProperties.getDomainWeight() * domainScore) * encounterModifier;
        } else {
            finalRiskScore = geometryScore * encounterModifier;
        }
        
        finalRiskScore = MathUtils.clamp(finalRiskScore, 0.0, 1.0);
        finalRiskScore = MathUtils.clamp(finalRiskScore + weatherAdjustment.stormPenalty(), 0.0, 1.0);
        double hydrologyPenalty = hydrologyAdjustment != null ? hydrologyAdjustment.penaltyScore() : 0.0;
        finalRiskScore = MathUtils.clamp(finalRiskScore + hydrologyPenalty, 0.0, 1.0);

        // 置信度取本船与目标船中的较低值，体现“短板效应”。
        double riskConfidence = Math.min(
                ownShip.getConfidence() != null ? ownShip.getConfidence() : 1.0,
                targetShip.getConfidence() != null ? targetShip.getConfidence() : 1.0
        );

        return TargetRiskAssessment.builder()
                .targetId(targetId)
                .riskLevel(riskLevel)
                .cpaDistanceMeters(cpaDistanceMeters)
                .tcpaSeconds(cpaResult.isCpaValid() ? Math.max(rawTcpaSec, 0.0) : 0.0)
                .approaching(approaching)
                .explanationSource(RiskConstants.EXPLANATION_SOURCE_RULE)
                .explanationText(RiskConstants.EXPLANATION_TEXT_DERIVED)
                .riskScore(finalRiskScore)
                .riskConfidence(riskConfidence)
                .encounterType(encounterType)
                .domainPenetration(penetration)
                // 数据缺失时只有 SAFE 是“没法判断”的结果；船域侵入已把等级抬高时，等级本身可信。
                .riskDeterminable(cpaResult.getUnavailableReason() != CpaUnavailableReason.MOTION_DATA_UNAVAILABLE
                        || !RiskConstants.SAFE.equals(riskLevel))
                .build();
    }

    private HydrologyContext resolveHydrologyContext(ShipStatus ownShip, double safetyContourMeters) {
        if (hydrologyContextService == null || ownShip == null) {
            return null;
        }
        if (!isFiniteCoordinate(ownShip.getLatitude(), -90.0, 90.0)
                || !isFiniteCoordinate(ownShip.getLongitude(), -180.0, 180.0)) {
            return null;
        }
        return hydrologyContextService.resolve(ownShip.getLatitude(), ownShip.getLongitude(), safetyContourMeters);
    }

    private double currentSafetyContourMeters() {
        return safetyContourStateHolder == null
                ? 0.0
                : safetyContourStateHolder.getCurrentDepthMeters();
    }

    private boolean isFiniteCoordinate(Double value, double min, double max) {
        return value != null && Double.isFinite(value) && value >= min && value <= max;
    }

    private Optional<WeatherContext> resolveEffectiveWeather(ShipStatus ownShip) {
        Optional<WeatherContextHolder.Snapshot> snapshotOpt = weatherContextHolder.getFreshSnapshot(staleThreshold());
        if (snapshotOpt.isEmpty()) {
            return Optional.empty();
        }

        WeatherContextHolder.Snapshot snapshot = snapshotOpt.get();
        if (!snapshot.zones().isEmpty() && ownShip != null) {
            Optional<WeatherZoneContext> matchedZone = regionalWeatherResolver.resolve(
                    ownShip.getLatitude(), ownShip.getLongitude(), snapshot.zones());
            if (matchedZone.isPresent()) {
                return Optional.of(zoneToWeatherContext(matchedZone.get(), snapshot.updatedAt()));
            }
        }

        return Optional.ofNullable(snapshot.globalContext());
    }

    private WeatherContext zoneToWeatherContext(WeatherZoneContext zone, Instant snapshotUpdatedAt) {
        Instant updatedAt = zone.updatedAt() != null ? zone.updatedAt() : snapshotUpdatedAt;
        return new WeatherContext(
                zone.weatherCode(),
                zone.visibilityNm(),
                zone.precipitationMmPerHr(),
                zone.wind(),
                zone.surfaceCurrent(),
                zone.seaState(),
                updatedAt
        );
    }

    private Duration staleThreshold() {
        return Duration.ofSeconds(weatherAlertProperties.getStaleThresholdSeconds());
    }

    private String classifyRisk(
            double dcpaNm,
            double tcpaSec,
            double alarmDcpaNm,
            double alarmTcpaSec,
            double warningDcpaNm,
            double warningTcpaSec,
            double cautionDcpaNm,
            double cautionTcpaSec
    ) {
        // 按 alarm -> warning -> caution 逐级判定，命中即返回。
        if (dcpaNm <= alarmDcpaNm && tcpaSec >= -TCPA_CPA_EPS_SEC && tcpaSec <= alarmTcpaSec) {
            return RiskConstants.ALARM;
        }
        if (dcpaNm <= warningDcpaNm && tcpaSec >= -TCPA_CPA_EPS_SEC && tcpaSec <= warningTcpaSec) {
            return RiskConstants.WARNING;
        }
        if (dcpaNm <= cautionDcpaNm && tcpaSec >= -TCPA_CPA_EPS_SEC && tcpaSec <= cautionTcpaSec) {
            return RiskConstants.CAUTION;
        }
        return RiskConstants.SAFE;
    }

    private String maxRiskLevel(String current, String floor) {
        return riskPriority(current) >= riskPriority(floor) ? current : floor;
    }

    private int riskPriority(String riskLevel) {
        if (RiskConstants.ALARM.equals(riskLevel)) {
            return 3;
        }
        if (RiskConstants.WARNING.equals(riskLevel)) {
            return 2;
        }
        if (RiskConstants.CAUTION.equals(riskLevel)) {
            return 1;
        }
        return 0;
    }
}
