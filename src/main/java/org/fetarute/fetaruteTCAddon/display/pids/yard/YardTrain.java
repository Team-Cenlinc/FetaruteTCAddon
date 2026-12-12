package org.fetarute.fetaruteTCAddon.display.pids.yard;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;

/**
 * 一列调度列车此刻的位置，供站场图定位车身；车次窗信息只在车身落在站场图上时才查，查过一次就记住。
 *
 * @param name 列车名
 * @param cars 各节车厢定位用的方块，按编组顺序：普通轨道为车厢所在的轨道方块；TCC 的轨道方块整段挂在节点上，不代表车厢在哪，取车厢实际位置所在的方块
 * @param rails 各节车厢所在的轨道方块，与 {@code cars} 一一对应；车厢位置在调度图上找不到时退回按它定位
 * @param details 车次窗信息
 */
public record YardTrain(
    String name,
    List<RailFootprintCell> cars,
    List<RailFootprintCell> rails,
    Supplier<Details> details) {

  public YardTrain {
    Objects.requireNonNull(name, "name");
    cars = List.copyOf(cars);
    rails = List.copyOf(rails);
    if (rails.size() != cars.size()) {
      throw new IllegalArgumentException("rails 与 cars 须一一对应");
    }
    Objects.requireNonNull(details, "details");
    details = details instanceof Once ? details : new Once(details);
  }

  /** 车厢都按所在的轨道方块定位（普通轨道）。 */
  public YardTrain(String name, List<RailFootprintCell> cars, Supplier<Details> details) {
    this(name, cars, cars, details);
  }

  /** 车次窗信息已知的列车。 */
  public YardTrain(
      String name,
      String label,
      Optional<Integer> lineColor,
      long delaySeconds,
      List<RailFootprintCell> cars) {
    this(name, cars, () -> new Details(label, lineColor, delaySeconds));
  }

  /**
   * 车次窗信息。
   *
   * @param label 车次窗文字：自动生成的列车名取末尾 4 位序号（{@code TrainNameFormatter#sequence}），别的名字取车次号，都没有时为列车名
   * @param lineColor 线路色；查不到时为空
   * @param delaySeconds 晚点秒数（早到为负）；不按表运行时为 0
   */
  public record Details(String label, Optional<Integer> lineColor, long delaySeconds) {
    public Details {
      Objects.requireNonNull(label, "label");
      lineColor = lineColor == null ? Optional.empty() : lineColor;
    }
  }

  /** 第一次取时才查，之后记住结果（只在主线程用）。 */
  private static final class Once implements Supplier<Details> {
    private Supplier<Details> source;
    private Details value;

    Once(Supplier<Details> source) {
      this.source = source;
    }

    @Override
    public Details get() {
      if (value == null) {
        value = Objects.requireNonNull(source.get(), "details");
        source = null;
      }
      return value;
    }
  }
}
