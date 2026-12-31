package org.fetarute.fetaruteTCAddon.display.pids;

import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.PlatformResolution;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopObserver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;
import org.fetarute.fetaruteTCAddon.display.pids.announce.PidsPlatformChanges;

/** 将两次采样之间的现场变化叠加到只读站牌上。调度回调只投递通知，主线程下一拍合并， 屏幕和广播首次读取时才投影一次。同一车站共用结果，不改写 ETA 的列车里程或全网站牌缓存。 */
final class PidsLiveUpdates implements StationStopObserver {
  /** 盖住后台旧站牌的最长返回窗口，丢失后续事件时仍能由常规采样接管。 */
  private static final int RETAIN_SECONDS = 30;

  /** 环线重复经停同一站时要分开处理，折返换交路后也不能沿用旧班状态。 */
  private record Stop(String train, String route, int index) {
    Stop {
      train = key(train);
      route = key(route);
    }
  }

  private static String key(String value) {
    return value.trim().toLowerCase(Locale.ROOT);
  }

  private enum Phase {
    SCHEDULED,
    APPROACH,
    WITHDRAWN,
    ARRIVED,
    DEPARTED
  }

  /** 分别记录事件时刻和看到的第一份更新采样。后续采样即使跑在后台站牌前面，也不能让旧事件重新生效。 */
  private static final class SampleBoundary {
    private final Instant at;
    private Optional<Instant> firstSample = Optional.empty();

    SampleBoundary(Instant at) {
      this.at = at;
    }
  }

  private static final class Change {
    private Phase phase = Phase.SCHEDULED;
    private Optional<String> platform = Optional.empty();
    private Optional<StationStopEvent> arrival = Optional.empty();
    private SampleBoundary boundary = new SampleBoundary(Instant.MIN);
    private Instant platformAt = Instant.MIN;
  }

  private static final class Board {
    private final Map<Stop, Change> changes = new HashMap<>();
    private Set<String> trains = Set.of();
    private long revision;
    private PidsSnapshot base;
    private PidsSnapshot shown;
  }

  private final ConcurrentLinkedQueue<Runnable> pending = new ConcurrentLinkedQueue<>();
  private final Map<PidsStationKey, Board> boards = new HashMap<>();
  private final Map<String, Set<PidsStationKey>> watching = new HashMap<>();
  private final Map<String, SampleBoundary> released = new HashMap<>();
  private final Set<PidsStationKey> dirty = new HashSet<>();
  private final InstantSource clock;
  private final PidsPlatformChanges platforms;
  private final Predicate<PidsRow> blocked;
  private final Function<String, Optional<Instant>> sampledAt;
  private final BiFunction<PidsStationKey, StationStopEvent, Optional<PidsRow>> missing;
  private Instant nextCleanup = Instant.MIN;
  private Set<String> followers = Set.of();

  PidsLiveUpdates(
      InstantSource clock,
      PidsPlatformChanges platforms,
      Predicate<PidsRow> blocked,
      Function<String, Optional<Instant>> sampledAt,
      BiFunction<PidsStationKey, StationStopEvent, Optional<PidsRow>> missing) {
    this.clock = clock;
    this.platforms = platforms;
    this.blocked = blocked;
    this.sampledAt = sampledAt;
    this.missing = missing;
  }

  @Override
  public void onStationArrival(StationStopEvent event) {
    pending.add(() -> stop(event, Phase.ARRIVED));
  }

  @Override
  public void onStationDeparture(StationStopEvent event) {
    pending.add(() -> stop(event, Phase.DEPARTED));
  }

  private void stop(StationStopEvent event, Phase phase) {
    PidsPlatformNode.parse(event.nodeId())
        .ifPresent(
            node -> {
              Stop stop = new Stop(event.trainName(), event.routeKey(), event.stopIndex());
              Change change = change(node.station(), stop);
              // 到发时刻取自调度开始时，可能略早于同一拍里发出的放行、选台通知。
              // 只与已确认的到发比较，同一时刻以发车为准。
              if ((change.phase == Phase.ARRIVED || change.phase == Phase.DEPARTED)
                  && (event.at().isBefore(change.boundary.at)
                      || (change.phase == Phase.DEPARTED
                          && event.at().equals(change.boundary.at)))) {
                return;
              }
              change.boundary = new SampleBoundary(event.at());
              change.phase = phase;
              change.arrival = phase == Phase.ARRIVED ? Optional.of(event) : Optional.empty();
              change.platform = Optional.of(node.platform());
              dirty.add(node.station());
              // 短站距下可能已进入下一站的判定范围，等前站实际发车才显示。
              if (phase == Phase.DEPARTED) {
                approachChanged(stop.train(), Optional.of(event.at()));
              }
            });
  }

