package org.fetarute.fetaruteTCAddon.display.pids.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.api.route.RouteApi;
import org.fetarute.fetaruteTCAddon.display.pids.PidsRow;
import org.fetarute.fetaruteTCAddon.display.pids.PidsSnapshot;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDirectory.RouteStop;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Remark;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.RemarkPart;
import org.junit.jupiter.api.Test;

/** 备注：末班车、分行、联挂、直通、经由（配置优先，没配置按换乘线路数、站台数、直通站推断）。 */
class PidsRemarksTest {

  private static final Instant NOW = Instant.parse("2026-10-01T13:40:00Z");
  private static final String ROUTE = "SURC:MT:R1";
  private static final int WS = 0x70DEEE;

  /** PPK →SPB → HHU（换 WS）→ XYZ 通过 → KPO → NTA 终到 → 回库。 */
  private static final List<RouteStop> STOPS =
      List.of(
          stop("SURC:PPK", true, null),
          stop("SURC:SPB", true, null),
          stop("SURC:HHU", true, new RouteApi.LineRef("SURC", "WS")),
          stop("SURC:XYZ", false, null),
          stop("SURC:KPO", true, null),
          stop("SURC:NTA", true, null),
          new RouteStop(Optional.empty(), false, Optional.empty()));

  private final Net net = new Net();
  private final PidsRemarks remarks = new PidsRemarks(net, new PidsVocabulary(key -> key));

  @Test
  void inferredViaIsTheStationWithTheMostLines() {
    Remark remark = remarks.of(row(0, false), PidsTheme.DARK).orElseThrow();

    assertEquals(
        List.of(
            new RemarkPart("pids.board.remark.through", WS, List.of("浦蓝线"), Optional.of("WS")),
            new RemarkPart(
                "pids.board.remark.via",
                PidsTheme.DARK.amber(),
                List.of("新笛矢·壑湖"),
                Optional.empty())),
        remark.parts(),
        "直通写换入线路名（短写法为线路代码）；经由推换乘线路最多的新笛矢·壑湖，站名里的间隔号收紧");
  }

  @Test
  void lastTrainComesFirstInRed() {
    Remark remark = remarks.of(row(0, true), PidsTheme.LIGHT).orElseThrow();

    assertEquals(
        new RemarkPart(
            "pids.board.remark.last-train", PidsTheme.LIGHT.red(), List.of(), Optional.empty()),
        remark.parts().get(0));
    assertEquals(3, remark.parts().size());
  }

  @Test
  void configuredViaIsUsedInConfiguredOrderAndPassedStationsAreDropped() {
    net.via.put(ROUTE, List.of("kpo", "SPB", "PPK"));

    assertEquals(
        Optional.of("pids.board.remark.via KPO 站"),
        remarks.of(row(0, false), PidsTheme.DARK).orElseThrow().firstVia());
    assertEquals(
        List.of("KPO 站", "主城湾"), via(remarks.of(row(0, false), PidsTheme.DARK)), "按配置顺序；本站不算经由");
    assertEquals(List.of("KPO 站"), via(remarks.of(row(2, false), PidsTheme.DARK)), "已经过的站不写");
  }

  @Test
  void configuredViaThatIsAllBehindTheTrainIsNotReplacedByAGuess() {
    net.via.put(ROUTE, List.of("SPB"));

    assertEquals(List.of(), via(remarks.of(row(4, false), PidsTheme.DARK)));
  }

  @Test
  void atTheChangeStationThereIsNoThroughButTheNextBigStationIsTheVia() {
    Remark remark = remarks.of(row(2, false), PidsTheme.DARK).orElseThrow();

    assertEquals(1, remark.parts().size(), "本站就是换线站：列车已按新线路发车，不写直通");
    assertEquals(List.of("KPO 站"), remark.parts().get(0).items());
  }

  @Test
  void smallStationsWithOneLineAreNotGuessedAsVia() {
    net.lines.put("SURC:KPO", 1);
    net.platforms.put("SURC:KPO", 2);

    assertEquals(Optional.empty(), remarks.of(row(2, false), PidsTheme.DARK));
  }

