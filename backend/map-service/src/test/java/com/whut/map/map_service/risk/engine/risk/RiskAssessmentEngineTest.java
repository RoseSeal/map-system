package com.whut.map.map_service.risk.engine.risk;

import com.whut.map.map_service.chart.dto.HydrologyContext;
import com.whut.map.map_service.chart.service.HydrologyContextService;
import com.whut.map.map_service.chart.service.SafetyContourStateHolder;
import com.whut.map.map_service.risk.config.HydrologyRiskProperties;
import com.whut.map.map_service.risk.config.RiskAssessmentProperties;
import com.whut.map.map_service.risk.config.RiskObjectMetaProperties;
import com.whut.map.map_service.risk.config.RiskScoringProperties;
import com.whut.map.map_service.risk.config.WeatherRiskProperties;
import com.whut.map.map_service.risk.engine.collision.CpaTcpaResult;
import com.whut.map.map_service.risk.engine.collision.CpaUnavailableReason;
import com.whut.map.map_service.risk.engine.collision.PredictedCpaTcpaCalculator;
import com.whut.map.map_service.risk.engine.encounter.EncounterClassificationResult;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.safety.ShipDomainResult;
import com.whut.map.map_service.risk.engine.trajectoryprediction.CvPredictionResult;
import com.whut.map.map_service.risk.hydrology.HydrologyRiskAdjustmentEvaluator;
import com.whut.map.map_service.risk.weather.WeatherRiskAdjustmentEvaluator;
import com.whut.map.map_service.shared.context.WeatherContextHolder;
import com.whut.map.map_service.shared.domain.ShipStatus;
import com.whut.map.map_service.shared.util.GeoUtils;
import com.whut.map.map_service.source.weather.RegionalWeatherResolver;
import com.whut.map.map_service.source.weather.config.WeatherAlertProperties;
import com.whut.map.map_service.source.weather.dto.WeatherContext;
import com.whut.map.map_service.source.weather.dto.WeatherZoneContext;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RiskAssessmentEngineTest {

    private RiskAssessmentEngine createEngine(RiskAssessmentProperties properties) {
        return createEngine(properties, new DomainPenetrationCalculator());
    }

    private RiskAssessmentEngine createEngine(
            RiskAssessmentProperties properties,
            DomainPenetrationCalculator domainPenetrationCalculator
    ) {
        return createEngine(properties, domainPenetrationCalculator, new WeatherContextHolder(), new WeatherRiskProperties(), new WeatherAlertProperties());
    }

    private RiskAssessmentEngine createEngine(
            RiskAssessmentProperties properties,
            DomainPenetrationCalculator domainPenetrationCalculator,
            WeatherContextHolder weatherContextHolder,
            WeatherRiskProperties weatherRiskProperties,
            WeatherAlertProperties weatherAlertProperties
    ) {
        return createEngine(properties, domainPenetrationCalculator, weatherContextHolder, weatherRiskProperties,
                weatherAlertProperties, null, new HydrologyRiskProperties());
    }

    private RiskAssessmentEngine createEngine(
            RiskAssessmentProperties properties,
            DomainPenetrationCalculator domainPenetrationCalculator,
            WeatherContextHolder weatherContextHolder,
            WeatherRiskProperties weatherRiskProperties,
            WeatherAlertProperties weatherAlertProperties,
            HydrologyContextService hydrologyContextService,
            HydrologyRiskProperties hydrologyRiskProperties
    ) {
        RiskObjectMetaProperties riskObjectMetaProperties = new RiskObjectMetaProperties();
        return new RiskAssessmentEngine(
                properties,
                new RiskScoringProperties(),
                domainPenetrationCalculator,
                new PredictedCpaCalculator(new PredictedCpaTcpaCalculator()),
                weatherContextHolder,
                new RegionalWeatherResolver(),
                weatherAlertProperties,
                new WeatherRiskAdjustmentEvaluator(weatherRiskProperties),
                hydrologyContextService,
                new SafetyContourStateHolder(riskObjectMetaProperties),
                new HydrologyRiskAdjustmentEvaluator(hydrologyRiskProperties)
        );
    }

    @Test
    void classifyRiskUsesDefaultThresholds() {
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        RiskAssessmentResult result = engine.consume(
                own,
                List.of(own, target),
                Map.of(target.getId(), cpaTcpa(0.45, 600.0)),
                null,
                null,
                null
        );

        assertThat(result.getTargetAssessment(target.getId()).getRiskLevel()).isEqualTo(RiskConstants.CAUTION);
    }

    @Test
    void riskScoreShouldIncreaseWithDomainPenetration() {
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");
        
        // Scenario 1: No domain data
        TargetRiskAssessment lowScore = engine.consume(own, List.of(target), Map.of(target.getId(), cpaTcpa(0.8, 1000)), null, null, null)
                .getTargetAssessment(target.getId());

        // Scenario 2: Domain penetration (inside 0.5nm domain at 0.4nm)
        ShipDomainResult domain = ShipDomainResult.builder().foreNm(1.0).aftNm(1.0).portNm(1.0).stbdNm(1.0).build();
        TargetRiskAssessment highScore = engine.consume(own, List.of(target), Map.of(target.getId(), cpaTcpa(0.4, 1000)), domain, null, null)
                .getTargetAssessment(target.getId());

        assertThat(highScore.getRiskScore()).isGreaterThan(lowScore.getRiskScore());
        assertThat(highScore.getDomainPenetration()).isNotNull().isGreaterThan(0.0);
    }

    @Test
    void riskScoreShouldBeModifiedByEncounterType() {
        RiskScoringProperties scoring = new RiskScoringProperties();
        RiskAssessmentEngine engine = new RiskAssessmentEngine(
                new RiskAssessmentProperties(),
                scoring,
                new DomainPenetrationCalculator(),
                new PredictedCpaCalculator(new PredictedCpaTcpaCalculator()),
                new WeatherContextHolder(),
                new RegionalWeatherResolver(),
                new WeatherAlertProperties(),
                new WeatherRiskAdjustmentEvaluator(new WeatherRiskProperties()),
                null,
                new SafetyContourStateHolder(new RiskObjectMetaProperties()),
                new HydrologyRiskAdjustmentEvaluator(new HydrologyRiskProperties())
        );
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");
        CpaTcpaResult cpa = cpaTcpa(0.5, 600);

        // HEAD_ON (1.2x)
        EncounterClassificationResult headOn = EncounterClassificationResult.builder().encounterType(EncounterType.HEAD_ON).build();
        double headOnScore = engine.consume(own, List.of(target), Map.of(target.getId(), cpa), null, null, Map.of(target.getId(), headOn))
                .getTargetAssessment(target.getId()).getRiskScore();

        // OVERTAKING (0.8x)
        EncounterClassificationResult overtaking = EncounterClassificationResult.builder().encounterType(EncounterType.OVERTAKING).build();
        double overtakingScore = engine.consume(own, List.of(target), Map.of(target.getId(), cpa), null, null, Map.of(target.getId(), overtaking))
                .getTargetAssessment(target.getId()).getRiskScore();

        assertThat(headOnScore).isGreaterThan(overtakingScore);
    }

    @Test
    void riskScoreShouldReactToPredictionCorrection() {
        RiskAssessmentProperties properties = new RiskAssessmentProperties();
        properties.setCautionDcpaNm(1.0); 
        RiskAssessmentEngine engine = createEngine(properties);
        
        ShipStatus own = ship("own");
        // own is at (30, 120) moving 90deg (East)
        ShipStatus target = ship("target-1");
        
        CpaTcpaResult currentCpa = cpaTcpa(0.8, 0); 

        // 1. Base Score
        double baseScore = engine.consume(own, List.of(target), Map.of(target.getId(), currentCpa), null, null, null)
                .getTargetAssessment(target.getId()).getRiskScore();

        // 2. Worsening: target predicted point is at distance 0.1nm
        double distMeters = GeoUtils.nmToMeters(0.1);
        double[] worsePos = GeoUtils.displace(own.getLatitude(), own.getLongitude(), 0, distMeters); // North of own
        
        CvPredictionResult worsening = CvPredictionResult.builder().trajectory(List.of(
                CvPredictionResult.PredictedPoint.builder().latitude(worsePos[0]).longitude(worsePos[1]).offsetSeconds(0).build()
        )).build();
        
        double worseningScore = engine.consume(own, List.of(target), Map.of(target.getId(), currentCpa), null, Map.of(target.getId(), worsening), null)
                .getTargetAssessment(target.getId()).getRiskScore();

        assertThat(worseningScore).as("Worsening score (" + worseningScore + ") vs base (" + baseScore + ")")
                .isGreaterThan(baseScore);
    }

    @Test
    void learnedPredictionCanRaiseRiskLevel() {
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        TargetRiskAssessment assessment = engine.consume(
                        own,
                        List.of(target),
                        Map.of(target.getId(), cpaTcpa(1.5, 600.0)),
                        null,
                        Map.of(target.getId(), predictionNearOwnShip(own, "GRU")),
                        null
                )
                .getTargetAssessment(target.getId());

        assertThat(assessment.getRiskLevel()).isEqualTo(RiskConstants.WARNING);
    }

    @Test
    void cvPredictionDoesNotRaiseRiskLevel() {
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        TargetRiskAssessment assessment = engine.consume(
                        own,
                        List.of(target),
                        Map.of(target.getId(), cpaTcpa(1.5, 600.0)),
                        null,
                        Map.of(target.getId(), predictionNearOwnShip(own, "CV")),
                        null
                )
                .getTargetAssessment(target.getId());

        assertThat(assessment.getRiskLevel()).isEqualTo(RiskConstants.SAFE);
    }

    private CvPredictionResult predictionNearOwnShip(ShipStatus own, String source) {
        int offsetSeconds = 100;
        double[] velocity = GeoUtils.toVelocity(own.getSog(), own.getCog());
        double[] ownFuture = GeoUtils.displace(
                own.getLatitude(),
                own.getLongitude(),
                velocity[0] * offsetSeconds,
                velocity[1] * offsetSeconds
        );
        double[] targetFuture = GeoUtils.displace(
                ownFuture[0],
                ownFuture[1],
                0.0,
                GeoUtils.nmToMeters(0.1)
        );
        return CvPredictionResult.builder()
                .predictionSource(source)
                .trajectory(List.of(
                        CvPredictionResult.PredictedPoint.builder()
                                .latitude(targetFuture[0])
                                .longitude(targetFuture[1])
                                .offsetSeconds(offsetSeconds)
                                .build()
                ))
                .build();
    }

    private ShipStatus ship(String id) {
        return ShipStatus.builder()
                .id(id)
                .longitude(120.0).latitude(30.0)
                .sog(10.0).cog(90.0).heading(90.0).confidence(1.0)
                .build();
    }

    private ShipStatus ship(double lat, double lon, double cog) {
        return ShipStatus.builder()
                .latitude(lat).longitude(lon)
                .sog(10.0).cog(cog).heading(cog).confidence(1.0)
                .build();
    }

    private CpaTcpaResult cpaTcpa(double dcpaNm, double tcpaSec) {
        return CpaTcpaResult.builder()
                .targetMmsi("target-1")
                .cpaDistance(GeoUtils.nmToMeters(dcpaNm))
                .tcpaTime(tcpaSec)
                .isApproaching(tcpaSec > -1.0)
                .cpaValid(true)
                .build();
    }

    @Test
    void visibilityScalingRaisesRiskLevelWhenEnabled() {
        WeatherContextHolder weatherContextHolder = new WeatherContextHolder();
        weatherContextHolder.update(weather("FOG", 0.8, 2), List.of());
        WeatherRiskProperties weatherRiskProperties = new WeatherRiskProperties();
        weatherRiskProperties.getVisibility().setEnabled(true);
        RiskAssessmentEngine engine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                weatherContextHolder,
                weatherRiskProperties,
                new WeatherAlertProperties()
        );
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        RiskAssessmentResult result = engine.consume(
                own,
                List.of(own, target),
                Map.of(target.getId(), cpaTcpa(0.55, 300.0)),
                null,
                null,
                null
        );

        assertThat(result.getTargetAssessment(target.getId()).getRiskLevel()).isEqualTo(RiskConstants.CAUTION);
    }

    @Test
    void visibilityScalingDisabledKeepsBaselineRiskLevelAndScore() {
        WeatherContextHolder weatherContextHolder = new WeatherContextHolder();
        weatherContextHolder.update(weather("FOG", 0.8, 2), List.of());
        RiskAssessmentEngine disabledEngine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                weatherContextHolder,
                new WeatherRiskProperties(),
                new WeatherAlertProperties()
        );
        WeatherRiskProperties enabledProperties = new WeatherRiskProperties();
        enabledProperties.getVisibility().setEnabled(true);
        RiskAssessmentEngine enabledEngine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                weatherContextHolder,
                enabledProperties,
                new WeatherAlertProperties()
        );
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");
        CpaTcpaResult cpaResult = cpaTcpa(0.55, 300.0);

        TargetRiskAssessment disabled = disabledEngine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId());
        TargetRiskAssessment enabled = enabledEngine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId());

        assertThat(disabled.getRiskLevel()).isEqualTo(RiskConstants.SAFE);
        assertThat(enabled.getRiskScore()).isGreaterThanOrEqualTo(disabled.getRiskScore());
    }

    @Test
    void stormPenaltyAddsToRiskScoreWhenEnabled() {
        WeatherContextHolder weatherContextHolder = new WeatherContextHolder();
        weatherContextHolder.update(weather("STORM", 1.5, 7), List.of());
        WeatherRiskProperties weatherRiskProperties = new WeatherRiskProperties();
        weatherRiskProperties.getStorm().setEnabled(true);
        RiskAssessmentEngine stormEngine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                weatherContextHolder,
                weatherRiskProperties,
                new WeatherAlertProperties()
        );
        RiskAssessmentEngine baselineEngine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                weatherContextHolder,
                new WeatherRiskProperties(),
                new WeatherAlertProperties()
        );
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");
        CpaTcpaResult cpaResult = cpaTcpa(0.2, 360.0);

        double baselineScore = baselineEngine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId())
                .getRiskScore();
        double stormScore = stormEngine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId())
                .getRiskScore();

        assertThat(stormScore).isCloseTo(baselineScore + 0.15, within(1e-9));
        assertThat(stormScore).isLessThanOrEqualTo(1.0);
    }

    @Test
    void hydrologyPenaltyDisabledKeepsBaselineRiskScoreAndLevel() {
        HydrologyContextService hydrologyService = mock(HydrologyContextService.class);
        when(hydrologyService.resolve(anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(new HydrologyContext(8.3, 0.0, null));
        RiskAssessmentEngine engine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                new WeatherContextHolder(),
                new WeatherRiskProperties(),
                new WeatherAlertProperties(),
                hydrologyService,
                new HydrologyRiskProperties()
        );
        RiskAssessmentEngine baselineEngine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");
        CpaTcpaResult cpaResult = cpaTcpa(0.2, 360.0);

        TargetRiskAssessment baseline = baselineEngine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId());
        TargetRiskAssessment withDisabledHydrology = engine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId());

        assertThat(withDisabledHydrology.getRiskScore()).isEqualTo(baseline.getRiskScore());
        assertThat(withDisabledHydrology.getRiskLevel()).isEqualTo(baseline.getRiskLevel());
    }

    @Test
    void hydrologyPenaltyIncreasesRiskScoreWithoutRaisingRiskLevel() {
        HydrologyContextService hydrologyService = mock(HydrologyContextService.class);
        when(hydrologyService.resolve(anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(new HydrologyContext(8.3, 0.0, null));
        HydrologyRiskProperties hydrologyRiskProperties = new HydrologyRiskProperties();
        hydrologyRiskProperties.setEnabled(true);
        RiskAssessmentEngine engine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                new WeatherContextHolder(),
                new WeatherRiskProperties(),
                new WeatherAlertProperties(),
                hydrologyService,
                hydrologyRiskProperties
        );
        RiskAssessmentEngine baselineEngine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");
        CpaTcpaResult cpaResult = cpaTcpa(0.55, 300.0);

        TargetRiskAssessment baseline = baselineEngine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId());
        TargetRiskAssessment withHydrology = engine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId());

        assertThat(withHydrology.getRiskScore()).isGreaterThan(baseline.getRiskScore());
        assertThat(withHydrology.getRiskLevel()).isEqualTo(baseline.getRiskLevel());
    }

    @Test
    void hydrologyUnavailableDoesNotAdjustRisk() {
        HydrologyContextService hydrologyService = mock(HydrologyContextService.class);
        when(hydrologyService.resolve(anyDouble(), anyDouble(), anyDouble())).thenReturn(null);
        HydrologyRiskProperties hydrologyRiskProperties = new HydrologyRiskProperties();
        hydrologyRiskProperties.setEnabled(true);
        RiskAssessmentEngine engine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                new WeatherContextHolder(),
                new WeatherRiskProperties(),
                new WeatherAlertProperties(),
                hydrologyService,
                hydrologyRiskProperties
        );
        RiskAssessmentEngine baselineEngine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");
        CpaTcpaResult cpaResult = cpaTcpa(0.2, 360.0);

        TargetRiskAssessment baseline = baselineEngine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId());
        TargetRiskAssessment unavailable = engine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId());

        assertThat(unavailable.getRiskScore()).isEqualTo(baseline.getRiskScore());
        assertThat(unavailable.getRiskLevel()).isEqualTo(baseline.getRiskLevel());
    }

    @Test
    void highSeaStateTriggersStormPenaltyWithoutStormCode() {
        WeatherContextHolder weatherContextHolder = new WeatherContextHolder();
        weatherContextHolder.update(weather("RAIN", 3.0, 7), List.of());
        WeatherRiskProperties weatherRiskProperties = new WeatherRiskProperties();
        weatherRiskProperties.getStorm().setEnabled(true);
        RiskAssessmentEngine engine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                weatherContextHolder,
                weatherRiskProperties,
                new WeatherAlertProperties()
        );
        RiskAssessmentEngine baselineEngine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                weatherContextHolder,
                new WeatherRiskProperties(),
                new WeatherAlertProperties()
        );
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");
        CpaTcpaResult cpaResult = cpaTcpa(0.2, 360.0);

        double baseline = baselineEngine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId())
                .getRiskScore();
        double withStorm = engine.consume(own, List.of(own, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId())
                .getRiskScore();

        assertThat(withStorm).isGreaterThan(baseline);
    }

    @Test
    void staleWeatherDoesNotAdjustRisk() {
        WeatherContextHolder weatherContextHolder = new WeatherContextHolder();
        weatherContextHolder.update(weather("FOG", 0.8, 2), List.of());
        WeatherRiskProperties weatherRiskProperties = new WeatherRiskProperties();
        weatherRiskProperties.getVisibility().setEnabled(true);
        WeatherAlertProperties weatherAlertProperties = new WeatherAlertProperties();
        // -1 makes the freshness window end in the future, forcing the current snapshot to be stale.
        weatherAlertProperties.setStaleThresholdSeconds(-1);
        RiskAssessmentEngine engine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                weatherContextHolder,
                weatherRiskProperties,
                weatherAlertProperties
        );
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        RiskAssessmentResult result = engine.consume(
                own,
                List.of(own, target),
                Map.of(target.getId(), cpaTcpa(0.55, 300.0)),
                null,
                null,
                null
        );

        assertThat(result.getTargetAssessment(target.getId()).getRiskLevel()).isEqualTo(RiskConstants.SAFE);
    }

    @Test
    void regionalWeatherOnlyAdjustsWhenOwnShipIsInsideFogZone() {
        WeatherContextHolder weatherContextHolder = new WeatherContextHolder();
        weatherContextHolder.update(
                weather("CLEAR", 10.0, 1),
                List.of(new WeatherZoneContext(
                        "fog-zone",
                        "FOG",
                        0.8,
                        0.0,
                        null,
                        null,
                        2,
                        Instant.now(),
                        new WeatherZoneContext.ZoneGeometry("Polygon", List.of(List.of(
                                List.of(119.9, 29.9),
                                List.of(120.1, 29.9),
                                List.of(120.1, 30.1),
                                List.of(119.9, 30.1),
                                List.of(119.9, 29.9)
                        )))
                ))
        );
        WeatherRiskProperties weatherRiskProperties = new WeatherRiskProperties();
        weatherRiskProperties.getVisibility().setEnabled(true);
        RiskAssessmentEngine engine = createEngine(
                new RiskAssessmentProperties(),
                new DomainPenetrationCalculator(),
                weatherContextHolder,
                weatherRiskProperties,
                new WeatherAlertProperties()
        );
        ShipStatus ownInside = ship("own");
        ShipStatus ownOutside = ShipStatus.builder()
                .id("own")
                .longitude(121.0).latitude(31.0)
                .sog(10.0).cog(90.0).heading(90.0).confidence(1.0)
                .build();
        ShipStatus target = ship("target-1");
        CpaTcpaResult cpaResult = cpaTcpa(0.55, 300.0);

        TargetRiskAssessment inside = engine.consume(ownInside, List.of(ownInside, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId());
        TargetRiskAssessment outside = engine.consume(ownOutside, List.of(ownOutside, target), Map.of(target.getId(), cpaResult), null, null, null)
                .getTargetAssessment(target.getId());

        assertThat(inside.getRiskLevel()).isEqualTo(RiskConstants.CAUTION);
        assertThat(outside.getRiskLevel()).isEqualTo(RiskConstants.SAFE);
    }

    private WeatherContext weather(String weatherCode, Double visibilityNm, Integer seaState) {
        return new WeatherContext(
                weatherCode,
                visibilityNm,
                0.0,
                null,
                null,
                seaState,
                Instant.now()
        );
    }

    @Test
    void parallelShipsWithCpaValidFalse_shouldBeSafe() {
        // cpaValid=false: relative motion too small to determine convergence.
        // Even inside ALARM distance threshold, no approaching trend → riskLevel must be SAFE.
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        CpaTcpaResult parallelResult = CpaTcpaResult.builder()
                .targetMmsi("target-1")
                .cpaDistance(GeoUtils.nmToMeters(0.25)) // within ALARM threshold
                .tcpaTime(0)
                .isApproaching(false)
                .cpaValid(false)
                .build();

        RiskAssessmentResult result = engine.consume(own, List.of(own, target), Map.of(target.getId(), parallelResult), null, null, null);
        assertThat(result.getTargetAssessment(target.getId()).getRiskLevel()).isEqualTo(RiskConstants.SAFE);
    }

    @Test
    void targetInsideSafetyDomainWithoutSeparatingTrend_shouldBeAlarm() {
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        CpaTcpaResult parallelResult = CpaTcpaResult.builder()
                .targetMmsi("target-1")
                .cpaDistance(GeoUtils.nmToMeters(1.5))
                .tcpaTime(1800)
                .isApproaching(false)
                .cpaValid(false)
                .build();

        ShipDomainResult domain = ShipDomainResult.builder()
                .foreNm(0.2)
                .aftNm(0.2)
                .portNm(0.2)
                .stbdNm(0.2)
                .shapeType(ShipDomainResult.SHAPE_ELLIPSE)
                .build();

        RiskAssessmentResult result = engine.consume(
                own,
                List.of(own, target),
                Map.of(target.getId(), parallelResult),
                domain,
                null,
                null
        );

        assertThat(result.getTargetAssessment(target.getId()).getRiskLevel()).isEqualTo(RiskConstants.ALARM);
    }

    @Test
    void targetInsideSafetyDomainButSeparating_shouldUseWarningFloor() {
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        CpaTcpaResult separatingResult = CpaTcpaResult.builder()
                .targetMmsi("target-1")
                .cpaDistance(GeoUtils.nmToMeters(1.5))
                .tcpaTime(-20.0)
                .isApproaching(false)
                .cpaValid(true)
                .build();

        ShipDomainResult domain = ShipDomainResult.builder()
                .foreNm(0.2)
                .aftNm(0.2)
                .portNm(0.2)
                .stbdNm(0.2)
                .shapeType(ShipDomainResult.SHAPE_ELLIPSE)
                .build();

        RiskAssessmentResult result = engine.consume(
                own,
                List.of(own, target),
                Map.of(target.getId(), separatingResult),
                domain,
                null,
                null
        );

        assertThat(result.getTargetAssessment(target.getId()).getRiskLevel()).isEqualTo(RiskConstants.WARNING);
    }

    @Test
    void tinyDomainPenetration_shouldNotTriggerRiskFloor() {
        DomainPenetrationCalculator tinyPenetrationCalculator = new DomainPenetrationCalculator() {
            @Override
            public Double calculate(ShipStatus ownShip, ShipStatus targetShip, ShipDomainResult domainResult) {
                return 1e-7;
            }
        };
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties(), tinyPenetrationCalculator);
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        RiskAssessmentResult result = engine.consume(
                own,
                List.of(own, target),
                Map.of(target.getId(), cpaTcpa(1.5, 1800.0)),
                ShipDomainResult.builder()
                        .foreNm(0.2)
                        .aftNm(0.2)
                        .portNm(0.2)
                        .stbdNm(0.2)
                        .shapeType(ShipDomainResult.SHAPE_ELLIPSE)
                        .build(),
                null,
                null
        );

        assertThat(result.getTargetAssessment(target.getId()).getRiskLevel()).isEqualTo(RiskConstants.SAFE);
    }

    @Test
    void missingMotionDataIsSafeButNotDeterminable() {
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        CpaTcpaResult missing = CpaTcpaResult.builder()
                .targetMmsi("target-1")
                .cpaDistance(GeoUtils.nmToMeters(0.25))
                .tcpaTime(0)
                .isApproaching(false)
                .cpaValid(false)
                .unavailableReason(CpaUnavailableReason.MOTION_DATA_UNAVAILABLE)
                .build();

        TargetRiskAssessment assessment = engine.consume(own, List.of(own, target),
                Map.of(target.getId(), missing), null, null, null).getTargetAssessment(target.getId());

        assertThat(assessment.getRiskLevel()).isEqualTo(RiskConstants.SAFE);
        assertThat(assessment.isRiskDeterminable()).isFalse();
    }

    @Test
    void noRelativeMotionIsSafeAndDeterminable() {
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        CpaTcpaResult parallel = CpaTcpaResult.builder()
                .targetMmsi("target-1")
                .cpaDistance(GeoUtils.nmToMeters(0.25))
                .tcpaTime(0)
                .isApproaching(false)
                .cpaValid(false)
                .unavailableReason(CpaUnavailableReason.NO_RELATIVE_MOTION)
                .build();

        TargetRiskAssessment assessment = engine.consume(own, List.of(own, target),
                Map.of(target.getId(), parallel), null, null, null).getTargetAssessment(target.getId());

        assertThat(assessment.getRiskLevel()).isEqualTo(RiskConstants.SAFE);
        assertThat(assessment.isRiskDeterminable()).isTrue();
    }

    @Test
    void missingMotionDataInsideSafetyDomainKeepsAlarmAndIsDeterminable() {
        // 船域侵入单凭位置即可判定 ALARM，此时等级本身可信。
        RiskAssessmentEngine engine = createEngine(new RiskAssessmentProperties());
        ShipStatus own = ship("own");
        ShipStatus target = ship("target-1");

        CpaTcpaResult missing = CpaTcpaResult.builder()
                .targetMmsi("target-1")
                .cpaDistance(GeoUtils.nmToMeters(1.5))
                .tcpaTime(0)
                .isApproaching(false)
                .cpaValid(false)
                .unavailableReason(CpaUnavailableReason.MOTION_DATA_UNAVAILABLE)
                .build();
        ShipDomainResult domain = ShipDomainResult.builder()
                .foreNm(0.2).aftNm(0.2).portNm(0.2).stbdNm(0.2)
                .shapeType(ShipDomainResult.SHAPE_ELLIPSE)
                .build();

        TargetRiskAssessment assessment = engine.consume(own, List.of(own, target),
                Map.of(target.getId(), missing), domain, null, null).getTargetAssessment(target.getId());

        assertThat(assessment.getRiskLevel()).isEqualTo(RiskConstants.ALARM);
        assertThat(assessment.isRiskDeterminable()).isTrue();
    }
}
