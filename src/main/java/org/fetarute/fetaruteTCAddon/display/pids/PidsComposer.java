package org.fetarute.fetaruteTCAddon.display.pids;

import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletin;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletinBoard;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaign;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaigns;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsElement;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayoutRegistry;
import org.fetarute.fetaruteTCAddon.display.pids.map.PidsContent;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsBulletinTypesetter;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsCommuterPainter;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsRenderer;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreenRegistry;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsBulletinView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsCampaignView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDirectory;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDivisionView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsFollowingView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsLineStatusSource;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsLineStatusView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsLineStatusViews;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNotice;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNoticeView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsStopListView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsTestCard;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVacancyView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsViewBuilder;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVocabulary;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsYardView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsYardViews;
import org.fetarute.fetaruteTCAddon.display.pids.view.SignalboxView;
import org.fetarute.fetaruteTCAddon.display.pids.yard.PidsYardSource;
import org.fetarute.fetaruteTCAddon.display.pids.yard.PidsYardZones;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardPicture;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardScope;
import org.fetarute.fetaruteTCAddon.signaller.console.ConsoleTarget;
import org.fetarute.fetaruteTCAddon.signaller.console.SignalboxConsole;
import org.fetarute.fetaruteTCAddon.signaller.console.SignalboxState;

/**
 * 决定一块屏幕此刻显示什么。
 *
 * <ul>
 *   <li>地图物品不指向任何已知屏幕：测试卡“未注册”（屏幕表尚未成功读入时不判定，保持原画面）
 *   <li>展示框拼出的尺寸与记录不符（有展示框被挪走）：测试卡“尺寸不符”
 *   <li>测试卡模式：测试卡，列出布局、识别出的车站（或运营商）与屏幕编号
 *   <li>站场图屏（布局带站场图组件）：本站或所绑控制区的轨道、占用与列车（{@link PidsYardSource}）；要绑车站或控制区，不组合翻页、不放公告
 *   <li>信号员控制台（站场图屏再带列车表或操作按钮，即 {@code signalbox-*}）：站场图加上所绑控制区的控制台数据（{@link SignalboxConsole}）；
 *       没绑控制区或信号员模块未就绪时只画站场图，列车表的位置写说明
 *   <li>线路运行状况屏（布局带状况表组件）：屏幕所属运营商各线路的运行状况（{@link PidsLineStatusViews}），不轮播宣传页；线路多时分页； 可以不绑车站、只绑运营商
 *   <li>组合翻页（屏幕除主布局外还选了布局，见 {@link PidsScreenPages}）：按时钟轮流显示各布局，每个布局照它自己的规则显示，
 *       线路运行状况分页时每轮放一页、按轮轮换；线路运行状况屏单独用时也按这套时钟翻页。只绑运营商的屏幕只轮流显示线路运行状况
 *   <li>其余屏未绑定车站：测试卡
 *   <li>停站屏（布局带停站表组件）：本站台下一班的停站表（停站多时翻页）、后续列车页与宣传页依次轮换（{@link PidsCarousel#stopList}），
 *       不放空位页；通过列车临近时同样锁定安全提示页
 *   <li>其余：到发信息；站台屏与多站台屏按 {@link PidsCarousel} 轮播宣传页，通过列车临近时锁定安全提示页； 所有到发页的英文与备注按 {@link
 *       PidsCarousel#remarks} 轮换
 *   <li>活动页（{@link PidsCampaign}，{@link
 *       PidsCampaignSchedule}）：活动期间排在上述宣传页之后一起轮流，每轮一次；车站统屏与线路运行状况屏每轮插播一次（{@link
 *       PidsCarousel#interlude}）。关了宣传页（清单留空或副页停留为 0）时都不放
 *   <li>公告：站台屏、多站台屏与停站屏轮播本屏适用的公告（{@link PidsBulletinBoard#active}），按本屏布局排版分页； 车站统屏与线路运行状况屏不放公告
 * </ul>
 *
 * <p>不碰 Bukkit：世界时间、文案、快照都由调用方注入，单元测试可直接驱动。
 */
public final class PidsComposer {

  /** 地图边长。 */
  static final int TILE = 128;

  private final PidsScreenRegistry registry;
  private final BooleanSupplier registryLoaded;
  private final PidsLayoutRegistry layouts;
  private final Function<PidsStationKey, PidsSnapshot> snapshots;
  private final PidsViewBuilder views;
  private final PidsDirectory directory;
  private final PidsRenderer renderer;
  private final Function<String, String> texts;
  private final Function<UUID, OptionalLong> worldTime;
  private final Supplier<PidsSettings> settings;
  private final InstantSource clock;
  private final ZoneId zone;
  private final PidsVocabulary vocabulary;
  private final PidsLineStatusSource lineStatuses;
  private final PidsLineStatusViews lineStatusViews;
  private final PidsCarousel carousel = new PidsCarousel();
  private final PidsBulletinBoard bulletins;

  /** 叫车：本屏能不能叫车、哪些车是叫来的。未接入时一律不叫车。 */
  private volatile Function<PidsScreen, PidsViewBuilder.Calls> calls =
      screen -> PidsViewBuilder.Calls.NONE;

  /** 站场图的数据。未接入时站场图屏写“调度图未就绪”。 */
  private volatile PidsYardSource yards = PidsYardSource.NONE;

  /** 已登记的活动页（{@link PidsCampaigns}）。 */
  private volatile List<PidsCampaign> campaigns = PidsCampaigns.registered();

  private volatile PidsYardZones controlZones = PidsYardZones.NONE;

  /** 信号员控制台的数据。未接入时控制台写“控制台未就绪”。 */
  private volatile SignalboxConsole signalboxConsole = SignalboxConsole.NONE;

  private final PidsYardViews yardViews;

  /** 公告按布局排好的版：同一条公告、同一布局只排一次。 */
  private final Map<TypesetKey, PidsBulletinTypesetter.Result> typeset = new ConcurrentHashMap<>();

  /** 排版缓存的上限：超过时整个清空（公告改过、布局重载后旧条目不再用到）。 */
  private static final int TYPESET_CACHE_LIMIT = 512;