  @Test
  void manyPlatformsAloneMakeABigStation() {
    net.lines.put("SURC:KPO", 1);
    net.platforms.put("SURC:KPO", PidsRemarks.BIG_STATION_PLATFORMS);

    assertEquals(List.of("KPO 站"), via(remarks.of(row(2, false), PidsTheme.DARK)));
  }

  @Test
  void rowsThatPassersCannotBoardHaveNoRemark() {
    PidsRow base = row(0, true);
    for (PidsRow row :
        List.of(
            copy(base, PidsRow.Status.CANCELLED, false, false, false),
            copy(base, base.status(), true, false, false),
            copy(base, base.status(), false, true, false),
            copy(base, base.status(), false, false, true))) {
      assertEquals(Optional.empty(), remarks.of(row, PidsTheme.DARK), row.toString());
    }
  }

  @Test
  void unknownStopSequenceOnlyKeepsTheLastTrain() {
    Remark remark = remarks.of(row(-1, true), PidsTheme.DARK).orElseThrow();

    assertEquals(1, remark.parts().size());
    assertEquals("pids.board.remark.last-train", remark.parts().get(0).tag());
  }

  @Test
  void theViewOnlyCarriesRemarksWhileTheyAreShown() {
    PidsViewBuilder builder = new PidsViewBuilder(net, new PidsVocabulary(key -> key));
    PidsSnapshot snapshot =
        new PidsSnapshot(new PidsStationKey("SURC", "PPK"), NOW, List.of(row(0, true)));

    PidsView english = builder.build(request(snapshot, false));
    PidsView remark = builder.build(request(snapshot, true));

    assertTrue(english.rows().get(0).destination().remark().isEmpty());
    assertEquals(3, remark.rows().get(0).destination().remark().orElseThrow().parts().size());
    assertEquals(
        english.rows().get(0).destination().names(), remark.rows().get(0).destination().names());
  }

  private static PidsViewBuilder.Request request(PidsSnapshot snapshot, boolean remarks) {
    return new PidsViewBuilder.Request(
        snapshot,
        NOW,
        ZoneId.of("Asia/Shanghai"),
        PidsTheme.DARK,
        Set.of(),
        List.of(),
        6,
        true,
        Optional.empty(),
        remarks);
  }

  private static List<String> via(Optional<Remark> remark) {
    return remark.stream()
        .flatMap(found -> found.parts().stream())
        .filter(part -> part.tag().equals("pids.board.remark.via"))
        .flatMap(part -> part.items().stream())
        .toList();
  }

  /** 分行的文案用真实模板，其余照旧回显键名。 */
  private static final Map<String, String> DIVISION_TEXT =
      Map.of(
          "pids.board.remark.division", "分行",
          "pids.board.remark.division-here", "本站分行",
          "pids.board.division.front", "前",
          "pids.board.division.rear", "后",
          "pids.board.division.remark", "<end> <cars> 节往<destination>",
          "pids.board.division.ends", "<end> <cars> 节至<station>止",
          "pids.board.division.ends-here", "<end> <cars> 节本站止");

  private final PidsRemarks divisionRemarks =
      new PidsRemarks(net, new PidsVocabulary(key -> DIVISION_TEXT.getOrDefault(key, key)));

  @Test
  void divisionComesAfterTheLastTrainAndBeforeThrough() {
    PidsRow row =
        withDivision(
            row(0, true), division(2, part(4, false, "SURC:NTA"), part(4, true, "SURC:KPO")));

    List<RemarkPart> parts = divisionRemarks.of(row, PidsTheme.DARK).orElseThrow().parts();

    assertEquals("pids.board.remark.last-train", parts.get(0).tag());
    assertEquals(
        new RemarkPart("分行", PidsTheme.DARK.info(), List.of("后 4 节往KPO 站"), Optional.empty()),
        parts.get(1),
        "只写解下另走的那一段，留下那一段的终点就是这一行的终点");
    assertEquals("pids.board.remark.through", parts.get(2).tag());
  }

