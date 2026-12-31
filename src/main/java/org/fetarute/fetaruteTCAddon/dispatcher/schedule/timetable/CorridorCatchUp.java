package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 共线追车：两条交路沿同一串互斥资源走一段（区间、道岔、具体站台股道逐个相同，中途没有待避）时，后车追上前车就只能跟着它一站一站地走。
 *
 * <p>冲突模型按资源逐个判先后，看不出"不能超车"：快车在慢车停站时从同一股道"穿过去"只记几处小冲突，之后两车次序就反了， 这些小冲突又都判成可吸收。这里按整段算：后车相对前车至少要晚发
 * {@code max(前车离开第 k 个资源 − 后车进入第 k 个资源)}，晚不到这么多的差额就是后车被拖住的秒数。
 *
 * <p>共线段从两条交路的第一个共用资源起对齐，所以同一站不同股道出发、在途中汇入都算；两条交路也可以分几段共线（中间有待避或分开再汇合），各段单独算。
 */
final class CorridorCatchUp {

  /** 至少要有这么多个互斥资源逐个相同才算一段共线：只共用一两条边的，追不上什么。 */
  static final int MIN_SHARED_RESOURCES = 4;

  private final Map<UUID, TimetableConflictChecker.RouteProfile> profiles;
  private final TimetableConflictChecker.Footprints footprints;
  private final int separation;
  private final TimetableConflictChecker.GraphIndex index;
  private final TimetableBuildOptions.Following following;
  private final BlockingTimes.Trajectories trajectories;
  private final Map<UUID, List<Passage>> passages = new HashMap<>();
  private final Map<UUID, BlockingTimes> blocking = new HashMap<>();
  private final Map<RoutePair, List<Run>> runs = new HashMap<>();

  /**
   * 最小间隔按占用区间算（不按闭塞时间）。
   *
   * @param profiles 各交路的投影
   * @param index 图索引
   * @param separation 资源相邻占用的裕量（秒）：快出这么多才算"更快"
   */
  CorridorCatchUp(
      Map<UUID, TimetableConflictChecker.RouteProfile> profiles,
      TimetableConflictChecker.GraphIndex index,
      int separation) {
    this(
        profiles,
        index,
        separation,
        TimetableBuildOptions.Following.NONE,
        BlockingTimes.Trajectories.NONE);
  }

  /**
   * @param profiles 各交路的投影
   * @param index 图索引
   * @param separation 资源相邻占用的裕量（秒）：快出这么多才算"更快"
   * @param following 跟车规则：启用时最小间隔按闭塞时间算（{@link BlockingTimes}），与运行时放行同一口径
   * @param trajectories 闭塞时间用的逐点轨迹
   */
  CorridorCatchUp(
      Map<UUID, TimetableConflictChecker.RouteProfile> profiles,
      TimetableConflictChecker.GraphIndex index,
      int separation,
      TimetableBuildOptions.Following following,
      BlockingTimes.Trajectories trajectories) {
    this.profiles = profiles == null ? Map.of() : profiles;
    this.index = index == null ? TimetableConflictChecker.GraphIndex.of(null) : index;
    // 共线段按占用格对齐；闭塞时间由 following 另算，不能再用足迹里的闭塞格。
    this.footprints = new TimetableConflictChecker.Footprints(this.index.withoutBlocking());
    this.separation = Math.max(0, separation);
    this.following = following == null ? TimetableBuildOptions.Following.NONE : following;
    this.trajectories = trajectories == null ? BlockingTimes.Trajectories.NONE : trajectories;
  }

  /** 一个互斥资源上的一次占用（相对发车）。 */
  record Passage(String key, int entry, int exit, TimetableConflictChecker.Kind kind) {}

  /**
   * 一段共线：前车在前、后车在后时的最小发车间隔。
   *
   * @param behindFrom 共线段在后车资源序列里的起点下标：同一班后车被几条交路拖住时，起点相同的算同一段
   * @param aheadEntry 前车进入共线段的时刻（相对发车）
   * @param behindEntry 后车进入共线段的时刻（相对发车）
   * @param lead 后车至少晚发多少秒才追不上（不含裕量）
   * @param aheadSeconds 前车走完共线段的时长
   * @param behindSeconds 后车走完共线段的时长
   */
  record Run(
      int behindFrom,
      int aheadEntry,
      int behindEntry,
      int lead,
      int aheadSeconds,
      int behindSeconds) {}

  private record RoutePair(UUID ahead, UUID behind) {}

  /** 同一连续共线段上两车进入共同轨道边的偏移差范围，严格跨过发车差才有先后颠倒。 */
  private record EntryRange(int min, int max) {}

  private final Map<RoutePair, List<EntryRange>> orderRanges = new HashMap<>();

