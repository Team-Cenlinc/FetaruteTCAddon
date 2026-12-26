package org.fetarute.fetaruteTCAddon.inspector;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.drive.crew.SiteExaminer;
import org.fetarute.fetaruteTCAddon.drive.hud.DriveSidebarRows;

/** 列检员的快捷栏样子、侧边栏与 Boss 栏内容。本类不依赖服务器对象。 */
final class InspectorDisplay {

  private static final String BAR = "inspector.bar.";
  private static final String LABEL = "inspector.sidebar.label.";
  private static final String VALUE = "inspector.sidebar.value.";

  private InspectorDisplay() {}

  /**
   * 快捷栏按钮此刻的样子。
   *
   * @param protecting 防护设着
   */
  record View(boolean protecting) {}

  /** 检查点在作业单上的状态。 */
  enum PointState {
    /** 未敲：琥珀色。 */
    PENDING,
    /** 已敲：白色。 */
    KNOCKED,
    /** 正在修：黄色。 */
    REPAIRING,
    /** 已处理：绿色。 */
    TREATED,
    /** 复盘·判对：绿色。 */
    RIGHT,
    /** 复盘·漏判：红色。 */
    MISSED,
    /** 复盘·误判：黄色。 */
    FALSE_CALL,
    /** 复盘·没敲的好点（防护超时时也包括没敲的点）：灰色。 */
    SKIPPED
  }

  /**
   * 单上的一个点，要画的样子。
   *
   * @param index 单上的序号
   * @param spot 位置
   * @param state 状态
   */
  record PointMark(int index, InspectorWorld.Spot spot, PointState state) {}

  /**
   * 列检员身边要画的标记。
   *
   * @param trainName 当前这一列
   * @param head 车头
   * @param forwardX 车头朝向
   * @param forwardZ 车头朝向
   * @param flashing 这列车要不要闪：还没设防护时闪给列检员看是哪一列
   * @param points 作业单上的点；没设防护时为空
   */
  record Marks(
      String trainName,
      InspectorWorld.Spot head,
      double forwardX,
      double forwardZ,
      boolean flashing,
      List<PointMark> points) {
    Marks {
      points = points == null ? List.of() : List.copyOf(points);
    }
  }

  /** 当前这一列此刻在做什么。 */
  enum State {
    /** 车正在出库。 */
    WAITING_TRAIN,
    /** 车已到，该去设防护。 */
    GO_PROTECT,
    /** 防护设着，敲作业单上的点。 */
    INSPECTING,
    /** 首列教学已经敲出故障，先指导处置，再提示撤防。 */
    LEARN_LOCAL,
    LEARN_REPAIR,
    /** 都敲完了，该回车头撤防护。 */
    GO_WITHDRAW;

    String key() {
      return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
  }

  /**
   * 当前这一列。
   *
   * @param train 车次
   * @param track 股道号（节点写法的末段）
   * @param state 在做什么
   * @param returning 是否为回库检查
   * @param seconds 距离出库或回收还有几秒，过了为负
   * @param knocked 已敲几个点
   * @param total 单上几个点
   */
  record TrainRow(
      String train,
      String track,
      State state,
      boolean returning,
      long seconds,
      int knocked,
      int total) {}

  /**
   * 正按住的动作的进度。
   *
   * @param key 操作提示的语言键末段
   * @param remaining 到下一次操作的剩余秒数，向上取整
   * @param progress 进度（0–1）
   */
  record Holding(String key, long remaining, float progress) {}

  /**
   * 侧边栏与 Boss 栏的内容。
   *
   * @param depot 车库代码
   * @param progress 考官记录的进度，普通值守为空
   * @param quizSeconds 当前听音题剩余秒数，向上取整，没有待答题时为 0
   * @param current 当前这一列；歇着时为空
   * @param holding 正按住的动作；没有时为空
   * @param restSeconds 手上没车时还要歇几秒才排下一列；已歇够时为 0
   * @param restTotalSeconds 办完一列要歇的总秒数
   * @param trains 亲手检完的车
   * @param points 此刻的评分
   * @param grade 此刻的评级
   * @param reviewSeconds 复盘还亮几秒；不在复盘时为 0
   */
  record Snapshot(
      String depot,
      Optional<SiteExaminer.Progress> progress,
      long quizSeconds,
      Optional<TrainRow> current,
      Optional<Holding> holding,
      long restSeconds,
      int restTotalSeconds,
      int trains,
      int points,
      String grade,
      long reviewSeconds) {}

  /**
   * Boss 栏。
   *
   * @param key 语言键
   * @param values 占位符
   * @param progress 进度（0–1）
   * @param urgent 要马上动手
   */
  record Bar(String key, Map<String, String> values, float progress, boolean urgent) {}