  @Test
  void divisionHereChangesTheTagAndCarsThatStopRunningSaySo() {
    PidsRow here =
        withDivision(row(2, false), division(2, part(2, true, null), part(6, false, "SURC:NTA")));
    PidsRow ahead =
        withDivision(row(0, false), division(2, part(6, false, "SURC:NTA"), part(2, true, null)));

    assertEquals(
        new RemarkPart("本站分行", PidsTheme.DARK.info(), List.of("前 2 节本站止"), Optional.empty()),
        divisionRemarks.of(here, PidsTheme.DARK).orElseThrow().parts().get(0));
    assertEquals(
        new RemarkPart("分行", PidsTheme.DARK.info(), List.of("后 2 节至新笛矢·壑湖止"), Optional.empty()),
        divisionRemarks.of(ahead, PidsTheme.DARK).orElseThrow().parts().get(0));
  }

  /** 在运营终点分行、解下的一段接着载客：这一行的主目的地已是解下那一段的去向，备注说留下、本站止的一段。 */
  @Test
  void whenTheRowAlreadyHeadsWhereTheDetachedCarsGoTheRemarkNamesTheOtherCars() {
    PidsRow here =
        withDivision(row(2, false), division(2, part(1, true, "SURC:NTA"), part(1, false, null)));

    assertEquals(
        new RemarkPart("本站分行", PidsTheme.DARK.info(), List.of("后 1 节本站止"), Optional.empty()),
        divisionRemarks.of(here, PidsTheme.DARK).orElseThrow().parts().get(0));
  }

  /** 前方站分行、主目的地已写成解下那一段的远端：备注说留下、到分行站止的那一段。 */
  @Test
  void upstreamTheRemarkNamesWhereTheOtherCarsEnd() {
    PidsRow ahead =
        withDivision(row(0, false), division(2, part(1, true, "SURC:NTA"), part(1, false, null)));

    assertEquals(
        new RemarkPart("分行", PidsTheme.DARK.info(), List.of("后 1 节至新笛矢·壑湖止"), Optional.empty()),
        divisionRemarks.of(ahead, PidsTheme.DARK).orElseThrow().parts().get(0));
  }

  @Test
  void aDivisionBehindThisStationIsNotMentioned() {
    PidsRow row =
        withDivision(row(2, false), division(1, part(4, false, "SURC:NTA"), part(4, true, null)));

    assertTrue(
        divisionRemarks.of(row, PidsTheme.DARK).orElseThrow().parts().stream()
            .noneMatch(part -> part.tag().equals("分行") || part.tag().equals("本站分行")));
  }

  /** 回程支线的车：联挂站之前写“联挂”与联挂站（主目的地已是联挂后主干的终点）；到了联挂站它在那里终到，不再写。 */
  @Test
  void joiningNamesTheJoinStationUntilItIsReached() {
    PidsRow.Joining joining = new PidsRow.Joining(2, "SURC:HHU");

    assertEquals(
        new RemarkPart(
            "pids.board.remark.join", PidsTheme.DARK.info(), List.of("新笛矢·壑湖"), Optional.empty()),
        remarks
            .of(withJoining(row(0, false), joining), PidsTheme.DARK)
            .orElseThrow()
            .parts()
            .get(0));
    assertTrue(
        remarks.of(withJoining(row(2, false), joining), PidsTheme.DARK).stream()
            .flatMap(remark -> remark.parts().stream())
            .noneMatch(part -> part.tag().equals("pids.board.remark.join")));
  }

  private static PidsRow withJoining(PidsRow row, PidsRow.Joining joining) {
    return new PidsRow(
        row.status(),
        row.lineName(),
        row.routeId(),
        row.destination(),
        row.destinationId(),
        row.platform(),
        row.expectedAt(),
        row.delaySeconds(),
        row.stopSequence(),
        row.passing(),
        row.terminating(),
        row.outOfService(),
        row.trainName(),
        row.platformPending(),
        row.platformCandidates(),
        row.cars(),
        row.previousPlatform(),
        row.lastTrain(),
        Optional.empty(),
        Optional.of(joining));
  }

  private static PidsRow.Division.Part part(int cars, boolean detached, String destination) {
    return new PidsRow.Division.Part(cars, detached, Optional.ofNullable(destination));
  }

  private static PidsRow.Division division(int stopSequence, PidsRow.Division.Part... parts) {
    return new PidsRow.Division(stopSequence, "SURC:HHU", List.of(parts));
  }

