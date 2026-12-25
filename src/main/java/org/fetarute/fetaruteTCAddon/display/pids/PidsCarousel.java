package org.fetarute.fetaruteTCAddon.display.pids;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNotice;

/**
 * 站台屏轮播：主页（到发）与副页（宣传页、公告、空位页）轮换，通过列车临近时锁定安全提示页。
 *
 * <ul>
 *   <li>每一段依次为：主页 {@code slide-main-seconds} → 副页 {@code
 *       slide-notice-seconds}。副页隔段轮换：本屏下一班列车有空位信息时，偶数段是空位页、奇数段是宣传页或公告；没有空位信息时每段都是宣传页或公告。宣传页按 {@link
 *       Signals#courtesy()} 的顺序轮流。一段副页放什么在副页开始时定下，之后段内列车状况变了也不换（进站、通过除外）；轮到公告的段在段首就定下（要从主页借时间）。
 *       副页停留时间为 0 时不轮播（空位页、公告页也不出现）。
 *   <li>公告（{@link Signals#bulletins()}）：有重要公告时轮到宣传页的段都放公告（全部公告依次轮流），宣传页暂停；只有一般公告时公告与宣传页隔次交替。 公告页每页停
 *       {@code bulletin-seconds}，两页的连着放；这些时间从本段主页里扣，一段的总长不变，同站各屏照样同时翻页。
 *   <li>本屏的下一班正在进站或停靠时不翻到宣传页：乘客这时抬头确认终点与站台。副页时段有空位信息就放空位页，没有就留在主页。
 *   <li>轮换按时钟计算，不依赖屏幕何时开始显示：同一车站的屏幕同时翻页，不同车站按站名错开，免得全服同一秒整页重发。
 *   <li>通过列车即将通过本屏的站台时显示安全提示页，并从最后一次看到它起锁定 {@code notice-pin-seconds}， 列车状态在两次检查之间变化也不会提早翻回主页。
 *   <li>活动页（{@link Signals#campaigns()}）：活动期间排在宣传页之后一起轮流，每轮各放一次；车站统屏与线路运行状况屏没有宣传页轮播，单独插播（{@link
 *       #interlude}）。
 *   <li>主页上终点下面的英文与备注（{@link #remarks}）交替：英文停 {@code english-seconds}、备注停 {@code remark-seconds}。
 *       轮播的屏从每段主页的开头数起，翻回主页先写英文；不轮播的屏（车站统屏、副页停留为 0）按时钟交替，同样同站同步。
 *   <li>2×1 停站屏（{@link #stopList}）一页一页往下翻：停站表各页 → 后续列车 → 宣传页，换了一班车从停站表第 1 页起；下一班进站或停靠时只翻停站表。
 *       通过列车临近时同样锁定安全提示页（竖排版式）。
 * </ul>
 *
 * <p>状态都按屏幕记录：安全提示页的锁定时刻（过期即删），站台屏这一段副页放什么，停站屏正在显示哪一班车的哪一页、从何时起、下一张宣传页轮到第几张。
 */
public final class PidsCarousel {

  /** 屏幕久未刷新（没人看）时，停站屏一次最多补翻几页；再落后就从此刻起算。 */
  private static final int MAX_CATCH_UP = 32;

  /** 整屏提示不指定股道。双站台按实际站台节点计时，左右换位也不会串台。 */
  private record Pin(UUID screenId, Optional<PidsPlatformNode> platform) {}

  private final Map<Pin, Instant> pinnedUntil = new ConcurrentHashMap<>();
  private final Map<UUID, SideSlot> sideSlots = new ConcurrentHashMap<>();
  private final Map<UUID, StopListState> stopLists = new ConcurrentHashMap<>();

  /** 主页之外的一页。 */
  public sealed interface Slide {

    /**
     * 宣传页或安全提示页（停站屏也用）。
     *
     * @param notice 哪一页
     */
    record Notice(PidsNotice notice) implements Slide, StopListSlide {}

    /**
     * 活动页（停站屏也用）。
     *
     * @param id 活动标识
     */
    record Campaign(String id) implements Slide, StopListSlide {

      public Campaign {
        Objects.requireNonNull(id, "id");
      }
    }

