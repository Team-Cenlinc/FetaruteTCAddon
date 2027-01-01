package org.fetarute.fetaruteTCAddon.display.pids;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDirectory;

/**
 * 线路运行状况屏按运营商轮播：轮哪几家、第几轮放哪一家的第几页。
 *
 * <p>只轮同公司或同车站组的运营商，按当前目录跳过已失效的选择；一家也不剩时只显示屏幕所属的运营商。 每家分自己的页（线路多时几页），依次放完一家再到下一家；
 * 按屏幕的线路过滤一条线路也没有的那家跳过（都没有时放第一家，写过滤没有匹配的线路）。
 */
public final class PidsStatusRotation {

  private PidsStatusRotation() {}

  /** 轮播可选同公司的运营商，绑站后还可选同枢纽的其他运营商。到发范围只管到发页， 因此单独的线路状况屏也能按绑定站选场。多个成员站属于同一家时只列一次。 */
  static List<String> choices(PidsScreen screen, PidsDirectory directory) {
    var own = screen.operatorCode();
    if (own.isEmpty()) {
      return List.of();
    }
    var codes = new LinkedHashSet<String>();
    codes.add(own.get());
    screen
        .station()
        .flatMap(directory::stationGroup)
        .ifPresent(group -> group.members().forEach(station -> codes.add(station.operatorCode())));
    directory
        .companyOfOperator(own.get())
        .ifPresent(company -> codes.addAll(directory.operatorsOfCompany(company)));
    return codes.stream().filter(code -> directory.operatorName(code).isPresent()).toList();
  }

  /** 仅按已选顺序轮播。成员离组或运营商删除后，无需重绑屏幕即可停止显示。 */
  public static List<String> operators(PidsScreen screen, PidsDirectory directory) {
    return effective(screen, screen.rotation().isEmpty() ? List.of() : choices(screen, directory));
  }

  /** 菜单、补全和下一次编辑都以屏上实际播放的清单为准，避免离组的旧选择挤掉默认运营商。 */
  public static List<String> effective(PidsScreen screen, List<String> choices) {
    var selected = screen.rotation().stream().filter(choices::contains).toList();
    return selected.isEmpty() ? screen.operatorCode().stream().toList() : selected;
  }

  /**
   * 第 {@code round} 轮放哪一家的第几页。
   *
   * @param operator 那一家在轮播清单里的下标
   * @param page 那一家的第几页（0 起）
   * @param shown 有线路可放的几家在轮播清单里的下标，按轮播顺序（页头的轮播标签用）
   */
  public record Slot(int operator, int page, List<Integer> shown) {

    public Slot {
      shown = List.copyOf(shown);
    }

    /** 那一家在有线路可放的几家里排第几。 */
    public int position() {
      return shown.indexOf(operator);
    }
  }

  /**
   * @param pages 各家按线路过滤后分几页；没有线路可放时为 0
   * @param round 按时钟数的轮次
   */
  public static Slot slot(List<Integer> pages, long round) {
    List<Integer> shown = new ArrayList<>();
    int total = 0;
    for (int i = 0; i < pages.size(); i++) {
      if (pages.get(i) > 0) {
        shown.add(i);
        total += pages.get(i);
      }
    }
    if (total == 0) {
      return new Slot(0, 0, List.of(0));
    }
    long left = Math.floorMod(round, total);
    for (int position = 0; position < shown.size(); position++) {
      int operator = shown.get(position);
      int count = pages.get(operator);
      if (left < count) {
        return new Slot(operator, (int) left, shown);
      }
      left -= count;
    }
    throw new IllegalStateException("轮播页数算错: " + pages + " round=" + round);
  }
}