  private static PidsRow withDivision(PidsRow row, PidsRow.Division division) {
    return new PidsRow(
        row.status(),
        row.lineName(),
        row.routeId(),
        row.destination(),
        row.destinationId(),
        row.platform(),
        row.expectedAt(),
        row.delaySeconds(),
        row.stopSequence(),
        row.passing(),
        row.terminating(),
        row.outOfService(),
        row.trainName(),
        row.platformPending(),
        row.platformCandidates(),
        row.cars(),
        row.previousPlatform(),
        row.lastTrain(),
        Optional.of(division));
  }

  private static RouteStop stop(String station, boolean stops, RouteApi.LineRef change) {
    return new RouteStop(Optional.of(station), stops, Optional.ofNullable(change));
  }

  private static PidsRow row(int stopSequence, boolean lastTrain) {
    return new PidsRow(
        PidsRow.Status.EN_ROUTE,
        "MT",
        ROUTE,
        "NTA",
        Optional.of("SURC:NTA"),
        "2",
        NOW.plusSeconds(120),
        OptionalLong.empty(),
        stopSequence,
        false,
        false,
        false,
        Optional.of("train"),
        false,
        List.of(),
        List.of(),
        Optional.empty(),
        lastTrain);
  }

  private static PidsRow copy(
      PidsRow row,
      PidsRow.Status status,
      boolean passing,
      boolean terminating,
      boolean outOfService) {
    return new PidsRow(
        status,
        row.lineName(),
        row.routeId(),
        row.destination(),
        row.destinationId(),
        row.platform(),
        row.expectedAt(),
        row.delaySeconds(),
        row.stopSequence(),
        passing,
        terminating,
        outOfService,
        row.trainName(),
        row.platformPending(),
        row.platformCandidates(),
        row.cars(),
        row.previousPlatform(),
        row.lastTrain());
  }

  /** PPK、SPB 只停 MT；HHU 三条线六个站台；KPO 两条线四个站台。 */
  private static final class Net implements PidsDirectory {
    final Map<String, List<String>> via = new HashMap<>();
    final Map<String, Integer> lines =
        new HashMap<>(Map.of("SURC:HHU", 3, "SURC:KPO", 2, "SURC:SPB", 1, "SURC:PPK", 2));
    final Map<String, Integer> platforms =
        new HashMap<>(Map.of("SURC:HHU", 6, "SURC:KPO", 4, "SURC:SPB", 2));

    @Override
    public Optional<Names> stationName(String stationId) {
      return Optional.ofNullable(
          Map.of(
                  "SURC:HHU", new Names("新笛矢 · 壑湖", "Neo Fueya - Hor Huu"),
                  "SURC:SPB", new Names("主城湾", "Spawn Bay"),
                  "SURC:KPO", new Names("KPO 站", "KPO"),
                  "SURC:NTA", new Names("南渡", "Nam Toa"))
              .get(stationId));
    }

    @Override
    public Optional<LineStyle> line(String operatorCode, String lineCode) {
      return switch (lineCode) {
        case "WS" -> Optional.of(new LineStyle("WS", WS));
        case "MT" -> Optional.of(new LineStyle("MT", 0xD920D9));
        default -> Optional.empty();
      };
    }

    @Override
    public Optional<RouteApi.OperationType> serviceType(String routeId) {
      return Optional.of(RouteApi.OperationType.RAPID);
    }

    @Override
    public List<PidsView.LineChip> linesServing(PidsStationKey station) {
      int count = lines.getOrDefault(station.toString(), 0);
      return java.util.Collections.nCopies(
          count, new PidsView.LineChip("MT", 0xD920D9, new Names("大都会线", "")));
    }

    @Override
    public List<PidsView.LineChip> linesServingPlatform(PidsStationKey station, String platform) {
      return List.of();
    }

    @Override
    public List<RouteStop> stops(String routeId) {
      return ROUTE.equals(routeId) ? STOPS : List.of();
    }

    @Override
    public List<String> via(String routeId) {
      return via.getOrDefault(routeId, List.of());
    }

    @Override
    public int platformCount(String stationId) {
      return platforms.getOrDefault(stationId, 0);
    }

    @Override
    public Optional<Names> lineName(String operatorCode, String lineCode) {
      return "WS".equals(lineCode)
          ? Optional.of(new Names("浦蓝线", "Waterside Line"))
          : Optional.empty();
    }
  }
}