  /** 仅终检查换序。短到两条边夹一站也可证明换序，不沿用快车统计的四资源门槛。 */
  boolean reversesOrder(UUID first, UUID second, int departureGap) {
    for (EntryRange range :
        orderRanges.computeIfAbsent(new RoutePair(first, second), this::entryRanges)) {
      if (range.min() < departureGap && departureGap < range.max()) {
        return true;
      }
    }
    return false;
  }

  /** 只比较车头进入轨道边的时间，站台停留、车尾保护和同秒进边不能单独证明换序。 */
  private List<EntryRange> entryRanges(RoutePair pair) {
    List<Passage> a = passages(pair.ahead());
    List<Passage> b = passages(pair.behind());
    List<EntryRange> ranges = new ArrayList<>();
    for (Shared shared : sharedRuns(a, b, 2)) {
      int min = Integer.MAX_VALUE;
      int max = Integer.MIN_VALUE;
      for (int k = 0; k < shared.length(); k++) {
        Passage edge = a.get(shared.aheadFrom() + k);
        if (edge.kind() == TimetableConflictChecker.Kind.TRACK) {
          int gap = edge.entry() - b.get(shared.behindFrom() + k).entry();
          min = Math.min(min, gap);
          max = Math.max(max, gap);
        }
      }
      if (min < max) {
        ranges.add(new EntryRange(min, max));
      }
    }
    return List.copyOf(ranges);
  }

  /**
   * {@code behind} 跟在 {@code ahead} 后面时的各段共线。
   *
   * <p>启用跟车规则时最小间隔换成闭塞时间（{@link BlockingTimes#lead}）：前车放出、后车要用都按运行时的规则算，比占用区间多出授权窗口与尾部保护。
   */
  List<Run> runs(UUID ahead, UUID behind) {
    return runs.computeIfAbsent(new RoutePair(ahead, behind), pair -> runsBetween(ahead, behind));
  }

  private List<Run> runsBetween(UUID ahead, UUID behind) {
    List<Passage> first = passages(ahead);
    List<Passage> second = passages(behind);
    List<Shared> shared = sharedRuns(first, second, MIN_SHARED_RESOURCES);
    List<Run> byOccupation = runsOf(first, second, shared);
    if (!following.enabled()) {
      return byOccupation;
    }
    List<Run> out = new ArrayList<>(byOccupation.size());
    for (int r = 0; r < byOccupation.size(); r++) {
      Run run = byOccupation.get(r);
      int lead =
          BlockingTimes.lead(blocking(ahead), blocking(behind), keysOf(first, shared.get(r)))
              .orElse(run.lead());
      out.add(
          new Run(
              run.behindFrom(),
              run.aheadEntry(),
              run.behindEntry(),
              lead,
              run.aheadSeconds(),
              run.behindSeconds()));
    }
    return List.copyOf(out);
  }

  /** 一段共线上的资源键，按前车序列的次序。 */
  private static List<String> keysOf(List<Passage> ahead, Shared shared) {
    List<String> keys = new ArrayList<>(shared.length());
    for (int k = 0; k < shared.length(); k++) {
      keys.add(ahead.get(shared.aheadFrom() + k).key());
    }
    return keys;
  }

  private BlockingTimes blocking(UUID routeId) {
    return blocking.computeIfAbsent(
        routeId,
        id ->
            BlockingTimes.of(
                Optional.ofNullable(profiles.get(id))
                    .orElseThrow(() -> new IllegalStateException("没有交路投影: " + id)),
                index,
                following,
                trajectories));
  }

  /** 在某段共线上比另一条交路明显更快（快出一个裕量以上）、因而可能被它拖住的交路。 */
  Set<UUID> fasterRoutes(Collection<UUID> routes) {
    Set<UUID> out = new HashSet<>();
    for (UUID ahead : routes) {
      for (UUID behind : routes) {
        if (!ahead.equals(behind) && runs(ahead, behind).stream().anyMatch(this::faster)) {
          out.add(behind);
        }
      }
    }
    return Set.copyOf(out);
  }

  /**
   * 一班快车在一段共线上被拖住。
   *
   * @param code 快车这一班的 code
   * @param routeId 快车交路
   * @param startSeconds 快车发车（与输入同一时间轴）
   * @param corridorEntry 快车进入这段共线的时刻（相对它自己的发车）
   * @param seconds 被拖住、超过一个裕量的秒数
   * @param blockingRouteId 拖住它的慢车交路（同一段被几班拖住时取最狠的那班）
   */
  record Caught(
      String code,
      UUID routeId,
      int startSeconds,
      int corridorEntry,
      int seconds,
      UUID blockingRouteId) {}