  /** Boss 栏此刻的内容。 */
  static Bar bar(Snapshot snapshot, int leadSeconds) {
    if (snapshot.quizSeconds() > 0) {
      return new Bar(
          BAR + "quiz",
          Map.of("seconds", String.valueOf(snapshot.quizSeconds())),
          fraction(snapshot.quizSeconds(), InspectorService.QUIZ_SECONDS),
          false);
    }
    if (snapshot.holding().isPresent()) {
      Holding holding = snapshot.holding().get();
      return new Bar(
          BAR + holding.key(),
          Map.of("remaining", String.valueOf(holding.remaining())),
          holding.progress(),
          false);
    }
    boolean noTrainYet =
        snapshot.current().isEmpty() || snapshot.current().get().state() == State.WAITING_TRAIN;
    if (snapshot.reviewSeconds() > 0 && noTrainYet) {
      return new Bar(
          BAR + (snapshot.restSeconds() > 0 ? "review-next" : "review"),
          Map.of("seconds", String.valueOf(snapshot.reviewSeconds())),
          1.0f,
          false);
    }
    if (snapshot.current().isEmpty()) {
      return snapshot.restSeconds() > 0
          ? new Bar(
              BAR + "rest-next",
              Map.of("seconds", String.valueOf(snapshot.restSeconds())),
              fraction(snapshot.restSeconds(), snapshot.restTotalSeconds()),
              false)
          : new Bar(BAR + "idle", Map.of(), 1.0f, false);
    }
    TrainRow row = snapshot.current().get();
    return new Bar(
        BAR
            + (row.returning()
                    && row.state() != State.LEARN_LOCAL
                    && row.state() != State.LEARN_REPAIR
                ? "return-"
                : "")
            + row.state().key(),
        Map.of(
            "train", row.train(),
            "track", row.track(),
            "seconds", String.valueOf(Math.max(0L, row.seconds())),
            "knocked", String.valueOf(row.knocked()),
            "total", String.valueOf(row.total())),
        fraction(
            Math.max(0L, row.seconds()),
            row.returning() ? InspectorService.RETURN_SECONDS : leadSeconds),
        row.state() == State.GO_PROTECT || row.seconds() <= 0L);
  }

  private static float fraction(long seconds, int total) {
    return total <= 0 ? 1.0f : Math.max(0.0f, Math.min(1.0f, seconds / (float) total));
  }

  /** 侧边栏各行：一行只写一件事、值都很短。 */
  static List<DriveSidebarRows.Row> rows(Snapshot snapshot) {
    List<DriveSidebarRows.Row> rows = new ArrayList<>();
    rows.add(
        row(
            "mode",
            snapshot.progress().map(p -> p.practice() ? "practice" : "exam").orElse("regular"),
            Map.of()));
    snapshot
        .current()
        .ifPresentOrElse(
            train -> {
              rows.add(row("train", "train", Map.of("train", train.train())));
              rows.add(row("track", "track", Map.of("track", train.track())));
              rows.add(
                  train.state() == State.WAITING_TRAIN && snapshot.reviewSeconds() > 0
                      ? idleWork(snapshot)
                      : row(
                          "work",
                          train.state().key(),
                          Map.of("seconds", String.valueOf(Math.max(0L, train.seconds())))));
              rows.add(
                  row(
                      train.returning() ? "reclaim" : "departure",
                      "seconds",
                      Map.of("seconds", String.valueOf(Math.max(0L, train.seconds())))));
              if (train.total() > 0) {
                rows.add(
                    row(
                        "points",
                        "points",
                        Map.of(
                            "knocked",
                            String.valueOf(train.knocked()),
                            "total",
                            String.valueOf(train.total()))));
              }
            },
            () -> rows.add(idleWork(snapshot)));
    snapshot
        .progress()
        .ifPresentOrElse(
            p -> {
              rows.add(
                  row(
                      "trains",
                      "progress",
                      Map.of(
                          "n",
                          String.valueOf(p.completed()),
                          "max",
                          String.valueOf(p.required()))));
              rows.add(row("quiz", p.drillDone() ? "quiz-done" : "quiz-pending", Map.of()));
            },
            () ->
                rows.add(
                    row("trains", "trains", Map.of("trains", String.valueOf(snapshot.trains())))));
    rows.add(
        new DriveSidebarRows.Row(
            "drive.sidebar.label.score",
            "drive.sidebar.value.score",
            Map.of("points", String.valueOf(snapshot.points()), "grade", snapshot.grade())));
    return rows;
  }

  /** 空档中答题或复盘时，侧边栏与顶部提示使用相同的优先级。 */
  private static DriveSidebarRows.Row idleWork(Snapshot snapshot) {
    if (snapshot.quizSeconds() > 0) {
      return row("work", "quiz", Map.of("seconds", String.valueOf(snapshot.quizSeconds())));
    }
    if (snapshot.reviewSeconds() > 0) {
      return row("work", "review", Map.of("seconds", String.valueOf(snapshot.reviewSeconds())));
    }
    return snapshot.restSeconds() > 0
        ? row("work", "rest", Map.of("seconds", String.valueOf(snapshot.restSeconds())))
        : row("work", "no-train", Map.of());
  }

  private static DriveSidebarRows.Row row(String label, String value, Map<String, String> values) {
    return new DriveSidebarRows.Row(LABEL + label, VALUE + value, values);
  }
}
