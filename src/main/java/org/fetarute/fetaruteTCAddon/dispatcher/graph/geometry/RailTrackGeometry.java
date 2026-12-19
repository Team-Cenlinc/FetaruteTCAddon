package org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry;

import java.util.Map;
import java.util.Objects;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;

/**
 * 建图时取得的区间几何凭据：足迹方块到 TCC 几何摘要。
 *
 * <p>普通轨道也记录明确的无 TCC 证据，才能发现后来新增的交叉轨道。空映射表示缺证据，不能用当前现场补写为旧图背书。 摘要仅描述轨道几何与连接，不包含玩家、列车、当前道岔选择或牌子文本。
 */
public record RailTrackGeometry(Map<RailFootprintCell, String> cells) {
  public RailTrackGeometry {
    Objects.requireNonNull(cells, "cells");
    cells = Map.copyOf(cells);
    if (cells.values().stream().anyMatch(String::isBlank)) {
      throw new IllegalArgumentException("几何摘要不能为空");
    }
  }
}