  /**
   * @param registry 屏幕表
   * @param registryLoaded 屏幕表是否已成功读入
   * @param layouts 布局目录
   * @param snapshots 按车站取快照
   * @param views 视图构建
   * @param directory 名称目录
   * @param renderer 渲染器
   * @param texts 按键取纯文本文案
   * @param worldTime 世界当天时刻（刻）；世界未加载为空
   * @param settings 当前配置
   * @param clock 时钟
   * @param zone 时钟时区
   * @param lineStatuses 线路运行状况
   * @param bulletins 公告表
   */
  public PidsComposer(
      PidsScreenRegistry registry,
      BooleanSupplier registryLoaded,
      PidsLayoutRegistry layouts,
      Function<PidsStationKey, PidsSnapshot> snapshots,
      PidsViewBuilder views,
      PidsDirectory directory,
      PidsRenderer renderer,
      Function<String, String> texts,
      Function<UUID, OptionalLong> worldTime,
      Supplier<PidsSettings> settings,
      InstantSource clock,
      ZoneId zone,
      PidsLineStatusSource lineStatuses,
      PidsBulletinBoard bulletins) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.registryLoaded = Objects.requireNonNull(registryLoaded, "registryLoaded");
    this.layouts = Objects.requireNonNull(layouts, "layouts");
    this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
    this.views = Objects.requireNonNull(views, "views");
    this.directory = Objects.requireNonNull(directory, "directory");
    this.renderer = Objects.requireNonNull(renderer, "renderer");
    this.texts = Objects.requireNonNull(texts, "texts");
    this.worldTime = Objects.requireNonNull(worldTime, "worldTime");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.zone = Objects.requireNonNull(zone, "zone");
    this.vocabulary = new PidsVocabulary(texts);
    this.lineStatuses = Objects.requireNonNull(lineStatuses, "lineStatuses");
    this.lineStatusViews = new PidsLineStatusViews(directory, vocabulary);
    this.yardViews = new PidsYardViews(directory, vocabulary);
    this.bulletins = Objects.requireNonNull(bulletins, "bulletins");
  }

  /**
   * 换一组活动页（测试用假活动）。
   *
   * @param campaigns 已登记的活动，按轮流顺序
   */
  void setCampaigns(List<PidsCampaign> campaigns) {
    this.campaigns = List.copyOf(campaigns);
  }

  /**
   * 接入站场图的数据。
   *
   * @param yards 数据来源；null 恢复默认（写“调度图未就绪”）
   */
  public void setYards(PidsYardSource yards) {
    this.yards = yards == null ? PidsYardSource.NONE : yards;
  }

  /**
   * 接入控制区查询（站场图屏绑控制区时用）。
   *
   * @param controlZones 查询；null 恢复默认（一律找不到）
   */
  public void setControlZones(PidsYardZones controlZones) {
    this.controlZones = controlZones == null ? PidsYardZones.NONE : controlZones;
  }

  /**
   * 接入信号员控制台的数据。
   *
   * @param console 数据来源；null 恢复默认（写“控制台未就绪”）
   */
  public void setSignalboxConsole(SignalboxConsole console) {
    this.signalboxConsole = console == null ? SignalboxConsole.NONE : console;
  }

  /** 没有公告。 */
  /**
   * 接入叫车：站台屏空行写叫车提示、叫来的车状态写“叫车”。
   *
   * @param calls 屏幕 → 叫车显示；null 恢复默认（不叫车）
   */
  public void setCalls(Function<PidsScreen, PidsViewBuilder.Calls> calls) {
    this.calls = calls == null ? screen -> PidsViewBuilder.Calls.NONE : calls;
  }

  public PidsComposer(
      PidsScreenRegistry registry,
      BooleanSupplier registryLoaded,
      PidsLayoutRegistry layouts,
      Function<PidsStationKey, PidsSnapshot> snapshots,
      PidsViewBuilder views,
      PidsDirectory directory,
      PidsRenderer renderer,
      Function<String, String> texts,
      Function<UUID, OptionalLong> worldTime,
      Supplier<PidsSettings> settings,
      InstantSource clock,
      ZoneId zone,
      PidsLineStatusSource lineStatuses) {
    this(
        registry,
        registryLoaded,
        layouts,
        snapshots,
        views,
        directory,
        renderer,
        texts,
        worldTime,
        settings,
        clock,
        zone,
        lineStatuses,
        new PidsBulletinBoard());
  }

  /** 到发页的内容标识：布局与视图都相同才算没变。 */
  record LiveKey(PidsLayout layout, PidsView view) {}

  /** 单站台工程车提示，文案与尺寸共同决定缓存帧。 */
  record MaintenanceKey(
      PidsLayout layout,
      List<Names> labels,
      String track,
      PidsView.Labels captions,
      PidsTheme theme) {
    MaintenanceKey {
      labels = List.copyOf(labels);
    }
  }

  /** 空位页的内容标识：渲染随布局（色牌样式、色带位置）而定。 */
  record VacancyKey(PidsLayout layout, PidsVacancyView view) {}

  record DivisionKey(PidsLayout layout, PidsDivisionView view) {}

  /** 2×1 停站屏的内容标识：视图含当前页号。 */
  record StopListKey(PidsLayout layout, PidsStopListView view) {}

  /** 2×1 后续列车页的内容标识。 */
  record FollowingKey(PidsLayout layout, PidsFollowingView view) {}

  /** 线路运行状况屏的内容标识：视图含当前页号。 */
  record LineStatusKey(PidsLayout layout, PidsLineStatusView view) {}

  /** 不同布局可为同一条宣传或通过提示选择不同的副页。 */
  record NoticeKey(PidsLayout layout, PidsNoticeView view, Optional<PidsView> board) {}

  /** 副页与到发数据共同决定像素，换班时即使活动内容不变也要重绘。 */
  private record PanelKey(PidsLayout layout, PidsView board, Object content) {}

  private record IslandKey(
      PidsLayout layout,
      PidsTheme theme,
      List<PidsCommuterPainter.Side> sides,
      boolean translated) {}

  private record PortraitKey(
      PidsLayout layout,
      PidsStopListView stops,
      PidsView.Row lead,
      List<PidsView.Row> following,
      int pages,
      PidsView.Labels captions,
      boolean translated) {}

  /** 活动页的内容标识。 */
  record CampaignKey(PidsLayout layout, PidsCampaignView view) {}

  /** 公告页的内容标识：视图含当前页的排版。 */
  record BulletinKey(PidsLayout layout, PidsBulletinView view) {}

  /** 站场图屏的内容标识：几何按对象身份比较，占用与列车按值比较。 */
  record YardKey(PidsLayout layout, PidsYardView view) {}

  /**
   * 信号员控制台的内容标识：站场图之外，控制台数据（选中车、按钮能不能按、进路、信号、呼叫等全部字段）按值比较，值相同就不重画。
   * 不进各屏共享的帧缓存（选中与按钮状态随点击当拍变化，不能串到别的屏、也不能滞后）；屏幕据此推出点击区。
   *
   * @param layout 布局
   * @param view 一帧
   */
  public record SignalboxKey(PidsLayout layout, SignalboxView view) {
    public SignalboxKey {
      Objects.requireNonNull(layout, "layout");
      Objects.requireNonNull(view, "view");
    }
  }

  /** 排版缓存的键：公告内容版本与布局编号、尺寸（重要与否已含在内容版本里）。布局与文案随站台屏服务一起重建，不必比较整个布局。 */
  private record TypesetKey(String revision, String layoutId, int tileRows, int tileCols) {}

  /**
   * 本屏可轮播的一条公告与它在本屏布局上的排版。
   *
   * @param bulletin 公告
   * @param layout 排版结果
   */
  private record Posting(PidsBulletin bulletin, PidsBulletinTypesetter.Result layout) {

    PidsCarousel.BulletinInfo info() {
      return new PidsCarousel.BulletinInfo(
          bulletin.revision(), bulletin.important(), layout.pages().size());
    }
  }

  /**
   * @param screenId 地图物品上记的屏幕 ID
   * @param width 展示框拼出的宽度（像素）
   * @param height 展示框拼出的高度（像素）
   * @return 屏幕表尚未读入、无法判定时为空
   */
  public Optional<PidsContent> content(Optional<UUID> screenId, int width, int height) {
    int rows = Math.max(1, height / TILE);
    int cols = Math.max(1, width / TILE);
    Optional<PidsScreen> found = screenId.flatMap(registry::find);
    if (found.isEmpty()) {
      return registryLoaded.getAsBoolean()
          ? Optional.of(card(notice("unregistered", Map.of(), rows, cols)))
          : Optional.empty();
    }
    PidsScreen screen = found.get();
    if (screen.tileRows() != rows || screen.tileCols() != cols) {
      return Optional.of(
          card(
              notice(
                  "size-mismatch",
                  Map.of(
                      "actual", rows + "×" + cols,
                      "expected", screen.tileRows() + "×" + screen.tileCols()),
                  rows,
                  cols)));
    }
    List<PidsLayout> pages = PidsScreenPages.resolve(screen, layouts);
    if (pages.isEmpty()) {
      return Optional.of(card(notice("no-layout", Map.of("size", rows + "×" + cols), rows, cols)));
    }
    if (screen.mode() == PidsScreen.Mode.TEST_CARD) {
      return Optional.of(card(testCard(screen, pages)));
    }
    // 站场图屏（含信号员控制台）不能组合翻页，只有主布局一页；要绑车站或控制区
    PidsLayout primary = pages.get(0);
    if (primary.yard().isPresent()) {
      if (screen.station().isEmpty() && screen.zone().isEmpty()) {
        return Optional.of(card(testCard(screen, pages)));
      }
      return Optional.of(primary.signalbox() ? signalbox(screen, primary) : yard(screen, primary));
    }
    // 到发页要绑车站：只绑运营商的屏幕只显示其中的线路运行状况
    List<PidsLayout> shown =
        screen.station().isPresent()
            ? pages
            : pages.stream().filter(layout -> layout.lineStatus().isPresent()).toList();
    if (shown.isEmpty() || screen.operatorCode().isEmpty()) {
      return Optional.of(card(testCard(screen, pages)));
    }
    Instant now = clock.instant();
    Instant pageClock = now;
    if (PidsScreenPages.combinable(shown.get(0))) {
      PidsCampaignSchedule schedule = schedule(now);
      if (!schedule.windows().isEmpty()) {
        PidsCarousel.Interlude interlude =
            PidsCarousel.interlude(
                syncKey(screen),
                now,
                settings.get().render(),
                new PidsCarousel.HallBreak(
                    schedule.activeIds(),
                    schedule.windows(),
                    settings.get().campaigns().hallSeconds(),
                    schedule.active().isEmpty()
                        ? PidsCarousel.Bulletins.NONE
                        : platformBulletins(screen, now)));
        Optional<PidsContent> campaign =
            interlude
                .campaign()
                .flatMap(
                    id ->
                        campaign(
                            shown.get(0),
                            theme(screen, shown.get(0)),
                            hallBandColors(screen),
                            PidsViewBuilder.clock(now, zone),
                            id,
                            schedule));
        if (campaign.isPresent()) {
          return campaign;
        }
        pageClock = interlude.pageClock();
      }
    }
    if (shown.size() == 1 && shown.get(0).lineStatus().isEmpty()) {
      PidsLayout layout = shown.get(0);
      Instant pageTime = pageClock;
      OptionalLong round =
          layout
              .pagination()
              .map(
                  page ->
                      OptionalLong.of(
                          PidsScreenPages.turn(List.of(page.seconds()), syncKey(screen), pageTime)
                              .round()))
              .orElseGet(OptionalLong::empty);
      return Optional.of(live(screen, layout, screen.station().orElseThrow(), round));
    }
    return Optional.of(paged(screen, shown, pageClock));
  }

  /** 翻页的同步键：绑了车站的屏幕按车站，只绑运营商的按运营商代码。 */
  private static String syncKey(PidsScreen screen) {
    return screen
        .station()
        .map(PidsStationKey::toString)
        .orElseGet(() -> screen.operatorCode().orElseThrow());
  }

  /** 此刻的活动页安排。 */
  private PidsCampaignSchedule schedule(Instant now) {
    return PidsCampaignSchedule.of(settings.get(), campaigns, zone, now);
  }

  /** 同站站台屏此刻的公告：本站全部线路里适用、由车站所属公司发布的；只绑运营商的屏幕没有同站的站台屏。 */
  private PidsCarousel.Bulletins platformBulletins(PidsScreen screen, Instant now) {
    Optional<PidsStationKey> station = screen.station();
    if (station.isEmpty()) {
      return PidsCarousel.Bulletins.NONE;
    }
    List<PidsBulletin> active =
        companyBulletins(
            station.get(),
            () ->
                directory.linesServing(station.get()).stream()
                    .map(chip -> chip.code().toUpperCase(Locale.ROOT))
                    .toList(),
            now);
    if (active.isEmpty()) {
      return PidsCarousel.Bulletins.NONE;
    }
    return active.stream().anyMatch(PidsBulletin::important)
        ? PidsCarousel.Bulletins.IMPORTANT
        : PidsCarousel.Bulletins.GENERAL;
  }

  /** 车站统屏、线路运行状况屏上活动页的色带：绑了车站时为这块屏显示的线路（{@link #screenLines}），只绑运营商时不画。 */
  private List<Integer> hallBandColors(PidsScreen screen) {
    return screen
        .station()
        .map(
            station -> {
              Set<String> shown = screenLines(screen, station);
              return directory.linesServing(station).stream()
                  .filter(chip -> shown.contains(chip.code().toUpperCase(Locale.ROOT)))
                  .map(PidsView.LineChip::color)
                  .distinct()
                  .toList();
            })
        .orElse(List.of());
  }

  /**
   * 活动页；活动已不在进行（刚结束或配置改了）时为空，照常显示。
   *
   * @param clock 当前时间；空串表示不写（站台屏）
   */
  private Optional<PidsContent> campaign(
      PidsLayout layout,
      PidsTheme theme,
      List<Integer> bandColors,
      String clock,
      String id,
      PidsCampaignSchedule schedule) {
    return schedule
        .find(id)
        .map(
            running -> {
              PidsCampaignView view =
                  new PidsCampaignView(
                      theme,
                      running.campaign().art(vocabulary, running.period()),
                      clock,
                      bandColors);
              return new PidsContent(
                  new CampaignKey(layout, view), () -> renderer.renderCampaign(layout, view));
            });
  }

  /**
   * 按时钟轮流显示各布局（见 {@link PidsScreenPages#turn}）；线路运行状况分几页时第几轮放第几页。
   *
   * <p>同一车站的屏幕同时翻页；只绑运营商的屏幕按运营商代码错开。到发页只在绑了车站时出现。
   *
   * @param pageClock 翻页用的时钟：没有插播时即当前时刻（{@link PidsCarousel.Interlude#pageClock}）
   */
  private PidsContent paged(PidsScreen screen, List<PidsLayout> layouts, Instant pageClock) {
    PidsSettings.PageSettings timing = settings.get().pages();
    Instant now = clock.instant();
    List<Integer> seconds =
        layouts.stream()
            .map(
                layout ->
                    layout.lineStatus().isPresent()
                        ? timing.lineStatusSeconds()
                        : timing.boardSeconds())
            .toList();
    String operator = screen.operatorCode().orElseThrow();
    PidsScreenPages.Turn turn = PidsScreenPages.turn(seconds, syncKey(screen), pageClock);
    PidsLayout shown = layouts.get(turn.page());
    Optional<PidsLayout.LineStatus> widget = shown.lineStatus();
    if (widget.isEmpty()) {
      return live(
          screen,
          shown,
          screen.station().orElseThrow(),
          shown.pagination().isPresent() ? OptionalLong.of(turn.round()) : OptionalLong.empty());
    }
    // 按运营商轮播：每家分自己的页，依次放完一家再到下一家（只有一家时就是原来的翻页）
    List<String> operators =
        PidsStatusRotation.operators(
            operator,
            screen.rotation(),
            directory::companyOfOperator,
            code -> directory.operatorName(code).isPresent());
    List<PidsLineStatusViews.Request> requests =
        operators.stream()
            .map(
                code ->
                    new PidsLineStatusViews.Request(
                        code,
                        screen.station(),
                        PidsLineStatusViews.linesFor(code, operator, screen.lines()),
                        theme(screen, shown),
                        now,
                        zone,
                        widget.get().rowsPerPage(widget.get().roomy()),
                        widget.get().rowsPerPage(widget.get().compact())))
            .toList();
    if (requests.size() == 1) {
      return lineStatus(shown, requests.get(0).withPage(turn.round()), List.of(), 0);
    }
    PidsStatusRotation.Slot slot =
        PidsStatusRotation.slot(
            requests.stream().map(lineStatusViews::pageCount).toList(), turn.round());
    return lineStatus(
        shown,
        requests.get(slot.operator()).withPage(slot.page()),
        slot.shown().stream().map(operators::get).toList(),
        slot.position());
  }

  /** 站场图：本站或所绑控制区的占用与列车，按站台屏的检查间隔刷新。绑了控制区时以控制区为准，标题写控制区名。 */
  private PidsContent yard(PidsScreen screen, PidsLayout layout) {
    PidsYardView shown = yardView(screen, layout);
    return new PidsContent(new YardKey(layout, shown), () -> renderer.renderYard(layout, shown));
  }

  /**
   * 信号员控制台：站场图加上所绑控制区的控制台数据。没绑控制区时写“未绑定控制区”，信号员模块未就绪（数据为空或取数出错）时写“控制台未就绪”，
   * 都只画站场图。去向的站码换成站名（按控制区所属运营商查）。
   */
  private PidsContent signalbox(PidsScreen screen, PidsLayout layout) {
    PidsYardView yardView = yardView(screen, layout);
    Optional<String> operator = screen.operatorCode();
    Optional<SignalboxState> state = Optional.empty();
    Optional<Names> placeholder;
    if (screen.zone().isEmpty() || operator.isEmpty()) {
      placeholder = Optional.of(vocabulary.signalboxNoZone());
    } else {
      try {
        state = signalboxConsole.state(operator.get(), drawnZone(screen).orElseThrow());
      } catch (RuntimeException ex) {
        state = Optional.empty();
      }
      if (state == null) {
        state = Optional.empty();
      }
      placeholder =
          state.isPresent() ? Optional.empty() : Optional.of(vocabulary.signalboxNotReady());
    }
    Map<String, String> destinations = new HashMap<>();
    state.ifPresent(
        found ->
            java.util.stream.Stream.concat(
                    found.rows().stream()
                        .flatMap(
                            row ->
                                java.util.stream.Stream.concat(
                                    row.destination().stream(), row.skipping().stream())),
                    found.trainOps().stream().flatMap(ops -> ops.skipStation().stream()))
                .distinct()
                .forEach(
                    code ->
                        directory
                            .stationName(
                                code.contains(":") ? code : operator.orElseThrow() + ":" + code)
                            .map(Names::primary)
                            .ifPresent(name -> destinations.put(code, name))));
    SignalboxView view =
        new SignalboxView(yardView, state, vocabulary.signalboxLabels(), destinations, placeholder);
    return new PidsContent(
        new SignalboxKey(layout, view), () -> renderer.renderSignalbox(layout, view));
  }

  /**
   * 信号员控制台上 ({@code x}, {@code y}) 处右键点到的东西（见 {@link PidsRenderer#signalboxTarget}）。
   *
   * @param key 屏幕上正显示的内容
   * @param x 整块屏幕的像素横坐标
   * @param y 整块屏幕的像素纵坐标
   */
  public ConsoleTarget signalboxTarget(SignalboxKey key, int x, int y) {
    return renderer.signalboxTarget(key.layout(), key.view(), x, y);
  }

  /** 控制台与站场图要画的区：中心工位上有人值守时画在岗那位的区（临时小区），否则画绑定的区。 */
  private Optional<String> drawnZone(PidsScreen screen) {
    if (screen.zone().isEmpty() || screen.operatorCode().isEmpty() || !screen.workstation()) {
      return screen.zone();
    }
    try {
      String drawn =
          signalboxConsole.zoneFor(screen.id(), screen.operatorCode().get(), screen.zone().get());
      return Optional.of(drawn == null ? screen.zone().get() : drawn);
    } catch (RuntimeException ex) {
      return screen.zone();
    }
  }

  /** 站场图屏的一帧：绑了控制区时以控制区为准，标题写控制区名。 */
  private PidsYardView yardView(PidsScreen screen, PidsLayout layout) {
    PidsLayout.Yard widget = layout.yard().orElseThrow();
    PidsYardView view;
    if (screen.zone().isPresent()) {
      String code = drawnZone(screen).orElseThrow();
      Optional<PidsYardZones.Zone> found =
          controlZones.find(screen.operatorCode().orElseThrow(), code);
      YardPicture picture =
          found
              .map(z -> yards.picture(z.scope(), screen.worldId(), widget))
              .orElseGet(() -> YardPicture.unavailable(YardPicture.Problem.ZONE_NOT_FOUND));
      PidsView.Names title =
          found
              .map(z -> new PidsView.Names(z.name(), z.secondaryName().orElse("")))
              .orElse(new PidsView.Names(code, ""));
      view = yardViews.build(title, theme(screen, layout), clock.instant(), zone, picture);
    } else {
      PidsStationKey station = screen.station().orElseThrow();
      YardPicture picture = yards.picture(YardScope.station(station), screen.worldId(), widget);
      view = yardViews.build(station, theme(screen, layout), clock.instant(), zone, picture);
    }
    return view;
  }

  /** 线路运行状况的一页：线路少时用大行，多了用小行并分页。 */
  private PidsContent lineStatus(
      PidsLayout layout,
      PidsLineStatusViews.Request request,
      List<String> rotation,
      int rotationIndex) {
    PidsLineStatusView view = lineStatusViews.build(request, lineStatuses, rotation, rotationIndex);
    return new PidsContent(
        new LineStatusKey(layout, view), () -> renderer.renderLineStatus(layout, view));
  }

  /** 屏幕的测试卡：布局（组合翻页时依次列出）、识别出的车站与站台、屏幕编号。 */
  public PidsTestCard testCard(PidsScreen screen, List<PidsLayout> layouts) {
    String station =
        screen
            .station()
            .map(
                key ->
                    format(
                        "pids.test-card.station",
                        Map.of(
                            "station", stationName(key),
                            "code", key.stationCode(),
                            "platforms", platforms(screen))))
            .or(
                () ->
                    screen
                        .operatorCode()
                        .map(
                            operator ->
                                format(
                                    "pids.test-card.operator",
                                    Map.of("operator", operatorName(operator), "code", operator))))
            .orElseGet(() -> text("pids.test-card.station-none"));
    return new PidsTestCard(
        new Names(text("pids.test-card.title"), text("pids.test-card.title-secondary")),
        List.of(
            format(
                "pids.test-card.layout",
                Map.of(
                    "layout",
                    layoutNames(layouts),
                    "size",
                    screen.tileRows() + "×" + screen.tileCols())),
            station,
            format("pids.test-card.screen", Map.of("id", shortId(screen.id())))),
        text("pids.test-card.hint"),
        screen.tileRows(),
        screen.tileCols());
  }

  /** 布局名称，组合翻页时按显示顺序以“ + ”相连。 */
  public static String layoutNames(List<PidsLayout> layouts) {
    return layouts.stream().map(PidsLayout::name).collect(Collectors.joining(" + "));
  }

  /** 屏幕编号的短写：UUID 前 8 位。 */
  public static String shortId(UUID id) {
    return id.toString().substring(0, 8);
  }

  /** 逐站筛选线路，保留每份快照的实际站点，直通车的线路归属不影响站台归属。 */
  private PidsSnapshot departures(PidsScreen screen, PidsStationKey station) {
    // 用原配置检查成员资格。目录失效时不能把“只选外场”投影成“本站全部”。
    if (screen.stationGroup()
        && PidsPlatformSelection.selectedAt(screen.platforms(), station).isEmpty()) {
      return new PidsSnapshot(station, Instant.MIN, List.of());
    }
    var board = snapshots.apply(station);
    if (screen.lines().isEmpty()) {
      return board;
    }
    var rows =
        board.rows().stream()
            .filter(
                row ->
                    PidsDirectory.matchesLine(
                        screen.lines(), directory.lineOperator(row), row.lineName()))
            .toList();
    return new PidsSnapshot(board.station(), board.takenAt(), rows);
  }

  private PidsContent live(
      PidsScreen configured, PidsLayout layout, PidsStationKey station, OptionalLong round) {
    var group =
        configured.stationGroup() && PidsScreenPages.stationBoard(layout)
            ? directory.stationGroup(station)
            : Optional.<PidsDirectory.StationGroup>empty();
    PidsScreen screen =
        configured.stationGroup() && group.isEmpty()
            ? configured.withStationGroup(false, configured.updatedAt())
            : configured;
    PidsSnapshot snapshot = departures(configured, station);
    var combined =
        group.map(
            info ->
                new PidsViewBuilder.GroupBoard(
                    info,
                    info.members().stream()
                        .map(
                            member ->
                                member.equals(station) ? snapshot : departures(screen, member))
                        .toList()));
    Instant now = clock.instant();
    List<String> platformLabels =
        screen.platforms().stream().sorted(PidsPlatformNode.PLATFORM_ORDER).toList();
    boolean rotating = layout.stopList().isEmpty() && PidsPlatformSelection.hasCarousel(layout);
    PidsViewBuilder.Request request =
        new PidsViewBuilder.Request(
            snapshot,
            now,
            zone,
            theme(screen, layout),
            screen.platforms(),
            platformLabels,
            layout.rowCapacity(),
            layout.hasPlatformColumn(combined.isPresent()),
            Optional.of(placement(screen)),
            !layout.has(PidsLayout.Commuter.ISLAND_ETA)
                && PidsCarousel.remarks(station, now, settings.get().render(), rotating),
            layout.island() ? PidsViewBuilder.Calls.NONE : callsOf(screen, layout));
    // 已确定股道的禁乘列车抢占单站台屏，包括自定义页面；多站台到发表保留其他班次。
    if (combined.isEmpty()
        && !layout.island()
        && (rotating
            || layout.stopList().isPresent()
            || layout.widgets().stream().anyMatch(PidsElement.class::isInstance))
        && screen.platforms().size() == 1) {
      for (PidsRow row : snapshot.rows()) {
        if (row.restricted()
            && !row.platformPending()
            && onThisPlatform(screen, row)
            && (row.status() == PidsRow.Status.ARRIVING
                || row.status() == PidsRow.Status.BOARDING)) {
          var labels = workLabels(row);
          var captions = vocabulary.labels();
          String track = row.platform();
          PidsTheme warning = layout.dotPitch() == 2 ? request.theme() : PidsTheme.DARK;
          return new PidsContent(
              new MaintenanceKey(layout, labels, track, captions, warning),
              () ->
                  layout.compact()
                      ? new PidsCommuterPainter(renderer, layout, captions).warning(track, labels)
                      : renderer.renderMaintenance(layout, labels, warning));
        }
      }
    }
    Optional<PidsLayout.StopList> stopList = layout.stopList();
    if (stopList.isPresent()) {
      return stopList(screen, layout, stopList.get(), snapshot, request, now);
    }
    boolean island = layout.island();
    PidsView view =
        views.build(
            request,
            round,
            layout.binds("train.via.primary") || layout.binds("train.via.secondary"),
            combined);
    var render = settings.get().render();
    boolean translated =
        layout.has(PidsLayout.Commuter.ISLAND)
            && PidsCarousel.translatedService(station, now, render, rotating);
    var compact = new PidsCommuterPainter(renderer, layout, view.labels(), translated);
    if (rotating) {
      var sides =
          island ? islandSides(screen, layout, request) : List.<PidsCommuterPainter.Side>of();
      boolean alert = sides.stream().anyMatch(side -> !side.warning().isEmpty());
      List<Posting> postings = postings(screen, layout, station, now);
      var signals =
          new PidsCarousel.Signals(
              !island && passingSoon(screen, snapshot),
              !island && views.hasCarPage(request),
              island
                  ? sides.stream()
                      .anyMatch(
                          side ->
                              !side.board().rows().isEmpty()
                                  && side.board().rows().get(0).arrival().mode()
                                      == PidsView.ArrivalMode.HIGHLIGHT)
                  : arrivingHere(screen, snapshot),
              courtesy(request),
              schedule(now).activeIds(),
              postings.stream().map(Posting::info).toList());
      var slide =
          island
              ? carousel.rotation(screen.id(), station, signals, now, render)
              : carousel.page(screen.id(), station, signals, now, render);
      PidsContent home =
          island
              ? new PidsContent(
                  new IslandKey(layout, request.theme(), sides, translated),
                  () -> compact.island(request.theme(), sides))
              : new PidsContent(new LiveKey(layout, view), () -> renderer.render(layout, view));
      if (island && (alert || slide.isEmpty())) {
        return home;
      }
      if (slide.isPresent() && slide.get() instanceof PidsCarousel.Slide.Notice page) {
        if (layout.compact()) {
          var which = page.notice();
          var notice =
              new PidsNoticeView(
                  view.theme(),
                  which,
                  vocabulary.noticeTitle(which),
                  vocabulary.noticeBody(which),
                  view.bandColors());
          var key = new NoticeKey(layout, notice, Optional.of(view));
          if (which.warning()) {
            return new PidsContent(
                key,
                () ->
                    compact.warning(
                        String.join("/", view.platforms()),
                        List.of(notice.title(), notice.body())));
          }
          if (!view.rows().isEmpty()) {
            return new PidsContent(
                key,
                () ->
                    compact.message(view, notice.title(), notice.body(), Optional.empty(), false));
          }
        }
        return notice(layout, view.theme(), view.bandColors(), page.notice());
      }
      if (slide.isPresent() && slide.get() instanceof PidsCarousel.Slide.Campaign page) {
        return campaign(layout, view.theme(), view.bandColors(), "", page.id(), schedule(now))
            .map(
                content -> {
                  if (layout.compact()
                      && !view.rows().isEmpty()
                      && content.key() instanceof CampaignKey key
                      && key.view().art() instanceof PidsCampaignArt.Branded art) {
                    return new PidsContent(
                        new PanelKey(layout, view, key),
                        () ->
                            compact.message(
                                view, art.title(), art.body(), Optional.of(art), false));
                  }
                  return content;
                })
            .orElse(home);
      }
      if (slide.isPresent() && slide.get() instanceof PidsCarousel.Slide.Bulletin page) {
        return bulletin(layout, view.theme(), view.bandColors(), postings, page).orElse(home);
      }
      // 车厢页时段：下一班要分行时先放分行页（乘客要按去向选车厢），否则放空位页
      Optional<Object> cars = slide.isPresent() ? views.carPage(request) : Optional.empty();
      if (layout.compact() && cars.isPresent()) {
        var lead = views.carLead(request);
        if (lead.isPresent()) {
          var key = new PanelKey(layout, view, List.of(cars.get(), lead.get()));
          if (cars.get() instanceof PidsDivisionView parts) {
            return new PidsContent(key, () -> compact.division(view, lead.get(), parts));
          }
          if (cars.get() instanceof PidsVacancyView seats) {
            return new PidsContent(key, () -> compact.seats(view, lead.get(), seats));
          }
        }
      }
      if (cars.isPresent() && cars.get() instanceof PidsDivisionView parts) {
        return new PidsContent(
            new DivisionKey(layout, parts), () -> renderer.renderDivision(layout, parts));
      }
      if (cars.isPresent() && cars.get() instanceof PidsVacancyView seats) {
        return new PidsContent(
            new VacancyKey(layout, seats), () -> renderer.renderVacancy(layout, seats));
      }
    }
    if (layout.compact() && !view.rows().isEmpty()) {
      var first = view.rows().get(0);
      boolean changed = first.platform().changed() && !first.platform().hollow();
      if (changed || views.arriving(request)) {
        var title = view.labels().caption(changed ? "change" : "incoming");
        return new PidsContent(
            new PanelKey(layout, view, title),
            () ->
                compact.message(
                    view, title, view.labels().caption("safe"), Optional.empty(), changed));
      }
    }
    return new PidsContent(new LiveKey(layout, view), () -> renderer.render(layout, view));
  }

  /** 按本侧站台独立判定禁乘与通过，临近另一侧的列车不会触发本侧警示。 */
  private List<PidsCommuterPainter.Side> islandSides(
      PidsScreen screen, PidsLayout layout, PidsViewBuilder.Request request) {
    return views
        .sides(
            request,
            track ->
                callsOf(
                    screen.withBinding(
                        screen.station(), Set.of(track), screen.lines(), screen.updatedAt()),
                    layout))
        .stream()
        .map(
            side -> {
              var platform =
                  new PidsPlatformNode(side.snapshot().station(), side.platformLabels().getFirst());
              boolean passing =
                  carousel.pinned(
                      screen.id(),
                      Optional.of(platform),
                      passingSoon(screen, side.snapshot()),
                      request.now(),
                      settings.get().render());
              var alert =
                  side.snapshot().rows().stream()
                      .filter(
                          row ->
                              row.restricted()
                                  && (row.status() == PidsRow.Status.ARRIVING
                                      || row.status() == PidsRow.Status.BOARDING))
                      .findFirst()
                      .map(this::workLabels)
                      .orElseGet(
                          () ->
                              passing
                                  ? List.of(
                                      vocabulary.noticeTitle(PidsNotice.PASSING),
                                      vocabulary.noticeBody(PidsNotice.PASSING))
                                  : List.of());
              return new PidsCommuterPainter.Side(views.build(side), alert);
            })
        .toList();
  }

  /** 双站台与单站台共用禁乘列车的作业状态判定。 */
  private List<Names> workLabels(PidsRow row) {
    String action =
        row.passing()
            ? "passing"
            : row.status() == PidsRow.Status.BOARDING ? "stopped" : "arriving";
    return List.of(
        restrictedLabel(row.purposeKey().orElseThrow(), "train"),
        restrictedLabel("maintenance", "warning"),
        restrictedLabel(row.purposeKey().orElseThrow(), action));
  }

  /** 宣传页或安全提示页，色带与主页相同。 */
  private PidsContent notice(
      PidsLayout layout, PidsTheme theme, List<Integer> bandColors, PidsNotice which) {
    PidsNoticeView notice =
        new PidsNoticeView(
            theme, which, vocabulary.noticeTitle(which), vocabulary.noticeBody(which), bandColors);
    return new PidsContent(
        new NoticeKey(layout, notice, Optional.empty()),
        () -> renderer.renderNotice(layout, notice));
  }

  /** 2×1 停站屏：下一班的停站表（停站多时翻页）、后续列车页、宣传页依次轮换；通过列车临近时锁定安全提示页。 */
  private PidsContent stopList(
      PidsScreen screen,
      PidsLayout layout,
      PidsLayout.StopList widget,
      PidsSnapshot snapshot,
      PidsViewBuilder.Request request,
      Instant now) {
    PidsStopListView full = views.stopList(request, widget.showVia());
    int pages =
        full.train().map(train -> widget.pages(train.stops().size(), full.noted())).orElse(1);
    Object train =
        full.train().<Object>map(found -> List.of(found.id(), found.stops())).orElse(List.of());
    PidsStationKey station = screen.station().orElseThrow();
    List<Posting> postings = postings(screen, layout, station, now);
    PidsCarousel.StopListSlide slide =
        carousel.stopList(
            screen.id(),
            new PidsCarousel.Signals(
                passingSoon(screen, snapshot),
                false,
                arrivingHere(screen, snapshot),
                courtesy(request),
                schedule(now).activeIds(),
                postings.stream().map(Posting::info).toList()),
            new PidsCarousel.StopListPages(
                train, pages, widget.followingRows() > 0 && views.hasFollowing(request)),
            now,
            settings.get().render());
    if (slide instanceof PidsCarousel.Slide.Bulletin page) {
      Optional<PidsContent> bulletin =
          bulletin(layout, full.theme(), full.bandColors(), postings, page);
      if (bulletin.isPresent()) {
        return bulletin.get();
      }
      slide = new PidsCarousel.StopListSlide.Stops(0);
    }
    if (slide instanceof PidsCarousel.Slide.Campaign page) {
      Optional<PidsContent> campaign =
          campaign(layout, full.theme(), full.bandColors(), "", page.id(), schedule(now));
      if (campaign.isPresent()) {
        return campaign.get();
      }
      slide = new PidsCarousel.StopListSlide.Stops(0);
    }
    if (layout.has(PidsLayout.Commuter.PORTRAIT)
        && full.train().isPresent()
        && !(slide instanceof PidsCarousel.Slide.Notice)) {
      var lead = views.stopLead(request).orElseThrow();
      var stops =
          slide instanceof PidsCarousel.StopListSlide.Stops part
              ? full.withPage(part.page())
              : full;
      var next =
          slide instanceof PidsCarousel.StopListSlide.Following
              ? views.following(request, 2).trains()
              : List.<PidsView.Row>of();
      int total = pages + (!arrivingHere(screen, snapshot) && views.hasFollowing(request) ? 1 : 0);
      var captions = vocabulary.labels();
      boolean translated =
          PidsCarousel.translatedService(station, now, settings.get().render(), false);
      return new PidsContent(
          new PortraitKey(layout, stops, lead, next, total, captions, translated),
          () ->
              new PidsCommuterPainter(renderer, layout, captions, translated)
                  .portrait(stops, lead, next, total));
    }
    return switch (slide) {
      case PidsCarousel.StopListSlide.Stops stops -> {
        PidsStopListView view = full.withPage(stops.page());
        yield new PidsContent(
            new StopListKey(layout, view), () -> renderer.renderStopList(layout, view));
      }
      case PidsCarousel.StopListSlide.Following ignored -> {
        PidsFollowingView following = views.following(request, widget.followingRows());
        yield new PidsContent(
            new FollowingKey(layout, following), () -> renderer.renderFollowing(layout, following));
      }
      case PidsCarousel.Slide.Notice page -> notice(
          layout, full.theme(), full.bandColors(), page.notice());
      case PidsCarousel.Slide.Bulletin ignored -> throw new IllegalStateException("公告页已在上面处理");
      case PidsCarousel.Slide.Campaign ignored -> throw new IllegalStateException("活动页已在上面处理");
    };
  }

  /**
   * 本屏可轮播的公告：本屏车站、线路适用且生效中的，按轮播顺序，各自按本屏布局排好版。
   *
   * <p>屏幕显示的线路：设了线路过滤取过滤清单，否则取停靠所选站台的线路（未选站台时取停靠本站的线路）；只在有公告限定了线路时才去查。
   *
   * <p>只放车站所属公司发布的公告：运营商代码按名称目录认公司，代码属于多家公司（或目录还没建好）时一律不放，免得别家公司的公告上了本站的屏。 副页停留为
   * 0（不轮播）时不放公告，也就不必排版。
   */
  private List<Posting> postings(
      PidsScreen screen, PidsLayout layout, PidsStationKey station, Instant now) {
    if (settings.get().render().slideNoticeSeconds() <= 0) {
      return List.of();
    }
    return companyBulletins(station, () -> screenLines(screen, station), now).stream()
        .map(bulletin -> new Posting(bulletin, typeset(layout, bulletin)))
        .toList();
  }

  /**
   * 车站此刻生效、适用于这些线路且由车站所属公司发布的公告；运营商代码认不出唯一的公司时为空。
   *
   * @param lines 屏幕显示的线路代码（大写），只在有公告限定了线路时才取
   */
  private List<PidsBulletin> companyBulletins(
      PidsStationKey station, Supplier<? extends Collection<String>> lines, Instant now) {
    List<PidsBulletin> active = bulletins.active(station, lines, now);
    if (active.isEmpty()) {
      return List.of();
    }
    Optional<UUID> company = directory.companyOfOperator(station.operatorCode());
    if (company.isEmpty()) {
      return List.of();
    }
    return active.stream().filter(bulletin -> bulletin.companyId().equals(company.get())).toList();
  }

  /**
   * 公告在某布局上的排版；发布时检查长度也用它，与站台屏显示同一份缓存。
   *
   * @param layout 布局
   * @param bulletin 公告
   */
  public PidsBulletinTypesetter.Result typeset(PidsLayout layout, PidsBulletin bulletin) {
    if (typeset.size() > TYPESET_CACHE_LIMIT) {
      typeset.clear();
    }
    return typeset.computeIfAbsent(
        new TypesetKey(bulletin.revision(), layout.id(), layout.tileRows(), layout.tileCols()),
        key ->
            renderer.typesetBulletin(
                layout,
                vocabulary.bulletinLabel(bulletin.important()),
                new Names(bulletin.title().primary(), bulletin.title().secondary()),
                new Names(bulletin.body().primary(), bulletin.body().secondary())));
  }

  /** 布局轮播公告：有自己轮播的站台屏、多站台屏与停站屏（{@link PidsPlatformSelection#hasCarousel}）；车站统屏与线路运行状况屏不放。 */
  public static boolean showsBulletins(PidsLayout layout) {
    return PidsPlatformSelection.hasCarousel(layout);
  }

  /** 叫车显示；只有站台屏（单站台、多站台、2×1）写叫车提示，车站统屏右键照样能叫、但不写提示。 */
  private PidsViewBuilder.Calls callsOf(PidsScreen screen, PidsLayout layout) {
    PidsViewBuilder.Calls result;
    try {
      result = calls.apply(screen);
    } catch (RuntimeException ex) {
      return PidsViewBuilder.Calls.NONE;
    }
    if (result == null) {
      return PidsViewBuilder.Calls.NONE;
    }
    return PidsPlatformSelection.hasCarousel(layout)
        ? result
        : new PidsViewBuilder.Calls(() -> false, result.calledTrains(), result.extraTrains());
  }

  /** 屏幕显示的线路代码（大写）：设了线路过滤取过滤清单，否则取停靠所选站台的线路，未选站台时取停靠本站的线路。 */
  private Set<String> screenLines(PidsScreen screen, PidsStationKey station) {
    if (!screen.lines().isEmpty()) {
      return screen.lines();
    }
    List<PidsView.LineChip> chips =
        screen.platforms().isEmpty()
            ? directory.linesServing(station)
            : screen.platforms().stream()
                .flatMap(platform -> directory.linesServingPlatform(station, platform).stream())
                .toList();
    return chips.stream()
        .map(chip -> chip.code().toUpperCase(Locale.ROOT))
        .collect(Collectors.toSet());
  }

  /**
   * 公告的一页。
   *
   * @return 公告已撤下（本屏清单里没有）时为空，调用方改回主页
   */
  private Optional<PidsContent> bulletin(
      PidsLayout layout,
      PidsTheme theme,
      List<Integer> bandColors,
      List<Posting> postings,
      PidsCarousel.Slide.Bulletin page) {
    Optional<Posting> found =
        postings.stream().filter(p -> p.bulletin().revision().equals(page.key())).findFirst();
    if (found.isEmpty()) {
      return Optional.empty();
    }
    Posting posting = found.get();
    List<PidsBulletinTypesetter.Page> pages = posting.layout().pages();
    int index = Math.min(page.page(), pages.size() - 1);
    PidsBulletin bulletin = posting.bulletin();
    PidsBulletinView view =
        new PidsBulletinView(
            theme,
            bulletin.important(),
            vocabulary.bulletinLabel(bulletin.important()),
            new Names(bulletin.title().primary(), bulletin.title().secondary()),
            pages.get(index),
            index,
            pages.size(),
            bandColors);
    return Optional.of(
        new PidsContent(
            new BulletinKey(layout, view), () -> renderer.renderBulletin(layout, view)));
  }

  /** 本屏轮换的宣传页：按配置的顺序；“确认终点”只在本屏站台有不同停站方式（多条线路、快慢车）时放。 */
  private List<PidsNotice> courtesy(PidsViewBuilder.Request request) {
    List<PidsNotice> configured = settings.get().render().notices();
    if (!configured.contains(PidsNotice.CHECK) || views.mixedServices(request)) {
      return configured;
    }
    return configured.stream().filter(notice -> notice != PidsNotice.CHECK).toList();
  }

  /** 屏幕所在世界与站在屏幕前看去的“向右”。 */
  static PidsViewBuilder.Placement placement(PidsScreen screen) {
    return new PidsViewBuilder.Placement(
        screen.worldId(), screen.facing().rightX(), screen.facing().rightZ());
  }

  /** 本屏的站台有通过列车即将通过（已按线路过滤）；原定走本站台、已改走别的股道的不算。 */
  private static boolean passingSoon(PidsScreen screen, PidsSnapshot snapshot) {
    return snapshot.rows().stream()
        .anyMatch(
            row ->
                row.passing()
                    && row.status() == PidsRow.Status.ARRIVING
                    && onThisPlatform(screen, row));
  }

  /**
   * 本屏站台停车的第一班（已按线路过滤）正在进站或停靠、乘客能上：这时不翻到宣传页。
   *
   * <p>本站终到、回库的车乘客不能上，不算；只看第一班，后面的车进站状态不影响。
   */
  private static boolean arrivingHere(PidsScreen screen, PidsSnapshot snapshot) {
    return snapshot.rows().stream()
        .filter(row -> !row.passing() && row.status() != PidsRow.Status.CANCELLED)
        .filter(row -> onThisPlatform(screen, row))
        .findFirst()
        .filter(
            row ->
                (row.status() == PidsRow.Status.ARRIVING || row.status() == PidsRow.Status.BOARDING)
                    && !row.terminating()
                    && !row.outOfService())
        .isPresent();
  }

  /** 这一行属于本屏的站台：统屏看全部；其余会停在本屏站台之一、且没有改去别的股道。 */
  private static boolean onThisPlatform(PidsScreen screen, PidsRow row) {
    return screen.platforms().isEmpty()
        || (row.mayUse(screen.platforms()) && !row.movedAwayFrom(screen.platforms()));
  }

  private PidsTheme theme(PidsScreen screen, PidsLayout layout) {
    boolean dark =
        switch (screen.appearance()) {
          case LIGHT -> false;
          case DARK -> true;
          case AUTO -> {
            OptionalLong time = worldTime.apply(screen.worldId());
            yield time.isEmpty() || settings.get().appearance().darkAt(time.getAsLong());
          }
        };
    return layouts.theme(layout, dark);
  }

  private PidsContent card(PidsTestCard card) {
    return new PidsContent(card, () -> renderer.renderTestCard(card));
  }

  private PidsTestCard notice(String kind, Map<String, String> values, int rows, int cols) {
    String prefix = "pids.test-card." + kind;
    return new PidsTestCard(
        new Names(text(prefix + ".title"), text(prefix + ".title-secondary")),
        List.of(format(prefix + ".detail", values)),
        text(prefix + ".hint"),
        rows,
        cols);
  }

  private String stationName(PidsStationKey key) {
    return directory.stationName(key.toString()).map(Names::primary).orElse(key.stationCode());
  }

  private String operatorName(String operatorCode) {
    return directory.operatorName(operatorCode).map(Names::primary).orElse(operatorCode);
  }

  private String platforms(PidsScreen screen) {
    return screen.platforms().isEmpty()
        ? text("pids.test-card.all-platforms")
        : format(
            "pids.test-card.platforms", Map.of("platforms", String.join("、", screen.platforms())));
  }

  private Names restrictedLabel(String purpose, String label) {
    String key = "pids.board." + purpose + "." + label;
    return new Names(text(key), text(key + "-secondary"));
  }

  private String text(String key) {
    return texts.apply(key);
  }

  /** 纯文本文案的 {@code <占位符>} 替换。 */
  private String format(String key, Map<String, String> values) {
    String result = text(key);
    for (Map.Entry<String, String> entry : values.entrySet()) {
      result = result.replace("<" + entry.getKey() + ">", entry.getValue());
    }
    return result;
  }
}
