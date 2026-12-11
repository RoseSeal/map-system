package com.whut.map.map_service.llm.agent.graph.waterway;

import com.whut.map.map_service.shared.util.GeoUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * 分河段下行方位表（长江武汉段，主航迹线每 2 km 一段）。
 * 一个位置到某段中心线的距离不超过走廊半宽时，认为该位置在内河河段内，取最近的一段。
 * 表中没有的位置（海区、汉江、汊道、港池等）返回空，调用方应继续使用 COLREGS。
 */
public class WaterwayReachTable {

    private final List<WaterwayReach> reaches;
    private final double corridorHalfWidthMeters;

    public WaterwayReachTable(List<WaterwayReach> reaches, double corridorHalfWidthMeters) {
        this.reaches = List.copyOf(reaches);
        this.corridorHalfWidthMeters = corridorHalfWidthMeters;
    }

    public static WaterwayReachTable empty() {
        return new WaterwayReachTable(Collections.emptyList(), 0.0);
    }

    public boolean isEmpty() {
        return reaches.isEmpty();
    }

    public List<WaterwayReach> reaches() {
        return reaches;
    }

    public double corridorHalfWidthMeters() {
        return corridorHalfWidthMeters;
    }

    /**
     * 返回距离该位置最近、且距离不超过走廊半宽的河段。
     */
    public Optional<WaterwayReach> locate(double lat, double lon) {
        if (!Double.isFinite(lat) || !Double.isFinite(lon)) {
            return Optional.empty();
        }
        WaterwayReach best = null;
        double bestDist = Double.MAX_VALUE;
        for (WaterwayReach reach : reaches) {
            double dist = distanceToSegmentMeters(lat, lon, reach);
            if (dist < bestDist) {
                bestDist = dist;
                best = reach;
            }
        }
        if (best == null || bestDist > corridorHalfWidthMeters) {
            return Optional.empty();
        }
        return Optional.of(best);
    }

    /**
     * 按与河段下行方位的夹角 α 判定航行方式：α ≤ downboundMaxDeg 为下行，α ≥ upboundMinDeg 为上行，
     * crossingMinDeg ≤ α ≤ crossingMaxDeg 为横越，其余为待定。
     */
    public static NavigationMode navigationMode(double cogDeg, double downstreamBearingDeg,
                                                NavigationModeThresholds thresholds) {
        if (!Double.isFinite(cogDeg) || cogDeg < 0.0 || cogDeg >= 360.0) {
            return NavigationMode.UNDETERMINED;
        }
        double alpha = GeoUtils.angleDifference(cogDeg, downstreamBearingDeg);
        if (alpha <= thresholds.downboundMaxDeg()) {
            return NavigationMode.DOWNBOUND;
        }
        if (alpha >= thresholds.upboundMinDeg()) {
            return NavigationMode.UPBOUND;
        }
        if (alpha >= thresholds.crossingMinDeg() && alpha <= thresholds.crossingMaxDeg()) {
            return NavigationMode.CROSSING_RIVER;
        }
        return NavigationMode.UNDETERMINED;
    }

    /**
     * 读取 reach_bearings.csv 格式：首行为表头，需含 reach_id、lon_from、lat_from、lon_to、lat_to、
     * downstream_bearing_deg，可选 bend、edge（1 表示是）。
     */
    public static WaterwayReachTable fromCsv(InputStream in, double corridorHalfWidthMeters) throws IOException {
        List<WaterwayReach> result = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String header = reader.readLine();
            if (header == null) {
                throw new IllegalStateException("waterway reach table: empty file");
            }
            List<String> columns = Arrays.asList(stripBom(header).trim().split(",", -1));
            int idIdx = requiredColumn(columns, "reach_id");
            int lonFromIdx = requiredColumn(columns, "lon_from");
            int latFromIdx = requiredColumn(columns, "lat_from");
            int lonToIdx = requiredColumn(columns, "lon_to");
            int latToIdx = requiredColumn(columns, "lat_to");
            int bearingIdx = requiredColumn(columns, "downstream_bearing_deg");
            int bendIdx = columns.indexOf("bend");
            int edgeIdx = columns.indexOf("edge");

            String line;
            int lineNo = 1;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (line.isBlank()) {
                    continue;
                }
                String[] cells = line.split(",", -1);
                if (cells.length < columns.size()) {
                    throw new IllegalStateException("waterway reach table: line " + lineNo + " has too few columns");
                }
                try {
                    result.add(new WaterwayReach(
                            cells[idIdx].trim(),
                            Double.parseDouble(cells[lonFromIdx].trim()),
                            Double.parseDouble(cells[latFromIdx].trim()),
                            Double.parseDouble(cells[lonToIdx].trim()),
                            Double.parseDouble(cells[latToIdx].trim()),
                            Double.parseDouble(cells[bearingIdx].trim()),
                            flag(cells, bendIdx),
                            flag(cells, edgeIdx)
                    ));
                } catch (NumberFormatException e) {
                    throw new IllegalStateException("waterway reach table: invalid number on line " + lineNo, e);
                }
            }
        }
        return new WaterwayReachTable(result, corridorHalfWidthMeters);
    }

    // 点到河段中心线（起止点连线）的距离，在以该点为原点的局部平面上计算
    private static double distanceToSegmentMeters(double lat, double lon, WaterwayReach reach) {
        double[] a = GeoUtils.toLocalXY(lat, lon, reach.latFrom(), reach.lonFrom());
        double[] b = GeoUtils.toLocalXY(lat, lon, reach.latTo(), reach.lonTo());
        double abx = b[0] - a[0];
        double aby = b[1] - a[1];
        double len2 = abx * abx + aby * aby;
        double t = len2 > 0 ? -(a[0] * abx + a[1] * aby) / len2 : 0.0;
        t = Math.max(0.0, Math.min(1.0, t));
        double px = a[0] + t * abx;
        double py = a[1] + t * aby;
        return Math.hypot(px, py);
    }

    private static int requiredColumn(List<String> columns, String name) {
        int idx = columns.indexOf(name);
        if (idx < 0) {
            throw new IllegalStateException("waterway reach table: missing column '" + name + "'");
        }
        return idx;
    }

    private static boolean flag(String[] cells, int idx) {
        return idx >= 0 && "1".equals(cells[idx].trim());
    }

    private static String stripBom(String s) {
        return s.startsWith("﻿") ? s.substring(1) : s;
    }
}