    /** 下一班列车的车厢页：要分行时是分行页，否则是空位页。 */
    record Vacancy() implements Slide {}

    /**
     * 公告的一页（停站屏也用）。
     *
     * @param key 公告的标识（{@link BulletinInfo#key()}）
     * @param page 第几页（0 起）
     */
    record Bulletin(Object key, int page) implements Slide, StopListSlide {

      public Bulletin {
        Objects.requireNonNull(key, "key");
      }
    }
  }

  /**
   * 本屏可轮播的一条公告。
   *
   * @param key 标识：内容改过就不相等
   * @param important 重要公告
   * @param pages 在本屏布局上排成几页（至少 1）
   */
  public record BulletinInfo(Object key, boolean important, int pages) {

    public BulletinInfo {
      Objects.requireNonNull(key, "key");
      pages = Math.max(1, pages);
    }
  }

  /** 2×1 停站屏的一页：停站表、后续列车、宣传页（含安全提示页 {@link Slide.Notice}）、活动页或公告。 */
  public sealed interface StopListSlide {

    /**
     * 停站表。
     *
     * @param page 第几页（0 起）
     */
    record Stops(int page) implements StopListSlide {}

    /** 后续列车页。 */
    record Following() implements StopListSlide {}
  }

  /**
   * 本屏此刻的状况。
   *
   * @param passingSoon 本屏的站台此刻有通过列车即将通过
   * @param vacancy 本屏下一班列车有车厢页可放：要分行（分行页）或有空位信息（空位页）；停站屏不用
   * @param arriving 本屏的下一班正在进站或停靠（不翻到宣传页）
   * @param courtesy 本屏轮换的宣传页，按顺序
   * @param campaigns 此刻在活动期间的活动页，排在宣传页之后
   * @param bulletins 本屏可轮播的公告，按轮播顺序（重要的在前）
   */
  public record Signals(
      boolean passingSoon,
      boolean vacancy,
      boolean arriving,
      List<PidsNotice> courtesy,
      List<String> campaigns,
      List<BulletinInfo> bulletins) {

    public Signals {
      courtesy = List.copyOf(courtesy);
      campaigns = List.copyOf(campaigns);
      bulletins = List.copyOf(bulletins);
    }

    /** 没有活动页。 */
    public Signals(
        boolean passingSoon,
        boolean vacancy,
        boolean arriving,
        List<PidsNotice> courtesy,
        List<BulletinInfo> bulletins) {
      this(passingSoon, vacancy, arriving, courtesy, List.of(), bulletins);
    }

    /** 没有公告。 */
    public Signals(
        boolean passingSoon, boolean vacancy, boolean arriving, List<PidsNotice> courtesy) {
      this(passingSoon, vacancy, arriving, courtesy, List.of(), List.of());
    }

    /** 轮流的宣传页与活动页，宣传页在前；为空时只放公告。 */
    List<Slide> rotation() {
      return Stream.concat(
              courtesy.stream().<Slide>map(Slide.Notice::new),
              campaigns.stream().<Slide>map(Slide.Campaign::new))
          .toList();
    }

    /** 公告排成几页；不在清单里（已撤下）时为 0。 */
    int pagesOf(Object key) {
      return bulletins.stream()
          .filter(bulletin -> bulletin.key().equals(key))
          .mapToInt(BulletinInfo::pages)
          .findFirst()
          .orElse(0);
    }
  }

  /**
   * 停站屏这一班要翻的页。
   *
   * @param train 这一班的标识（换了车就不相等）；没有车时传任意固定值
   * @param stopPages 停站表的页数（至少 1）
   * @param following 有后续列车页
   */
  public record StopListPages(Object train, int stopPages, boolean following) {

    public StopListPages {
      Objects.requireNonNull(train, "train");
    }
  }

  /**
   * 此刻该显示的副页。
   *
   * @param screenId 屏幕
   * @param station 屏幕绑定的车站（决定翻页的错开量）
   * @param signals 本屏此刻的状况
   * @param now 当前时刻
   * @param render 轮播参数
   * @return 为空表示显示主页
   */
  public Optional<Slide> page(
      UUID screenId,
      PidsStationKey station,
      Signals signals,
      Instant now,
      PidsSettings.RenderSettings render) {
    if (pinned(screenId, Optional.empty(), signals.passingSoon(), now, render)) {
      return Optional.of(new Slide.Notice(PidsNotice.PASSING));
    }
    return rotation(screenId, station, signals, now, render);
  }