  /**
   * 快车被拖住的各段：每班、每段共线，被先进入这段的慢车拖住、超过一个裕量的部分，同一段取最狠的那班。
   *
   * <p>只看两车在这段上快慢有别（后车快出一个裕量以上）的；同时进入这段的按快车在后算。同一 code 的是同一辆车（班次与它紧接的回库走行），互相不算。
   * 前车只可能在后车之前一个全程时分以内发车，按发车排序后只看这个窗口，几千班的整张表也不用两两比较。
   */
  List<Caught> caught(List<TimetableConflictChecker.Movement> movements) {
    return caught(movements, 0);
  }

  /** 假设前车进入共线段后损失给定秒数，保留实际进段先后与既有越行分段。每班快车在每个共线段只计最坏的一个前车。 扩展发车窗口以覆盖原本刚好避开的慢车，零扰动即常规实测。 */
  List<Caught> caught(List<TimetableConflictChecker.Movement> movements, int delaySeconds) {
    return caught(movements, delaySeconds, Set.of());
  }

  /** 只限制后车的候选范围，前车保留所有出入库走行。空集合表示测量全部后车。 */
  List<Caught> caught(
      List<TimetableConflictChecker.Movement> movements,
      int delaySeconds,
      Set<UUID> followingRoutes) {
    List<TimetableConflictChecker.Movement> sorted = new ArrayList<>(movements);
    sorted.sort(Comparator.comparingInt(TimetableConflictChecker.Movement::startSeconds));
    int window = 0;
    for (TimetableConflictChecker.Movement movement : sorted) {
      for (Passage passage : passages(movement.routeId())) {
        window = Math.max(window, passage.exit());
      }
    }
    window += delaySeconds;
    List<Caught> out = new ArrayList<>();
    int from = 0;
    for (int b = 0; b < sorted.size(); b++) {
      TimetableConflictChecker.Movement behind = sorted.get(b);
      if (!followingRoutes.isEmpty() && !followingRoutes.contains(behind.routeId())) {
        continue;
      }
      while (sorted.get(from).startSeconds() < behind.startSeconds() - window) {
        from++;
      }
      Map<Integer, Caught> worst = new TreeMap<>();
      for (int a = from;
          a < sorted.size() && sorted.get(a).startSeconds() <= behind.startSeconds() + window;
          a++) {
        TimetableConflictChecker.Movement ahead = sorted.get(a);
        if (ahead.code().equals(behind.code())) {
          continue;
        }
        for (Run run : runs(ahead.routeId(), behind.routeId())) {
          // 同一时刻进入算前车在前：让车修复会把其中一辆推到另一辆后面，谁先谁后说不准，按快车被拖住算。
          if (!faster(run)
              || ahead.startSeconds() + run.aheadEntry()
                  > behind.startSeconds() + run.behindEntry()) {
            continue;
          }
          int seconds = ahead.startSeconds() + run.lead() + delaySeconds - behind.startSeconds();
          Caught known = worst.get(run.behindFrom());
          if (seconds > 0 && (known == null || seconds > known.seconds())) {
            worst.put(
                run.behindFrom(),
                new Caught(
                    behind.code(),
                    behind.routeId(),
                    behind.startSeconds(),
                    run.behindEntry(),
                    seconds,
                    ahead.routeId()));
          }
        }
      }
      out.addAll(worst.values());
    }
    return List.copyOf(out);
  }

  private boolean faster(Run run) {
    return faster(run.aheadSeconds(), run.behindSeconds(), separation);
  }

  /** 后车在同一段走行上能追近一个完整裕量才算快车，供离线和待命队列共用。 */
  static boolean faster(int aheadSeconds, int behindSeconds, int separation) {
    return behindSeconds < aheadSeconds - separation;
  }

  /** 运行时只用已发布的具体股道时分判断两列已就绪车的尝试次序。连续两个同向同股道站点 才比较，中间遇到分线、待避、动态占位立即停止。不能据此共享资源或更改进路。 */
  static boolean catchesOnDeparture(
      List<TimetableStop> ahead,
      List<TimetableStop> behind,
      int margin,
      Map<Integer, String> aheadPlatforms,
      Map<Integer, String> behindPlatforms) {
    int a = 1, b = 1;
    int matches = 0;
    String previous = "";
    while (a < ahead.size() && b < behind.size()) {
      TimetableStop first = ahead.get(a), second = behind.get(b);
      if (first.nodeId().orElse("").regionMatches(true, 0, "DYNAMIC:", 0, 8)
          || second.nodeId().orElse("").regionMatches(true, 0, "DYNAMIC:", 0, 8)) {
        return false;
      }
      if (first.stationCode().isEmpty()) {
        a++;
        continue;
      }
      if (second.stationCode().isEmpty()) {
        b++;
        continue;
      }
      String node = aheadPlatforms.getOrDefault(first.stopSequence(), first.nodeId().orElse(""));
      String other =
          behindPlatforms.getOrDefault(second.stopSequence(), second.nodeId().orElse(""));
      String group = TimetableConflictChecker.groupOf(node);
      if (!node.equals(other)
          || !first.stationCode().equals(second.stationCode())
          || !group.contains(":S:")
          || node.lastIndexOf(':') != group.length()
          || group.equalsIgnoreCase(previous)) {
        return false;
      }
      if (++matches >= 2
          && faster(first.arrivalOffsetSeconds(), second.arrivalOffsetSeconds(), margin)) {
        return true;
      }
      previous = group;
      a++;
      b++;
    }
    return false;
  }