  @Override
  public void onStationApproach(
      String train, String route, int index, String nodeId, boolean entering) {
    Instant at = clock.instant();
    pending.add(
        () ->
            PidsPlatformNode.parse(nodeId)
                .ifPresent(
                    node -> {
                      Stop stop = new Stop(train, route, index);
                      Change change = change(node.station(), stop);
                      if (change.phase == Phase.ARRIVED
                          || change.phase == Phase.DEPARTED
                          || (change.phase != Phase.SCHEDULED && at.isBefore(change.boundary.at))) {
                        return;
                      }
                      change.phase = entering ? Phase.APPROACH : Phase.WITHDRAWN;
                      change.boundary = new SampleBoundary(at);
                      dirty.add(node.station());
                    }));
  }

  @Override
  public void onPlatformResolved(PlatformResolution resolution) {
    pending.add(
        () ->
            PidsPlatformNode.parse(resolution.node().value())
                .ifPresent(
                    node -> {
                      Stop stop =
                          new Stop(
                              resolution.trainName(),
                              resolution.routeKey(),
                              resolution.stopIndex());
                      Change change = change(node.station(), stop);
                      if (change.phase != Phase.ARRIVED
                          && change.phase != Phase.DEPARTED
                          && !resolution.at().isBefore(change.platformAt)) {
                        change.platform = Optional.of(node.platform());
                        change.platformAt = resolution.at();
                        if (change.phase == Phase.SCHEDULED) {
                          change.boundary = new SampleBoundary(resolution.at());
                        }
                        dirty.add(node.station());
                      }
                    }));
  }

  @Override
  public void onTrainHoldChanged(String train, boolean held) {
    Optional<Instant> resumed = held ? Optional.empty() : Optional.of(clock.instant());
    pending.add(() -> approachChanged(key(train), resumed));
  }

  /** 扣停和放行只唤醒已在进站范围内的屏幕。远端站仍按常规周期更新预计时间。 */
  private void approachChanged(String train, Optional<Instant> resumed) {
    for (var station : watching.getOrDefault(train, Set.of())) {
      Board board = boards.get(station);
      board.changes.forEach(
          (stop, change) -> {
            if (stop.train().equals(train) && change.phase == Phase.APPROACH) {
              // 扣停期间采到的 EN_ROUTE 不能挡住刚放行的进站提示。
              resumed
                  .filter(at -> at.isAfter(change.boundary.at))
                  .ifPresent(at -> change.boundary = new SampleBoundary(at));
              dirty.add(station);
            }
          });
      if (board.base != null
          && board.base.rows().stream()
              .anyMatch(
                  row ->
                      row.status() == PidsRow.Status.ARRIVING
                          && row.trainName().filter(train::equalsIgnoreCase).isPresent())) {
        dirty.add(station);
      }
    }
  }

  @Override
  public void onTrainReleased(String train, String reason) {
    Instant at = clock.instant();
    pending.add(
        () -> {
          String name = key(train);
          released.put(name, new SampleBoundary(at));
          for (var station : Set.copyOf(watching.getOrDefault(name, Set.of()))) {
            Board board = boards.get(station);
            board.changes.keySet().removeIf(stop -> stop.train().equals(name));
            if (!board.trains.contains(name)) {
              unwatch(name, station);
            }
            dirty.add(station);
          }
        });
  }

  private Change change(PidsStationKey station, Stop stop) {
    watching.computeIfAbsent(stop.train(), ignored -> new HashSet<>()).add(station);
    return boards
        .computeIfAbsent(station, ignored -> new Board())
        .changes
        .computeIfAbsent(stop, ignored -> new Change());
  }

  /** 显示和广播共用此判断，避免已经撤下的进站提示又被广播提前量触发。 */
  synchronized boolean approachBlocked(PidsRow row) {
    return (!followers.isEmpty()
            && row.trainName()
                .map(TrainNameNormalizer::normalizeKey)
                .filter(followers::contains)
                .isPresent())
        || blocked.test(row);
  }

  /** 同一份共享名单沿用到下次交接。只作废跟驰身份变化的车所涉及的进站投影，不更改 ETA 或停车时间线。 */
  private void refreshFollowers(Set<String> next) {
    if (followers.equals(next)) {
      return;
    }
    // 站牌按实际车名订阅，保护名单按逻辑名归并。只在名单变化时匹配一次，不能漏掉已缓存的拆编别名。
    for (String name : watching.keySet()) {
      String logical = TrainNameNormalizer.normalizeKey(name);
      if (followers.contains(logical) != next.contains(logical)) {
        approachChanged(name, Optional.empty());
      }
    }
    followers = Set.copyOf(next);
  }

  /** 每 tick 只消费变化，同站多次到发只递增一次版本；不在此处访问站牌、列车和存储。 */
  synchronized void flush(Set<String> followingTrains) {
    refreshFollowers(followingTrains);
    for (Runnable event; (event = pending.poll()) != null; ) {
      event.run();
    }
    Instant now = clock.instant();
    if (!now.isBefore(nextCleanup)) {
      Instant cutoff = now.minusSeconds(RETAIN_SECONDS);
      released.values().removeIf(release -> release.at.isBefore(cutoff));
      boards.forEach(
          (station, board) -> {
            if (board.changes.isEmpty()) {
              return;
            }
            for (var stop : List.copyOf(board.changes.keySet())) {
              Change change = board.changes.get(stop);
              if (change.boundary.at.isBefore(cutoff) && change.platformAt.isBefore(cutoff)) {
                board.changes.remove(stop);
                forgetUnused(station, board, stop.train());
                dirty.add(station);
              }
            }
          });
      nextCleanup = now.plusSeconds(5);
    }
    for (var station : dirty) {
      Board board = boards.get(station);
      board.revision++;
      board.shown = null;
    }
    dirty.clear();
  }