  /** 公共副页轮播。双站台已在各栏处理通过警示，不读取旧布局留下的整屏锁定。 */
  Optional<Slide> rotation(
      UUID screenId,
      PidsStationKey station,
      Signals signals,
      Instant now,
      PidsSettings.RenderSettings render) {
    if (render.slideNoticeSeconds() <= 0) {
      return Optional.empty();
    }
    long period = period(render);
    long position = position(station, now, render);
    long segment = Math.floorDiv(position, period);
    SideSlot slot =
        sideSlots.compute(
            screenId,
            (id, old) ->
                old != null && old.segment() == segment
                    ? old
                    : side(segment, signals, render, period));
    long main = period - slot.seconds();
    long elapsed = Math.floorMod(position, period);
    if (elapsed < main) {
      return Optional.empty();
    }
    if (signals.arriving()) {
      return signals.vacancy() ? Optional.of(new Slide.Vacancy()) : Optional.empty();
    }
    if (slot.provisional()) {
      SideSlot decided = side(segment, signals, render, period);
      slot = new SideSlot(segment, decided.slide(), slot.seconds(), decided.pages(), false);
      sideSlots.put(screenId, slot);
    }
    SideSlot shown = slot;
    return shown
        .slide()
        .map(
            slide ->
                slide instanceof Slide.Bulletin bulletin
                    ? new Slide.Bulletin(
                        bulletin.key(),
                        (int)
                            Math.min(
                                shown.pages() - 1L, (elapsed - main) / render.bulletinSeconds()))
                    : slide);
  }

  /**
   * 第 {@code segment} 段副页放什么、停多久：有空位信息时偶数段放空位页；其余段按段号轮到宣传页或公告（有空位页时只数奇数段）。 公告停“页数 × {@code
   * bulletin-seconds}”，至多占到这一段只剩 1 秒主页。
   *
   * <p>公告要从主页借时间，段首就定下；其余为暂定，只决定主页多长，到副页开始时再按当时的状况重定（段内空位信息出现等照旧生效）。
   */
  private static SideSlot side(
      long segment, Signals signals, PidsSettings.RenderSettings render, long period) {
    OptionalLong turn = sideTurn(segment, signals.vacancy());
    if (turn.isEmpty()) {
      return new SideSlot(
          segment, Optional.of(new Slide.Vacancy()), render.slideNoticeSeconds(), 1, true);
    }
    Optional<Slide> slide = courtesyOrBulletin(turn.getAsLong(), signals);
    if (slide.isPresent() && slide.get() instanceof Slide.Bulletin bulletin) {
      int pages = Math.max(1, signals.pagesOf(bulletin.key()));
      long seconds = Math.min((long) pages * render.bulletinSeconds(), period - 1);
      return new SideSlot(segment, slide, seconds, pages, false);
    }
    return new SideSlot(segment, slide, render.slideNoticeSeconds(), 1, true);
  }