  private List<Passage> passages(UUID routeId) {
    return passages.computeIfAbsent(
        routeId,
        id ->
            Optional.ofNullable(profiles.get(id))
                .map(profile -> passagesOf(footprints.of(id, profile)))
                .orElse(List.of()));
  }

  /** 一条交路沿途占用的互斥资源，按进入先后排列：区间、道岔、具体站台股道（站台组那一层有容量，不算）。 */
  static List<Passage> passagesOf(TimetableConflictChecker.Footprint footprint) {
    List<Passage> out = new ArrayList<>();
    for (TimetableConflictChecker.Slot slot : footprint.slots()) {
      boolean exclusive =
          switch (slot.kind()) {
            case TRACK, JUNCTION -> slot.capacity() == 1;
            case PLATFORM -> slot.capacity() <= 1 && slot.key().startsWith("platform:");
            case SINGLE_LINE -> false;
          };
      if (exclusive) {
        out.add(new Passage(slot.key(), slot.from(), slot.to(), slot.kind()));
      }
    }
    // 停站的站台占用在足迹里排在最后；按进入时刻重排。同一时刻先节点（道岔、站台）后区间：节点就是前一条区间的终点。
    out.sort(
        Comparator.comparingInt(Passage::entry)
            .thenComparingInt(p -> p.kind() == TimetableConflictChecker.Kind.TRACK ? 1 : 0)
            .thenComparingInt(Passage::exit));
    return List.copyOf(out);
  }

  /**
   * 一段共线在两条交路资源序列里的位置。
   *
   * @param aheadFrom 前车序列里的起点下标
   * @param behindFrom 后车序列里的起点下标
   * @param length 逐个相同的资源数
   */
  private record Shared(int aheadFrom, int behindFrom, int length) {}

  /**
   * 两串资源的各段共线：从前车的资源序列里依次找后车也经过（且在上一段之后）的资源，从那里起逐个相同的一串就是一段， 至少 {@code minimum}
   * 个才算。按占用区间与按闭塞时间量被卡用的是这同一个匹配。
   */
  private static List<Shared> sharedRuns(List<Passage> ahead, List<Passage> behind, int minimum) {
    Map<String, Integer> behindAt = new HashMap<>();
    for (int j = behind.size() - 1; j >= 0; j--) {
      behindAt.put(behind.get(j).key(), j);
    }
    List<Shared> out = new ArrayList<>();
    int i = 0;
    int floor = 0;
    while (i < ahead.size()) {
      Integer j = behindAt.get(ahead.get(i).key());
      if (j == null || j < floor) {
        i++;
        continue;
      }
      int n = 0;
      while (i + n < ahead.size()
          && j + n < behind.size()
          && ahead.get(i + n).key().equals(behind.get(j + n).key())) {
        n++;
      }
      if (n >= minimum) {
        out.add(new Shared(i, j, n));
      }
      i += Math.max(1, n);
      floor = j + Math.max(1, n);
    }
    return List.copyOf(out);
  }

  /**
   * 两串资源的各段共线（{@link #sharedRuns}），各算最小发车间隔。
   *
   * <p>进入/离开时刻都相对各自发车，所以最小间隔 {@code max(前车离开 − 后车进入)} 不管共线段从哪里开始都成立。
   */
  static List<Run> runsOf(List<Passage> ahead, List<Passage> behind) {
    return runsOf(ahead, behind, sharedRuns(ahead, behind, MIN_SHARED_RESOURCES));
  }

  /** 复用已经对齐的资源段，避免启用闭塞时间时重复建索引。 */
  private static List<Run> runsOf(
      List<Passage> ahead, List<Passage> behind, List<Shared> segments) {
    List<Run> out = new ArrayList<>();
    for (Shared shared : segments) {
      int i = shared.aheadFrom();
      int j = shared.behindFrom();
      int n = shared.length();
      int lead = Integer.MIN_VALUE;
      for (int k = 0; k < n; k++) {
        lead = Math.max(lead, ahead.get(i + k).exit() - behind.get(j + k).entry());
      }
      out.add(
          new Run(
              j,
              ahead.get(i).entry(),
              behind.get(j).entry(),
              lead,
              ahead.get(i + n - 1).exit() - ahead.get(i).entry(),
              behind.get(j + n - 1).exit() - behind.get(j).entry()));
    }
    return List.copyOf(out);
  }
}
