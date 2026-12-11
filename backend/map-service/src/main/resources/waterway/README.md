# 武汉段长江分河段下行方位表

`wuhan-reaches.csv` 复制自论文仓库 `analysis/claude/experiments/reach_bearings/reach_bearings.csv`（2026-12-11），
由 `trajectory-service/results/figures/fig_traffic_density.png` 的真实 AIS 航迹叠加图数字化主航迹线后每 2 km 分段求得。

- 76 段，约 151 km，按下行顺序排列；`downstream_bearing_deg` 为下行方位（真北起顺时针）
- `bend`：段内偏差大于 10° 或与下一段转角大于 30° 的弯道段，方位可靠性较低
- `edge`：靠近图幅东西边界的段
- 精度约每像素 154 m × 179 m，只含主航迹，不含汊道、汉江和港池

用途：`WaterwayReachTable` 判断本船是否位于内河河段（到段中心线距离不超过
`llm.graph.inland-corridor-half-width-meters`，默认 1500 m），并据下行方位判定上行、下行、横越，
供规则查询工具与规则备用提示改用《内河避碰规则》。表外位置继续使用 COLREGS。