  /**
   * 第 {@code turn} 次轮到宣传页或公告时放什么：有重要公告时只放公告（全部公告依次轮流），只有一般公告时公告与宣传页交替， 没有宣传页可放时只放公告；没有公告时宣传页依次轮流。
   * 活动页与宣传页一起轮流（{@link Signals#rotation()}）。
   *
   * @return 公告时为第 1 页；什么都没有时为空
   */
  private static Optional<Slide> courtesyOrBulletin(long turn, Signals signals) {
    List<BulletinInfo> bulletins = signals.bulletins();
    List<Slide> rotation = signals.rotation();
    if (!bulletins.isEmpty()) {
      boolean every = bulletins.stream().anyMatch(BulletinInfo::important) || rotation.isEmpty();
      if (bulletinTurn(turn, every)) {
        long index = every ? turn : Math.floorDiv(turn, 2);
        return Optional.of(firstPage(bulletins.get((int) Math.floorMod(index, bulletins.size()))));
      }
      return Optional.of(
          rotation.get((int) Math.floorMod(Math.floorDiv(turn, 2), rotation.size())));
    }
    if (rotation.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(rotation.get((int) Math.floorMod(turn, rotation.size())));
  }

  /** 第 {@code segment} 段的副页取第几次轮换；有空位信息时偶数段放空位页，为空。 */
  private static OptionalLong sideTurn(long segment, boolean vacancy) {
    if (!vacancy) {
      return OptionalLong.of(segment);
    }
    return segment % 2 == 0 ? OptionalLong.empty() : OptionalLong.of(segment / 2);
  }

  /**
   * 第 {@code turn} 次轮换是否放公告。
   *
   * @param every 每次都放公告：有重要公告，或没有宣传页可放；否则与宣传页隔次交替
   */
  private static boolean bulletinTurn(long turn, boolean every) {
    return every || Math.floorMod(turn, 2) == 0;
  }

  private static Slide.Bulletin firstPage(BulletinInfo bulletin) {
    return new Slide.Bulletin(bulletin.key(), 0);
  }

  /**
   * 站台屏这一段副页放什么。
   *
   * @param segment 段号
   * @param slide 这一段的副页；为空表示留在主页；公告时为第 1 页
   * @param seconds 副页停多久（本段主页为一段的秒数减去它）
   * @param pages 公告的页数；其余为 1
   * @param provisional 暂定：副页开始时再按当时的状况重定（停留时间不变）
   */
  private record SideSlot(
      long segment, Optional<Slide> slide, long seconds, int pages, boolean provisional) {}

  /**
   * 2×1 停站屏此刻显示哪一页：停站表每页、后续列车页各停 {@code stop-page-seconds}，宣传页停 {@code slide-notice-seconds}，公告每页停
   * {@code bulletin-seconds}，一页一页往下翻。宣传页与公告的轮换规则同站台屏（{@link #courtesyOrBulletin}），一轮放一张（公告的几页连着放）。
   *
   * <p>换了一班车从停站表第 1 页起，乘客先看到近处的站。同站几块屏在一次检查间隔（默认 1 秒）内看到同一班车，翻页最多差这么多。
   * 下一页是什么在翻页时按当时的状况定：有后续列车才放后续列车页，有可放的宣传页才放宣传页，列车状况中途变了不会让正在显示的一页跳走。 下一班进站或停靠时立即回到停站表第 1
   * 页、只翻停站表；通过列车临近时锁定安全提示页。宣传页按屏幕依次轮换，换车不重来。
   *
   * @param screenId 屏幕
   * @param signals 本屏此刻的状况（空位信息不用）
   * @param pages 这一班要翻的页
   * @param now 当前时刻
   * @param render 轮播参数
   */
  public StopListSlide stopList(
      UUID screenId,
      Signals signals,
      StopListPages pages,
      Instant now,
      PidsSettings.RenderSettings render) {
    if (pinned(screenId, Optional.empty(), signals.passingSoon(), now, render)) {
      return new Slide.Notice(PidsNotice.PASSING);
    }
    return stopLists
        .compute(screenId, (id, old) -> advance(old, signals, pages, now, render))
        .slide();
  }

  /** 停站屏翻到此刻：换车、进站或停站表变短时回到第 1 页，否则把到时的页依次翻过去。 */
  private static StopListState advance(
      StopListState old,
      Signals signals,
      StopListPages pages,
      Instant now,
      PidsSettings.RenderSettings render) {
    int turn = old == null ? 0 : old.turn();
    StopListState first = new StopListState(pages.train(), FIRST_PAGE, now, turn);
    if (old == null
        || !old.train().equals(pages.train())
        || (signals.arriving() && !(old.slide() instanceof StopListSlide.Stops))
        || (old.slide() instanceof StopListSlide.Stops stops
            && stops.page() >= pages.stopPages())) {
      return first;
    }
    StopListState state = old;
    for (int step = 0; step < MAX_CATCH_UP; step++) {
      Instant end = state.since().plusSeconds(seconds(state.slide(), render));
      if (now.isBefore(end)) {
        return state;
      }
      state = next(state, end, signals, pages, render);
    }
    return new StopListState(state.train(), state.slide(), now, state.turn());
  }

  /** 这一页之后的一页，从 {@code since} 起显示。 */
  private static StopListState next(
      StopListState state,
      Instant since,
      Signals signals,
      StopListPages pages,
      PidsSettings.RenderSettings render) {
    StopListSlide slide = state.slide();
    boolean extras = !signals.arriving();
    if (slide instanceof StopListSlide.Stops stops && stops.page() + 1 < pages.stopPages()) {
      return state.showing(new StopListSlide.Stops(stops.page() + 1), since);
    }
    if (slide instanceof StopListSlide.Stops && extras && pages.following()) {
      return state.showing(new StopListSlide.Following(), since);
    }
    if (slide instanceof Slide.Bulletin bulletin
        && extras
        && bulletin.page() + 1 < signals.pagesOf(bulletin.key())) {
      return state.showing(new Slide.Bulletin(bulletin.key(), bulletin.page() + 1), since);
    }
    if (!(slide instanceof Slide.Notice
            || slide instanceof Slide.Campaign
            || slide instanceof Slide.Bulletin)
        && extras
        && render.slideNoticeSeconds() > 0) {
      Optional<Slide> side = courtesyOrBulletin(state.turn(), signals);
      if (side.isPresent() && side.get() instanceof StopListSlide next) {
        return new StopListState(state.train(), next, since, state.turn() + 1);
      }
    }
    return state.showing(FIRST_PAGE, since);
  }

  /**
   * 一页停多久：宣传页与活动页停 {@code slide-notice-seconds}，公告每页停 {@code bulletin-seconds}，停站表与后续列车页停 {@code
   * stop-page-seconds}。
   */
  private static long seconds(StopListSlide slide, PidsSettings.RenderSettings render) {
    return switch (slide) {
      case Slide.Notice ignored -> render.slideNoticeSeconds();
      case Slide.Campaign ignored -> render.slideNoticeSeconds();
      case Slide.Bulletin ignored -> render.bulletinSeconds();
      default -> render.stopPageSeconds();
    };
  }

  /** 此刻是否锁定在安全提示页：通过列车即将通过本屏的站台时锁定，从最后一次看到它起保持 {@code notice-pin-seconds}。 */
  boolean pinned(
      UUID screenId,
      Optional<PidsPlatformNode> platform,
      boolean passingSoon,
      Instant now,
      PidsSettings.RenderSettings render) {
    var key = new Pin(Objects.requireNonNull(screenId, "screenId"), platform);
    if (passingSoon) {
      pinnedUntil.merge(
          key,
          now.plusSeconds(render.noticePinSeconds()),
          (old, next) -> next.isAfter(old) ? next : old);
    }
    Instant pin = pinnedUntil.get(key);
    if (pin == null) {
      return false;
    }
    if (now.isBefore(pin)) {
      return true;
    }
    pinnedUntil.remove(key, pin);
    return false;
  }

  /**
   * 此刻主页上是否轮到备注（终点下面那一格写备注，否则写英文）。
   *
   * @param station 屏幕绑定的车站（决定错开量）
   * @param now 当前时刻
   * @param render 轮播参数
   * @param rotating 这块屏轮播副页：从每段主页的开头数起，翻回主页先写英文
   * @return {@code remark-seconds} 为 0 时恒为 false
   */
  public static boolean remarks(
      PidsStationKey station, Instant now, PidsSettings.RenderSettings render, boolean rotating) {
    return render.remarkSeconds() > 0
        && textSecond(station, now, render, rotating) >= render.englishSeconds();
  }

  /** 通勤屏单行车种在非备注时段先写主语言，再写副语言。备注时段由各班的经由优先占用。 沿用现有的站内时钟，关掉备注后仍能换语言，不需要独立定时器。 */
  static boolean translatedService(
      PidsStationKey station, Instant now, PidsSettings.RenderSettings render, boolean rotating) {
    long english = render.englishSeconds();
    if (english < 2) {
      return Math.floorMod(now.getEpochSecond(), 2) == 1;
    }
    long second = textSecond(station, now, render, rotating);
    return second * 2 >= english && second < english;
  }

  /** 同站的车种和经由从同一段主页起算，换回主页时回到第一格。 */
  private static long textSecond(
      PidsStationKey station, Instant now, PidsSettings.RenderSettings render, boolean rotating) {
    long cycle = (long) render.englishSeconds() + render.remarkSeconds();
    if (rotating && render.slideNoticeSeconds() > 0) {
      return Math.floorMod(position(station, now, render), period(render)) % cycle;
    }
    return Math.floorMod(now.getEpochSecond() + offset(station, cycle), cycle);
  }

  /** 同站站台屏此刻有没有公告：公告从主页借时间，大屏插播要避开。 */
  public enum Bulletins {
    /** 没有公告。 */
    NONE,
    /** 只有一般公告：与宣传页隔次交替。 */
    GENERAL,
    /** 有重要公告：轮到副页的段都放公告。 */
    IMPORTANT
  }

  /**
   * 一项活动的时段。
   *
   * @param start 开始时刻
   * @param end 结束时刻（不含）
   */
  public record Window(Instant start, Instant end) {

    public Window {
      Objects.requireNonNull(start, "start");
      Objects.requireNonNull(end, "end");
    }
  }

  /**
   * 大屏插播活动页的依据。
   *
   * @param campaigns 此刻在活动期间的活动，按登记顺序；为空时不插播
   * @param windows 已开始的活动时段，按先后、互不重叠（含已结束的）；组合翻页停住的时间从这些时段里数
   * @param seconds 每次停留多少秒；0 表示不插播
   * @param bulletins 同站站台屏的公告；只绑运营商的屏幕没有同站的站台屏，为 {@link Bulletins#NONE}
   */
  public record HallBreak(
      List<String> campaigns, List<Window> windows, int seconds, Bulletins bulletins) {

    public HallBreak {
      campaigns = List.copyOf(campaigns);
      windows = List.copyOf(windows);
      Objects.requireNonNull(bulletins, "bulletins");
    }
  }

  /**
   * 大屏（车站统屏、线路运行状况屏）此刻的插播状况。
   *
   * @param campaign 此刻插播的活动；为空时照常显示
   * @param pageClock 组合翻页用的时钟：扣掉了插播停住的时间，插播时停住，放完从原来那一页接着翻
   */
  public record Interlude(Optional<String> campaign, Instant pageClock) {

    public Interlude {
      Objects.requireNonNull(campaign, "campaign");
      Objects.requireNonNull(pageClock, "pageClock");
    }
  }

  /**
   * 活动期间大屏每轮（宣传页种数加 1 段）插播一次活动页，几项活动同时进行时一轮放一项、依次轮流。
   *
   * <ul>
   *   <li>放在一段的开头、停留至多 {@code slide-main-seconds}：同站的站台屏这时在主页，大屏上看不到到发时站台屏上看得到。
   *   <li>同站站台屏这一段可能放公告时（公告从主页借时间，见 {@link Bulletins}）这一轮不插播。
   *   <li>组合翻页每轮在这几秒停住，不插播的轮也停，停住的总量只取决于活动时段：活动开始、结束和公告上下都不会让翻页跳页。
   * </ul>
   *
   * @param syncKey 同步键（绑了车站时为车站，只绑运营商时为运营商代码）
   * @param now 当前时刻
   * @param render 轮播参数
   * @param hall 插播依据
   */
  public static Interlude interlude(
      String syncKey, Instant now, PidsSettings.RenderSettings render, HallBreak hall) {
    if (hall.seconds() <= 0 || render.slideNoticeSeconds() <= 0) {
      return new Interlude(Optional.empty(), now);
    }
    long period = period(render);
    long shown = Math.min(hall.seconds(), render.slideMainSeconds());
    long segments = render.notices().size() + 1L;
    long round = segments * period;
    // 每轮段数是 4 的倍数时，固定在最后一段才不会每轮都撞上一般公告。公告上下不改变插播位置。
    long at = (segments % 4 == 0 ? segments - 1 : segments / 2) * period;
    long taken = 0;
    for (Window window : hall.windows()) {
      if (window.start().isBefore(now)) {
        Instant until = window.end().isBefore(now) ? window.end() : now;
        taken +=
            paused(position(syncKey, until, render), round, at, shown)
                - paused(position(syncKey, window.start(), render), round, at, shown);
      }
    }
    long position = position(syncKey, now, render);
    long elapsed = Math.floorMod(position, round) - at;
    Optional<String> campaign = Optional.empty();
    if (!hall.campaigns().isEmpty()
        && elapsed >= 0
        && elapsed < shown
        && !borrowed(Math.floorDiv(position, period), hall.bulletins())) {
      long turn = Math.floorDiv(position, round);
      if (hall.bulletins() == Bulletins.GENERAL) {
        turn = Math.floorDiv(turn, generalInterval(segments));
      }
      int index = Math.floorMod(turn, hall.campaigns().size());
      campaign = Optional.of(hall.campaigns().get(index));
    }
    return new Interlude(campaign, now.minusSeconds(taken));
  }

  /**
   * 同站有一般公告时，相邻两次可插播的轮次相隔多少轮。
   *
   * <p>无空位页的屏在偶数段放公告，有空位页的屏在段号除以 4 余 1 时放公告，因此只有余 3 的段两种屏都空闲。 每轮前进 {@code segments} 段，余数每 1、2 或 4
   * 轮重复。用这个间隔折算轮次，跳过的轮不消耗活动名额。
   */
  private static int generalInterval(long segments) {
    return switch ((int) (segments % 4)) {
      case 0 -> 1;
      case 2 -> 2;
      default -> 4;
    };
  }

  /** 时钟走到 {@code position} 时插播累计停住的秒数；只用两处之差。 */
  private static long paused(long position, long round, long at, long shown) {
    return Math.floorDiv(position, round) * shown
        + Math.clamp(Math.floorMod(position, round) - at, 0, shown);
  }

  /** 第 {@code segment} 段同站可能有站台屏放公告：有没有空位信息的两种副页排法都算。 */
  private static boolean borrowed(long segment, Bulletins bulletins) {
    if (bulletins == Bulletins.NONE) {
      return false;
    }
    boolean every = bulletins == Bulletins.IMPORTANT;
    for (boolean vacancy : new boolean[] {false, true}) {
      OptionalLong turn = sideTurn(segment, vacancy);
      if (turn.isPresent() && bulletinTurn(turn.getAsLong(), every)) {
        return true;
      }
    }
    return false;
  }

  /** 停站表第 1 页。 */
  private static final StopListSlide FIRST_PAGE = new StopListSlide.Stops(0);

  /**
   * 停站屏正在显示的一页。
   *
   * @param train 这一班的标识
   * @param slide 这一页
   * @param since 这一页开始显示的时刻
   * @param turn 下一张宣传页轮到清单里的第几张
   */
  private record StopListState(Object train, StopListSlide slide, Instant since, int turn) {

    /** 同一班车翻到另一页。 */
    StopListState showing(StopListSlide next, Instant from) {
      return new StopListState(train, next, from, turn);
    }
  }

  /** 一段（主页加副页）的秒数。 */
  private static long period(PidsSettings.RenderSettings render) {
    return (long) render.slideMainSeconds() + render.slideNoticeSeconds();
  }

  /**
   * 按车站错开后的时钟秒数：除以一段的秒数得段号、取余得段内位置。同站相同、不同车站错开；错开量在全部宣传页与空位页各轮到一次 （{@code 2 × 宣传页种数}
   * 段）的范围里取，与本屏轮换几张无关，同站各屏轮换的宣传页不同也同时翻页。
   */
  private static long position(
      PidsStationKey station, Instant now, PidsSettings.RenderSettings render) {
    return position(station.toString(), now, render);
  }

  private static long position(String syncKey, Instant now, PidsSettings.RenderSettings render) {
    return now.getEpochSecond() + offset(syncKey, period(render) * PidsNotice.courtesyCount() * 2);
  }

  /** 按车站错开的秒数：同站同时翻页，不同车站分散。 */
  static long offset(PidsStationKey station, long cycle) {
    return offset(station.toString(), cycle);
  }

  /** 按同步键错开：键相同的屏幕同一时刻翻页。 */
  static long offset(String key, long cycle) {
    return Math.floorMod(key.hashCode(), cycle);
  }
}