  /** 各屏独立记住已读版本，第一块屏的刷新不会消耗其余屏的通知。 */
  synchronized long revision(PidsStationKey station) {
    Board board = boards.get(station);
    return board == null ? 0L : board.revision;
  }

  /** 只在底图或版本变化时重建该站的行。订阅索引让扣停和卸载只触及列出该车的车站。 */
  synchronized PidsSnapshot project(PidsSnapshot base) {
    PidsStationKey station = base.station();
    Board board = boards.computeIfAbsent(station, ignored -> new Board());
    if (board.base == base && board.shown != null) {
      return board.shown;
    }
    List<PidsRow> rows = new ArrayList<>();
    Set<String> trains = new HashSet<>();
    for (PidsRow row : base.rows()) {
      if (row.trainName().isEmpty()) {
        rows.add(row);
        continue;
      }
      String train = row.trainName().get();
      Stop stop = new Stop(train, row.routeId(), row.stopSequence());
      Change change = board.changes.get(stop);
      SampleBoundary release = released.get(stop.train());
      if (release != null
          && (change == null || !change.boundary.at.isAfter(release.at))
          && !sampledSince(train, release, base.takenAt())) {
        continue;
      }
      trains.add(stop.train());
      if (change != null && change.phase == Phase.DEPARTED) {
        continue;
      }
      rows.add(projectRow(base, row, train, change));
    }
    board.changes.forEach(
        (stop, change) -> {
          // 折返站牌可能已按下一班列出这列车，不另造一行终到。
          if (change.arrival.isEmpty() || trains.contains(stop.train())) {
            return;
          }
          StationStopEvent event = change.arrival.get();
          if (sampledSince(event.trainName(), change.boundary, base.takenAt())) {
            // 新采样和新站牌都已越过到站时刻。折返、解编等情况下行已消失，不再补旧班。
            change.arrival = Optional.empty();
            return;
          }
          missing.apply(station, event).ifPresent(rows::add);
        });
    var previous = board.trains;
    board.trains = trains;
    for (String train : previous) {
      forgetUnused(station, board, train);
    }
    for (String train : trains) {
      watching.computeIfAbsent(train, ignored -> new HashSet<>()).add(station);
    }
    board.base = base;
    rows.sort(Comparator.comparing(PidsRow::expectedAt));
    board.shown = rows.equals(base.rows()) ? base : new PidsSnapshot(station, base.takenAt(), rows);
    return board.shown;
  }

  /** 站牌计算可能晚于现场事件，但所用列车采样更早；两者都追上后才交回周期刷新。 */
  private boolean sampledSince(String train, SampleBoundary boundary, Instant captured) {
    if (boundary.firstSample.isEmpty()) {
      boundary.firstSample = sampledAt.apply(train).filter(sample -> sample.isAfter(boundary.at));
    }
    return boundary.firstSample.filter(sample -> !sample.isAfter(captured)).isPresent();
  }

  private PidsRow projectRow(PidsSnapshot base, PidsRow row, String train, Change change) {
    PidsRow.Status phase = row.status();
    if (change != null && !row.passing()) {
      switch (change.phase) {
        case ARRIVED -> phase = PidsRow.Status.BOARDING;
        case APPROACH -> {
          if (phase == PidsRow.Status.EN_ROUTE
              && !sampledSince(train, change.boundary, base.takenAt())) {
            phase = PidsRow.Status.ARRIVING;
          }
        }
        case WITHDRAWN -> {
          if (phase == PidsRow.Status.ARRIVING
              && !sampledSince(train, change.boundary, base.takenAt())) {
            phase = PidsRow.Status.EN_ROUTE;
          }
        }
        default -> {}
      }
    }
    if (phase == PidsRow.Status.ARRIVING && approachBlocked(row)) {
      phase = PidsRow.Status.EN_ROUTE;
    }
    Optional<String> track = change == null ? Optional.empty() : change.platform;
    Optional<String> previous =
        track.isEmpty()
            ? row.previousPlatform()
            : platforms.previousOf(train, base.station(), track.get());
    return row.withTraffic(
        phase, track, previous, change == null ? base.takenAt() : change.boundary.at);
  }

  private void forgetUnused(PidsStationKey station, Board board, String train) {
    if (!board.trains.contains(train)
        && board.changes.keySet().stream().noneMatch(stop -> stop.train().equals(train))) {
      unwatch(train, station);
    }
  }

  private void unwatch(String train, PidsStationKey station) {
    var stations = watching.get(train);
    if (stations != null) {
      stations.remove(station);
      if (stations.isEmpty()) {
        watching.remove(train);
      }
    }
  }
}
