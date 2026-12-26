package org.fetarute.fetaruteTCAddon.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.Predicate;
import org.fetarute.fetaruteTCAddon.drive.crew.CallReason;
import org.fetarute.fetaruteTCAddon.drive.crew.CallResult;
import org.fetarute.fetaruteTCAddon.drive.crew.CallerRole;
import org.fetarute.fetaruteTCAddon.drive.crew.CrewDuty;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorScore;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorShift;
import org.fetarute.fetaruteTCAddon.drive.crew.SiteExaminer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 列检员：排车、防护的闸、敲击与处置的按住判定、代撤与结算。 */
class InspectorServiceTest {

  private static final String LWN1 = "SURC:D:LWN:1";
  private static final String LWN2 = "SURC:D:LWN:2";
  private static final String TRAIN = "WS-0001";

  private final UUID id = UUID.randomUUID();
  private Instant now = Instant.parse("2026-11-04T10:00:00Z");

  /** 客户端时钟的读数（毫秒）：按住的判定按它量，与服务器时间分开走。 */
  private long client = 1_000_000L;

  private InspectorWorld.Spot feet = spot(0.0, 0.0);
  private double lookX = 1;
  private double lookY;
  private double lookZ;
  private boolean alive = true;
  private final List<UUID> tickets = new ArrayList<>();
  private InspectorWorld.EarlyOutcome nextOutcome = InspectorWorld.EarlyOutcome.ISSUED;
  private Instant departure;
  private String held;
  private InspectorWorld.Train train;
  private UUID question;
  private int requests;
  private Predicate<String> lastAccepts;
  private final List<String> messages = new ArrayList<>();
  private final List<KnockSound> knocks = new ArrayList<>();
  private final List<InspectorShift> settled = new ArrayList<>();
  private InspectorConfig config = config(0.0);
  private InspectorService service;

  private static InspectorWorld.Spot spot(double x, double z) {
    return new InspectorWorld.Spot("w", x, 64.0, z);
  }

  private static InspectorConfig config(double faultRate) {
    return config(faultRate, InspectorConfig.defaults().minPoints());
  }

  private static InspectorConfig config(double faultRate, int minPoints) {
    InspectorConfig base = InspectorConfig.defaults();
    return new InspectorConfig(
        true,
        base.depotRangeBlocks(),
        base.graceSeconds(),
        base.earlySpawnSeconds(),
        base.protectionRangeBlocks(),
        base.protectionOverrunSeconds(),
        base.pointsPerTrain(),
        minPoints,
        base.secondsPerPoint(),
        base.knockSeconds(),
        base.localSeconds(),
        base.repairSeconds(),
        base.restSeconds(),
        faultRate,
        base.generalRatio(),
        base.sideOffsetBlocks(),
        base.hitboxWidth(),
        base.hitboxHeight(),
        base.leakRangeBlocks(),
        base.knockParticles(),
        base.reviewSeconds(),
        base.knockSounds());
  }

  private boolean clear = true;
  private int window = 90;
  private final Object group = new Object();
  private Set<String> returnTracks = Set.of(LWN1);
  private final InspectorWorld world =
      new InspectorWorld() {
        @Override
        public Optional<PlayerSpot> player(UUID player) {
          return Optional.of(new PlayerSpot("P", feet, feet, lookX, lookY, lookZ, alive));
        }

        @Override
        public List<Track> depotTracks() {
          return List.of(
              new Track(LWN1, 1, spot(0.0, 0.0)),
              new Track(LWN2, 2, spot(4.0, 0.0)),
              new Track("SURC:D:HHU:3", 3, spot(500.0, 0.0)));
        }

        @Override
        public Early requestEarly(Predicate<String> accepts, Instant at, Duration maxLead) {
          requests++;
          lastAccepts = accepts;
          if (nextOutcome != EarlyOutcome.ISSUED) {
            return Early.of(nextOutcome);
          }
          UUID ticket = UUID.randomUUID();
          tickets.add(ticket);
          return new Early(EarlyOutcome.ISSUED, ticket, "W1001", departure, LWN2);
        }

        @Override
        public void replaceReturnTracks(List<String> tracks) {
          returnTracks = Set.copyOf(tracks);
        }

        @Override
        public boolean returnTrack(String track) {
          return returnTracks.contains(track);
        }

        @Override
        public Optional<Instant> returnUntil(
            String name, String track, Object identity, Instant at, Instant limit) {
          return Optional.of(at.plusSeconds(window));
        }

        @Override
        public boolean returnClear(String name, String track, Object identity, Instant now) {
          return clear;
        }

        @Override
        public Optional<String> heldTrain(UUID ticket) {
          return Optional.ofNullable(held);
        }

        @Override
        public Optional<Train> train(String trainName, Optional<Object> identity) {
          return Optional.ofNullable(train)
              .filter(value -> identity.isEmpty() || identity.get() == group);
        }
      };

  private final InspectorMessenger messenger =
      new InspectorMessenger() {
        @Override
        public void send(UUID player, String key, Map<String, String> values) {
          messages.add(key);
        }

        @Override
        public void alert(UUID player, String key, Map<String, String> values) {
          messages.add(key);
        }

        @Override
        public void cue(UUID player, String key, Map<String, String> values) {
          messages.add(key);
        }

        @Override
        public void quiz(UUID player, UUID token, KnockSound sound, InspectorWorld.Spot at) {
          question = token;
          knocks.add(sound);
        }

        @Override
        public void quizResult(UUID player, String feedbackKey, KnockSound correct) {
          messages.add(feedbackKey);
          assertEquals(knocks.get(knocks.size() - 1), correct);
        }

        @Override
        public void knock(UUID player, InspectorWorld.Spot at, KnockSound sound) {
          knocks.add(sound);
        }

        @Override
        public void leak(UUID player, InspectorWorld.Spot at) {
          messages.add("leak");
        }
      };

  private static InspectorWorld.Train threeCars() {
    List<InspectorWorld.Car> cars = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      double x = -10.0 * i;
      cars.add(new InspectorWorld.Car(spot(x, 0.0), spot(x + 3.85, 0.0), spot(x - 3.85, 0.0)));
    }
    return new InspectorWorld.Train("W1001", spot(5.0, 0.0), 1.0, 0.0, cars);
  }

  @BeforeEach
  void setUp() {
    departure = now.plusSeconds(240);
    train = threeCars();
    service = newService();
    service.setSettlement(settled::add);
  }

  private InspectorService newService() {
    InspectorService created =
        new InspectorService(world, () -> config, () -> now, messenger, new SplittableRandom(7));
    created.applyRoster(new InspectorDepotRepository.Snapshot(1, java.util.Set.of("SURC:D:LWN")));
    created.setClientClock(player -> client, player -> false);
    return created;
  }

  private void on() {
    assertEquals(InspectorService.DutyStart.STARTED, service.startDuty(id, "P", true));
  }

  private void assignTrain() {
    on();
    service.tick();
    held = TRAIN;
    service.tick();
  }

  private void protect() {
    assignTrain();
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    assertTrue(service.protecting(TRAIN));
  }

  /** 服务器时间与客户端时钟一起走。 */
  private void advance(long millis) {
    now = now.plusMillis(millis);
    client += millis;
  }

  /** 按住一个工具 {@code seconds} 秒：每 200 毫秒一个右键包、一次采样。 */
  private void hold(InspectorService.Tool tool, int point, double seconds) {
    feet = service.marks(id).orElseThrow().points().get(point).spot();
    long steps = Math.round(seconds * 5.0);
    for (long i = 0; i <= steps; i++) {
      service.use(id, tool, OptionalInt.of(point), client);
      service.sample();
      advance(200L);
    }
  }

  /** 松手：隔够久再采样一次。 */
  private void release() {
    advance(InspectorService.RELEASE_GAP_MILLIS + 50L);
    service.sample();
  }

  private void knockAll() {
    int total = service.snapshot(id).orElseThrow().current().orElseThrow().total();
    for (int i = 0; i < total; i++) {
      hold(InspectorService.Tool.HAMMER, i, 3.2);
      release();
    }
  }

  @Test
  void recodeUpdatesTheLocalRosterAndReturnTracksWithoutReloading() {
    on();
    assertTrue(service.onDutyAt("surc"));
    assertFalse(service.onDutyAt("SUR"));
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    var next = new InspectorDepotRepository.Snapshot(2, Set.of("NEW:D:LWN"));
    var tracks =
        new org.fetarute.fetaruteTCAddon.company.api.InspectorRename.Tracks(
            java.nio.file.Path.of("config.yml"), "before", "after", List.of("NEW:D:LWN:1"), 1);
    service.afterOperatorRename(
        new org.fetarute.fetaruteTCAddon.company.api.InspectorRename(
            java.util.Map.of(
                org.fetarute.fetaruteTCAddon.interlink.ServerIdentity.id().orElse(""), next),
            1,
            Optional.of(tracks)));
    service.applyRoster(new InspectorDepotRepository.Snapshot(1, Set.of("SURC:D:LWN")));
    assertEquals(next, service.roster());
    assertFalse(world.returnTrack(LWN1));
    assertTrue(world.returnTrack("NEW:D:LWN:1"));
  }

  @Test
  void previewDoesNotAssignOrBypassLastMomentConflictChecks() {
    assertFalse(service.canReceiveReturn(TRAIN, LWN1, group));
    on();
    window = 90;
    assertFalse(service.canReceiveReturn(TRAIN, LWN2, group));
    assertTrue(service.canReceiveReturn(TRAIN, LWN1, group));
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    clear = false;
    assertFalse(service.canReceiveReturn(TRAIN, LWN1, group));
    clear = true;
    window = 20;
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> true));
    assertFalse(service.canReceiveReturn(TRAIN, LWN1, group));
  }

  @Test
  void returnNeedsAnIdleInspectorAnExplicitArrivalAndEnoughTime() {
    List<String> released = new ArrayList<>();
    service.setReturnReleased(released::add);
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> true));
    on();
    assertFalse(service.holdReturn(TRAIN, LWN2, group, () -> true));
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> false));
    window = 20;
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> true));
    window = 90;
    assertTrue(service.holdReturn(TRAIN, LWN1, group, () -> true));
    assertFalse(service.holdReturn(TRAIN, LWN1, new Object(), () -> true));
    assertTrue(service.holdReturn(TRAIN, LWN1, group, () -> false));
    assertTrue(service.snapshot(id).orElseThrow().current().orElseThrow().returning());
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    knockAll();
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> false));
    assertEquals(1, service.snapshot(id).orElseThrow().trains());
    assertEquals(0, requests);
    assertEquals(List.of(TRAIN), released);
  }

  @Test
  void leavingDutyReleasesReturnAndNeverReassignsFromPolling() {
    List<String> released = new ArrayList<>();
    service.setReturnReleased(released::add);
    on();
    assertTrue(service.holdReturn(TRAIN, LWN1, group, () -> true));
    assertTrue(service.endDuty(id, InspectorShift.EndReason.OFF_DUTY));
    on();
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> false));
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    assertEquals(List.of(TRAIN), released);
  }

  @Test
  void returnBorrowsOnlyAnUnmaterializedDepartureAndResumesTheSameTicket() {
    on();
    service.tick();
    assertEquals(1, tickets.size());
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> false));
    assertFalse(service.snapshot(id).orElseThrow().current().orElseThrow().returning());
    assertTrue(service.holdReturn(TRAIN, LWN1, group, () -> true));
    held = "depart";
    service.tick();
    assertTrue(service.snapshot(id).orElseThrow().current().orElseThrow().returning());
    clear = false;
    advance(1100);
    service.tick();
    service.tick();
    var resumed = service.snapshot(id).orElseThrow().current().orElseThrow();
    assertFalse(resumed.returning());
    assertEquals(InspectorDisplay.State.GO_PROTECT, resumed.state());
    assertEquals(1, tickets.size());
  }

  @Test
  void idleInspectorTakesReturnBeforeAWaitingColleague() {
    on();
    service.tick();
    UUID idle = UUID.randomUUID();
    assertEquals(InspectorService.DutyStart.STARTED, service.startDuty(idle, "Q", true));
    assertTrue(service.holdReturn(TRAIN, LWN1, group, () -> true));
    assertTrue(service.snapshot(idle).orElseThrow().current().orElseThrow().returning());
    assertEquals(
        InspectorDisplay.State.WAITING_TRAIN,
        service.snapshot(id).orElseThrow().current().orElseThrow().state());
    assertEquals(1, tickets.size());
  }

  @Test
  void expiredDepartureIsNotRestoredAfterReturn() {
    departure = now.plusSeconds(10);
    on();
    service.tick();
    assertTrue(service.holdReturn(TRAIN, LWN1, group, () -> true));
    nextOutcome = InspectorWorld.EarlyOutcome.TOO_EARLY;
    advance(11000);
    clear = false;
    service.tick();
    service.tick();
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    assertEquals(1, tickets.size());
    assertEquals(100, service.snapshot(id).orElseThrow().points());
  }

  @Test
  void sameTrackAndInsufficientWindowKeepTheDepartureTicket() {
    on();
    service.tick();
    returnTracks = Set.of(LWN1, LWN2);
    assertFalse(service.holdReturn(TRAIN, LWN2, group, () -> true));
    window = 20;
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> true));
    held = TRAIN;
    service.tick();
    assertEquals(
        InspectorDisplay.State.GO_PROTECT,
        service.snapshot(id).orElseThrow().current().orElseThrow().state());
    assertEquals(1, tickets.size());
  }

  @Test
  void spawnBetweenTwoTicksAlreadyOwnsTheInspector() {
    on();
    service.tick();
    held = TRAIN;
    assertFalse(service.holdReturn("other", LWN1, group, () -> true));
    service.tick();
    assertEquals(
        InspectorDisplay.State.GO_PROTECT,
        service.snapshot(id).orElseThrow().current().orElseThrow().state());
  }

  @Test
  void outboundAssignmentHasPriorityOverReturn() {
    List<String> released = new ArrayList<>();
    service.setReturnReleased(released::add);
    assignTrain();
    assertFalse(service.holdReturn("other", LWN1, group, () -> true));
    assertFalse(service.snapshot(id).orElseThrow().current().orElseThrow().returning());
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    assertEquals(List.of(), released);
  }

  @Test
  void inboundPreemptsEvenProtectedReturn() {
    on();
    assertTrue(service.holdReturn(TRAIN, LWN1, group, () -> true));
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    clear = false;
    advance(1100);
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> false));
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    assertTrue(messages.contains("inspector.job.return-cancelled"));
  }

  @Test
  void inspectorTickPreemptsBeforeTheNextDispatchPoll() {
    List<String> released = new ArrayList<>();
    service.setReturnReleased(released::add);
    on();
    assertTrue(service.holdReturn(TRAIN, LWN1, group, () -> true));
    clear = false;
    advance(1100);
    service.tick();
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    assertTrue(messages.contains("inspector.job.return-cancelled"));
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> false));
    assertEquals(List.of(TRAIN), released);
  }

  @Test
  void returnProtectionCannotOverrunTheDeadline() {
    List<String> released = new ArrayList<>();
    service.setReturnReleased(released::add);
    on();
    assertTrue(service.holdReturn(TRAIN, LWN1, group, () -> true));
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    advance(90000);
    assertFalse(service.holdReturn(TRAIN, LWN1, group, () -> false));
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    assertEquals(List.of(TRAIN), released);
  }

  @Test
  void onlyStartsInAConfiguredDepotNearby() {
    feet = spot(500.0, 0.0);
    assertEquals(InspectorService.DutyStart.NOT_AT_DEPOT, service.startDuty(id, "P", true));
    feet = spot(0.0, 0.0);
    assertEquals(InspectorService.DutyStart.NO_PERMISSION, service.startDuty(id, "P", false));
    on();
    assertEquals(InspectorService.DutyStart.ALREADY_ON_DUTY, service.startDuty(id, "P", true));
    assertEquals("SURC:D:LWN", service.status().get(0).depot());
  }

  @Test
  void otherRolesBlockStarting() {
    service.setCrewBusy(player -> Optional.of(CrewDuty.Role.STATION_MASTER));
    assertEquals(InspectorService.DutyStart.BUSY_STATION_MASTER, service.startDuty(id, "P", true));
  }

  @Test
  void requestsOnlyForThisDepotsTracks() {
    on();
    service.tick();
    assertEquals(1, requests);
    assertTrue(lastAccepts.test(LWN2));
    assertFalse(lastAccepts.test("SURC:D:HHU:3"));
  }

  @Test
  void quizRejectsStaleClicksAndLateAnswers() {
    on();
    assertTrue(service.drill(id));
    String first = question.toString();
    service.answer(id, first, knocks.get(0).key());
    assertTrue(messages.contains("inspector.quiz.right"));
    assertTrue(service.drill(id));
    service.answer(id, first, knocks.get(0).key());
    assertFalse(service.drill(id));
    advance(14500);
    var snapshot = service.snapshot(id).orElseThrow();
    var bar = InspectorDisplay.bar(snapshot, 90);
    assertEquals("inspector.bar.quiz", bar.key());
    assertEquals("1", bar.values().get("seconds"));
    assertTrue(
        InspectorDisplay.rows(snapshot).stream()
            .anyMatch(
                row ->
                    row.valueKey().equals("inspector.sidebar.value.quiz")
                        && "1".equals(row.values().get("seconds"))));
    advance(500);
    service.answer(id, question.toString(), knocks.get(1).key());
    assertTrue(messages.contains("inspector.quiz.timeout"));
    assertEquals(0, service.snapshot(id).orElseThrow().quizSeconds());
    assertTrue(service.drill(id));
    service.answer(
        id, question.toString(), knocks.get(2) == KnockSound.NORMAL ? "loose" : "normal");
    assertTrue(messages.contains("inspector.quiz.wrong"));
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    assertEquals(1, settled.get(0).counts().quizRight());
  }

  @Test
  void skippedInspectionEarnsNoTrain() {
    protect();
    service.pressProtection(id);
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    assertEquals(0, settled.get(0).counts().trains());
    assertEquals(1, settled.get(0).counts().incomplete());
  }

  @Test
  void awayDuringGraceCannotRequestATrain() {
    on();
    feet = spot(500.0, 0.0);
    service.tick();
    assertEquals(0, requests);
  }

  @Test
  void idleColleaguesShareOneDepotLookup() {
    nextOutcome = InspectorWorld.EarlyOutcome.TOO_EARLY;
    on();
    assertEquals(
        InspectorService.DutyStart.STARTED, service.startDuty(UUID.randomUUID(), "Q", true));
    service.tick();
    assertEquals(1, requests);
  }

  @Test
  void idleRequestsAreThrottled() {
    nextOutcome = InspectorWorld.EarlyOutcome.TOO_EARLY;
    on();
    service.tick();
    advance(1000L);
    service.tick();
    assertEquals(1, requests);
    advance(InspectorService.REQUEST_RETRY.toMillis());
    service.tick();
    assertEquals(2, requests);
  }

  @Test
  void protectionNeedsToBeAtTheHead() {
    assignTrain();
    feet = spot(-20.0, 0.0);
    service.pressProtection(id);
    assertFalse(service.protecting(TRAIN));
    assertTrue(messages.contains("inspector.cue.go-head"));
    feet = spot(5.0, 2.0);
    service.pressProtection(id);
    assertTrue(service.protecting(TRAIN));
    assertEquals(8, service.marks(id).orElseThrow().points().size());
  }

  @Test
  void pointsOnlyLightAfterProtection() {
    assignTrain();
    assertTrue(service.marks(id).orElseThrow().points().isEmpty());
    assertTrue(service.marks(id).orElseThrow().flashing());
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), client);
    assertTrue(messages.contains("inspector.cue.need-protection"));
    assertTrue(knocks.isEmpty());
  }

  @Test
  void holdingKnocksThreeTimesThenMarksThePoint() {
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 3.2);
    assertEquals(3, knocks.size());
    assertEquals(1, service.snapshot(id).orElseThrow().current().orElseThrow().knocked());
    // 接着按住不再响
    hold(InspectorService.Tool.HAMMER, 0, 1.0);
    assertEquals(3, knocks.size());
  }

  @Test
  void bunchedPacketsUnderLagDoNotBreakTheHold() {
    protect();
    feet = service.marks(id).orElseThrow().points().get(0).spot();
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), client);
    // 弱网：服务器这边一秒多没收到包，客户端时钟（tick 结束包同样晚到）也没往前走
    for (int i = 0; i < 6; i++) {
      now = now.plusMillis(200L);
      service.sample();
    }
    // 包成堆到达：客户端上是每 4 tick 一个
    for (int i = 0; i < 15; i++) {
      client += 200L;
      service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), client);
      service.sample();
    }
    assertEquals(
        1,
        service.snapshot(id).orElseThrow().current().orElseThrow().knocked(),
        "客户端上一直按着：算敲完，不因服务器上的空档判成松手");
  }

  @Test
  void clientClockCanRunAheadOfQueuedRepeatsWithoutCuttingTheHold() {
    protect();
    feet = service.marks(id).orElseThrow().points().get(0).spot();
    boolean[] pending = {false};
    service.setClientClock(player -> client, player -> pending[0]);
    long start = client;
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), start);
    now = now.plusMillis(2600);
    client += 2600;
    pending[0] = true;
    // 客户端已发送 13 个续按，服务器开始采样时，主线程尚未执行对应的工具动作。
    for (int n = 1; n <= 13; n++) {
      service.sample();
      service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), start + 200L * n);
    }
    pending[0] = false;
    service.sample();
    assertEquals(2, knocks.size(), "跨过两拍只播放当前一拍");
    for (int n = 0; n < 3; n++) {
      advance(200L);
      service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), client);
      service.sample();
    }
    assertEquals(2, knocks.size());
    assertEquals(1, service.snapshot(id).orElseThrow().current().orElseThrow().knocked());
    assertFalse(messages.contains("inspector.cue.short-knock"));
  }

  @Test
  void switchSettlesOnlyConfirmedTimeWithoutWaitingForNextSample() {
    protect();
    feet = service.marks(id).orElseThrow().points().get(0).spot();
    for (int n = 0; n <= 15; n++) {
      service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), client + 200L * n);
    }
    client += 3000L;
    service.releaseTool(id);
    assertEquals(1, knocks.size(), "一批包不追补旧锤声");
    assertEquals(1, service.snapshot(id).orElseThrow().current().orElseThrow().knocked());
    hold(InspectorService.Tool.TREAT, 0, 2.8);
    service.releaseTool(id);
    assertTrue(messages.contains("inspector.cue.short-treat"));
    assertFalse(messages.contains("inspector.cue.treated"));
    assertTrue(service.snapshot(id).orElseThrow().holding().isEmpty());
  }

  @Test
  void aGapOfMoreThanSixClientTicksIsARelease() {
    protect();
    feet = service.marks(id).orElseThrow().points().get(0).spot();
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), client);
    client += 200L;
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), client);
    client += InspectorService.RELEASE_GAP_MILLIS + 50L;
    service.sample();
    client += 3_000L;
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), client);
    service.sample();
    assertEquals(
        0,
        service.snapshot(id).orElseThrow().current().orElseThrow().knocked(),
        "中间松过手：重新算，不接着上一次");
  }

  @Test
  void releasingEarlyDoesNotMarkThePoint() {
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 1.0);
    release();
    assertEquals(0, service.snapshot(id).orElseThrow().current().orElseThrow().knocked());
  }

  @Test
  void releaseDetectionDoesNotCompleteAnEarlyKnock() {
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 2.8);
    service.sample(); // 最后一个按住包在 2.8 秒，这一拍虽已到 3 秒，松手仍待判定
    var holding = service.snapshot(id).orElseThrow().holding().orElseThrow();
    assertTrue(holding.progress() < 1.0f);
    assertEquals(1L, holding.remaining());
    release();
    assertTrue(messages.contains("inspector.cue.short-knock"));
    assertEquals(0, service.snapshot(id).orElseThrow().current().orElseThrow().knocked());
  }

  @Test
  void treatmentNeedsAKnockFirst() {
    protect();
    feet = service.marks(id).orElseThrow().points().get(0).spot();
    service.use(id, InspectorService.Tool.TREAT, OptionalInt.of(0), client);
    assertTrue(messages.contains("inspector.cue.knock-first"));
  }

  @Test
  void releaseAfterLocalSecondsIsLocalAndHoldingOnIsRepair() {
    config = config(1.0);
    service = newService();
    service.setSettlement(settled::add);
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 3.2);
    release();
    hold(InspectorService.Tool.TREAT, 0, 3.2);
    release();
    assertTrue(messages.contains("inspector.cue.treated"));

    hold(InspectorService.Tool.HAMMER, 1, 3.2);
    release();
    hold(InspectorService.Tool.TREAT, 1, 15.4);
    assertTrue(messages.contains("inspector.cue.repaired"));
    release();
    assertEquals(
        InspectorDisplay.PointState.TREATED,
        service.marks(id).orElseThrow().points().get(1).state());
  }

  @Test
  void shortTreatmentDoesNothing() {
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 3.2);
    release();
    hold(InspectorService.Tool.TREAT, 0, 1.0);
    release();
    assertEquals(
        InspectorDisplay.PointState.KNOCKED,
        service.marks(id).orElseThrow().points().get(0).state());
  }

  @Test
  void releaseDetectionDoesNotPromoteLocalTreatmentToRepair() {
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 3.0);
    release();
    hold(InspectorService.Tool.TREAT, 0, 14.8);
    service.sample();
    assertFalse(messages.contains("inspector.cue.repaired"));
    release();
    assertTrue(messages.contains("inspector.cue.treated"));
  }

  @Test
  void newPressSettlesThePreviousReleaseBeforeTheNextSample() {
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 3.0);
    release();
    hold(InspectorService.Tool.TREAT, 0, 3.0);
    advance(200L);
    feet = service.marks(id).orElseThrow().points().get(1).spot();
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(1), client);
    assertEquals(
        InspectorDisplay.PointState.TREATED,
        service.marks(id).orElseThrow().points().get(0).state());
  }

  @Test
  void correctlyTreatedFaultOnlyEarnsOnceAfterCompleteInspection() {
    config = config(1.0);
    service = newService();
    service.setSettlement(settled::add);
    protect();
    int total = service.snapshot(id).orElseThrow().current().orElseThrow().total();
    for (int point = 0; point < total; point++) {
      hold(InspectorService.Tool.HAMMER, point, 3.2);
      release();
      KnockSound sound = knocks.get(knocks.size() - 1);
      if (sound != KnockSound.NORMAL) {
        hold(InspectorService.Tool.TREAT, point, sound == KnockSound.LOOSE ? 3.2 : 15.4);
        release();
      }
    }
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    InspectorShift.Counts counts = settled.get(0).counts();
    assertEquals(1, counts.trains());
    assertEquals(1, counts.paidLocal() + counts.paidRepair());
  }

  @Test
  void withdrawingSettlesAndRests() {
    protect();
    knockAll();
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    assertFalse(service.protecting(TRAIN));
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    assertTrue(service.snapshot(id).orElseThrow().restSeconds() > 0L);
    assertEquals(1, service.snapshot(id).orElseThrow().trains());

    int before = requests;
    service.tick();
    assertEquals(before, requests, "休息时不排下一列");
    service.pressProtection(id);
    assertTrue(service.reviewMarks(id).isEmpty());
    service.tick();
    assertEquals(before + 1, requests, "可以自己结束休息");
  }

  @Test
  void withdrawingShowsAReviewThatExpires() {
    config = config(1.0);
    service = newService();
    service.setSettlement(settled::add);
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 3.2);
    release();
    feet = spot(5.0, 0.0);
    service.pressProtection(id);

    List<InspectorDisplay.PointMark> review = service.reviewMarks(id).orElseThrow();
    assertEquals(8, review.size());
    assertTrue(service.marks(id).isEmpty(), "车头标线与车身罩子不再画");
    long missed =
        review.stream().filter(mark -> mark.state() == InspectorDisplay.PointState.MISSED).count();
    assertEquals(1, missed, "一处毛病没处置就是漏判，标红");
    assertTrue(service.snapshot(id).orElseThrow().reviewSeconds() > 0);
    assertTrue(
        InspectorDisplay.bar(service.snapshot(id).orElseThrow(), 240)
            .key()
            .endsWith(".review-next"));

    now = now.plusSeconds(10);
    service.tick();
    assertTrue(service.reviewMarks(id).isEmpty(), "亮够秒数就撤");
    assertEquals(0L, service.snapshot(id).orElseThrow().reviewSeconds());
  }

  @Test
  void tappingAReviewedPointReplaysItsRealSoundOnce() {
    config = config(1.0);
    service = newService();
    protect();
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    List<InspectorDisplay.PointMark> review = service.reviewMarks(id).orElseThrow();
    int faulty = -1;
    for (int i = 0; i < review.size(); i++) {
      if (review.get(i).state() == InspectorDisplay.PointState.MISSED) {
        faulty = i;
      }
    }
    knocks.clear();
    feet = spot(100, 100);
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(faulty), client);
    assertTrue(knocks.isEmpty(), "撤防后不能远程点到车尾");
    feet = review.get(faulty).spot();
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(faulty), client);
    for (int i = 0; i < 5; i++) {
      advance(200L);
      service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(faulty), client);
    }
    assertEquals(1, knocks.size(), "按住不连响");
    assertTrue(knocks.get(0) != KnockSound.NORMAL, "放的是这个点真实的声音");
    advance(1_000L);
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(faulty), client);
    assertEquals(2, knocks.size(), "松手再点又响");

    service.use(id, InspectorService.Tool.TREAT, OptionalInt.of(faulty), client);
    assertTrue(messages.contains("inspector.cue.reviewing"), "复盘时不能处置");
  }

  @Test
  void timedOutReviewShowsUnknockedAsSkipped() {
    config = config(1.0);
    service = newService();
    protect();
    now = departure.plusSeconds(30);
    service.tick();
    assertTrue(
        service.reviewMarks(id).orElseThrow().stream()
            .allMatch(mark -> mark.state() == InspectorDisplay.PointState.SKIPPED),
        "代撤时没敲的点不计分，复盘也不标漏判");
  }

  @Test
  void reviewClearsWhenTheNextTrainArrives() {
    protect();
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    assertTrue(service.reviewMarks(id).isPresent());
    service.next(id);
    service.tick();
    service.tick();
    assertTrue(service.reviewMarks(id).isEmpty());
    assertTrue(service.marks(id).isPresent());
  }

  @Test
  void zeroReviewSecondsMeansNoReview() {
    InspectorConfig base = config(0.0);
    config =
        new InspectorConfig(
            base.enabled(),
            base.depotRangeBlocks(),
            base.graceSeconds(),
            base.earlySpawnSeconds(),
            base.protectionRangeBlocks(),
            base.protectionOverrunSeconds(),
            base.pointsPerTrain(),
            base.minPoints(),
            base.secondsPerPoint(),
            base.knockSeconds(),
            base.localSeconds(),
            base.repairSeconds(),
            base.restSeconds(),
            base.faultRate(),
            base.generalRatio(),
            base.sideOffsetBlocks(),
            base.hitboxWidth(),
            base.hitboxHeight(),
            base.leakRangeBlocks(),
            base.knockParticles(),
            0,
            base.knockSounds());
    service = newService();
    protect();
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    assertTrue(service.reviewMarks(id).isEmpty());
  }

  @Test
  void overrunIsRemovedBySystemAndUnknockedIsNotMissed() {
    protect();
    now = departure.plusSeconds(29);
    service.tick();
    assertTrue(service.protecting(TRAIN), "时限内接着扣");
    now = departure.plusSeconds(30);
    service.tick();
    assertFalse(service.protecting(TRAIN));
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    InspectorShift.Counts counts = settled.get(0).counts();
    assertEquals(1, counts.protectionTimeouts());
    assertEquals(0, counts.missedPoints());
    assertEquals(0, counts.trains());
    assertEquals(95, InspectorScore.evaluate(counts).points());
  }

  @Test
  void departureGateExpiresBeforeTheNextTickAndLateWithdrawalCountsAsTimeout() {
    protect();
    now = departure.plusSeconds(config.protectionOverrunSeconds());
    assertFalse(service.protecting(TRAIN));
    service.pressProtection(id);
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    InspectorShift.Counts counts = settled.get(0).counts();
    assertEquals(1, counts.protectionTimeouts());
    assertEquals(0, counts.trains());
  }

  @Test
  void queuedRepeatsCannotExtendProtectionOrSettleAfterExpiry() {
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 2.8);
    service.setClientClock(player -> client, player -> true);
    now = departure.plusSeconds(config.protectionOverrunSeconds());
    service.sample();
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    service.releaseTool(id);
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    assertEquals(0, settled.get(0).counts().knocked());
    assertEquals(1, settled.get(0).counts().protectionTimeouts());
  }

  @Test
  void holdCannotCompleteAfterProtectionExpiresBetweenTicks() {
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 2.8);
    now = departure.plusSeconds(config.protectionOverrunSeconds());
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), client);
    service.sample();
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    InspectorShift.Counts counts = settled.get(0).counts();
    assertEquals(0, counts.knocked());
    assertEquals(1, counts.protectionTimeouts());
  }

  @Test
  void notProtectingByDepartureLetsTheTrainGoAndCounts() {
    assignTrain();
    nextOutcome = InspectorWorld.EarlyOutcome.TOO_EARLY;
    now = departure;
    service.tick();
    assertFalse(service.protecting(TRAIN));
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    assertEquals(1, settled.get(0).counts().missedTrains());
  }

  @Test
  void trainLeavingVoidsTheJobWithoutScore() {
    protect();
    InspectorWorld.Train moved =
        new InspectorWorld.Train("W1001", spot(100.0, 0.0), 1.0, 0.0, train.cars());
    train = moved;
    service.tick();
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    assertEquals(0, settled.get(0).trainsHandled());
  }

  @Test
  void trainVanishingVoidsTheJob() {
    protect();
    train = null;
    service.tick();
    assertFalse(service.protecting(TRAIN));
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
  }

  @Test
  void trainCreepingAwayIsMeasuredFromTheOriginalHeadPosition() {
    assignTrain();
    train = new InspectorWorld.Train("W1001", spot(10.0, 0.0), 1.0, 0.0, train.cars());
    service.tick();
    assertTrue(service.snapshot(id).orElseThrow().current().isPresent());
    train = new InspectorWorld.Train("W1001", spot(15.0, 0.0), 1.0, 0.0, train.cars());
    service.tick();
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
  }

  @Test
  void withdrawingBetweenTicksDoesNotCountADeletedTrain() {
    protect();
    train = null;
    service.pressProtection(id);
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    assertEquals(0, settled.get(0).counts().trains());
    assertTrue(messages.contains("inspector.job.gone"));
  }

  @Test
  void tooLittleLeadIsExempt() {
    departure = now.plusSeconds(30);
    on();
    service.tick();
    held = TRAIN;
    service.tick();
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty(), "不足 3 个点免检");
    assertTrue(messages.contains("inspector.job.exempt"));
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    assertEquals(0, settled.get(0).trainsHandled());
  }

  @Test
  void lessLeadDrawsFewerPoints() {
    departure = now.plusSeconds(50);
    on();
    service.tick();
    held = TRAIN;
    service.tick();
    feet = spot(5.0, 0.0);
    service.pressProtection(id);
    assertEquals(4, service.marks(id).orElseThrow().points().size());
  }

  @Test
  void trainWithFewerAvailablePointsThanTheMinimumIsExempt() {
    config = config(0.0, 7);
    train = new InspectorWorld.Train("W1001", train.head(), 1.0, 0.0, List.of(train.cars().get(0)));
    assignTrain();
    assertTrue(service.snapshot(id).orElseThrow().current().isEmpty());
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    assertEquals(0, settled.get(0).counts().missedTrains());
  }

  @Test
  void leavingTheDepotEndsTheShiftAfterGrace() {
    on();
    feet = spot(500.0, 0.0);
    service.tick();
    assertTrue(service.onDuty(id));
    now = now.plusSeconds(30);
    service.tick();
    assertFalse(service.onDuty(id));
    assertEquals(InspectorShift.EndReason.LEFT_DEPOT, settled.get(0).endReason());
  }

  @Test
  void endingDutyReleasesProtection() {
    protect();
    service.endDuty(id, InspectorShift.EndReason.OFF_DUTY);
    assertFalse(service.protecting(TRAIN));
  }

  @Test
  void callDialogCannotSubmitForACompletedTrain() {
    List<String> calls = new ArrayList<>();
    service.setSignallerLink(
        (player, role, trainName, reason) -> {
          assertEquals(CallerRole.INSPECTOR, role);
          calls.add(trainName);
          return CallResult.of(CallResult.Status.CALLED);
        });
    protect();
    String dialogTrain = service.callTarget(id).orElseThrow();
    service.call(id, "older-train", CallReason.GENERAL);
    service.call(id, dialogTrain, CallReason.GENERAL);
    service.pressProtection(id);
    advance(11_000L);
    service.call(id, dialogTrain, CallReason.GENERAL);
    assertEquals(List.of(TRAIN), calls);
    assertEquals("inspector.call.no-train", messages.getLast());
  }

  @Test
  void offNeedsTwoPresses() {
    on();
    service.pressOff(id);
    assertTrue(service.onDuty(id));
    service.pressOff(id);
    assertFalse(service.onDuty(id));
  }

  @Test
  void leavingThePointCancelsTheHoldEvenWhenUsePacketsContinue() {
    protect();
    hold(InspectorService.Tool.HAMMER, 0, 2.8);
    feet = spot(40, 40);
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.empty(), client);
    service.sample();
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.of(0), client);
    service.sample();
    assertEquals(0, service.snapshot(id).orElseThrow().current().orElseThrow().knocked());
    assertEquals(3, knocks.size());
    assertTrue(messages.contains("inspector.cue.too-far"));
  }

  @Test
  void lowHitboxCanBeKnockedEvenWhenItsCenterIsOutOfReach() {
    protect();
    var target = service.marks(id).orElseThrow().points().get(0).spot();
    feet =
        new InspectorWorld.Spot(target.world(), target.x() - 3.05, target.y() + 1.96, target.z());
    for (int n = 0; n <= 15; n++) {
      service.use(
          id,
          InspectorService.Tool.HAMMER,
          n % 2 == 0 ? OptionalInt.of(0) : OptionalInt.empty(),
          client);
      service.sample();
      advance(200);
    }
    assertEquals(
        InspectorDisplay.PointState.KNOCKED,
        service.marks(id).orElseThrow().points().get(0).state());
  }

  @Test
  void sightFallbackFindsAPointWhenNoHitbox() {
    protect();
    InspectorWorld.Spot target = service.marks(id).orElseThrow().points().get(0).spot();
    feet = new InspectorWorld.Spot(target.world(), target.x() - 1.0, target.y(), target.z());
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.empty(), client);
    assertEquals(1, knocks.size(), "视线前方 1 格有点");
  }

  @Test
  void sightFallbackTellsToAimWhenNothingInSight() {
    protect();
    feet = spot(500.0, 500.0);
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.empty(), client);
    assertTrue(messages.contains("inspector.cue.aim"));
  }

  @Test
  void sidebarShowsOnlyCurrentExaminerTargets() {
    on();
    var regular = InspectorDisplay.rows(service.snapshot(id).orElseThrow());
    assertTrue(
        regular.stream().anyMatch(r -> r.valueKey().equals("inspector.sidebar.value.regular")));
    assertFalse(
        regular.stream().anyMatch(r -> r.labelKey().equals("inspector.sidebar.label.quiz")));
    service.setExaminer(
        new SiteExaminer() {
          @Override
          public Optional<Progress> progress(UUID player) {
            return Optional.of(new Progress(true, 2, 5, true));
          }
        });
    var practice = InspectorDisplay.rows(service.snapshot(id).orElseThrow());
    assertTrue(
        practice.stream().anyMatch(r -> r.valueKey().equals("inspector.sidebar.value.practice")));
    assertTrue(
        practice.stream().anyMatch(r -> r.valueKey().equals("inspector.sidebar.value.quiz-done")));
    assertTrue(
        practice.stream()
            .anyMatch(r -> "2".equals(r.values().get("n")) && "5".equals(r.values().get("max"))));
  }

  private void startLesson() {
    service.setExaminer(
        new SiteExaminer() {
          @Override
          public boolean practicing(UUID player) {
            return true;
          }

          @Override
          public boolean examining(UUID player) {
            return true;
          }
        });
    protect();
  }

  /** HHU 走道上眼睛比车底点高约 1.96 格。站定后对准目标中心。 */
  private void aimAtFirst(double dx, double dz) {
    var target = service.marks(id).orElseThrow().points().getFirst().spot();
    feet =
        new InspectorWorld.Spot(
            target.world(), target.x() - dx, target.y() + 1.96, target.z() - dz);
    double distance = feet.distance(target);
    lookX = dx / distance;
    lookY = -1.96 / distance;
    lookZ = dz / distance;
  }

  @Test
  void fixedPositionCanReachTheLowGlowFromTheWalkway() {
    startLesson();
    aimAtFirst(0, 4.5);
    for (int n = 0; n <= 15; n++) {
      service.use(id, InspectorService.Tool.HAMMER, OptionalInt.empty(), client);
      service.sample();
      advance(200);
    }
    assertEquals(
        InspectorDisplay.PointState.KNOCKED,
        service.marks(id).orElseThrow().points().getFirst().state());
  }

  @Test
  void lookingThroughTheFrontClickBoxStillKnocksTheAimedGlow() {
    train =
        new InspectorWorld.Train(
            "W1001",
            spot(5, 0),
            1,
            0,
            List.of(new InspectorWorld.Car(spot(0, 0), spot(1.15, 0), spot(-3.85, 0))));
    startLesson();
    aimAtFirst(3.5, 0.8);
    for (int n = 0; n <= 15; n++) {
      service.use(
          id,
          InspectorService.Tool.HAMMER,
          n % 2 == 0 ? OptionalInt.of(1) : OptionalInt.empty(),
          client);
      service.sample();
      advance(200);
    }
    var points = service.marks(id).orElseThrow().points();
    assertEquals(InspectorDisplay.PointState.KNOCKED, points.getFirst().state());
    assertEquals(InspectorDisplay.PointState.PENDING, points.get(1).state());
  }

  @Test
  void aimedButUnreachableGivesDistanceFeedback() {
    startLesson();
    aimAtFirst(0, 5.1);
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.empty(), client);
    assertEquals("inspector.cue.too-far", messages.getLast());
    assertTrue(knocks.isEmpty());
  }

  @Test
  void extraReachDoesNotExtendThroughTheCar() {
    startLesson();
    aimAtFirst(0, -4.5);
    service.use(id, InspectorService.Tool.HAMMER, OptionalInt.empty(), client);
    assertTrue(knocks.isEmpty());
  }

  @Test
  void lessonUsesRealToolsThenReturnsToBlindOrders() {
    startLesson();
    assertEquals(3, service.marks(id).orElseThrow().points().size());
    for (int i = 0; i < 3; i++) {
      hold(InspectorService.Tool.HAMMER, i, 3.2);
      release();
      assertTrue(
          messages.contains("inspector.lesson." + List.of("normal", "loose", "damaged").get(i)));
      if (i > 0) {
        hold(InspectorService.Tool.TREAT, i, 3.2);
        assertEquals(
            i == 1 ? "release-local" : "hold-repair",
            service.snapshot(id).orElseThrow().holding().orElseThrow().key());
        if (i == 2) {
          hold(InspectorService.Tool.TREAT, i, 12);
        }
        release();
      }
    }
    feet = spot(5, 0);
    service.pressProtection(id);
    assertTrue(
        service.reviewMarks(id).orElseThrow().stream()
            .allMatch(x -> x.state() == InspectorDisplay.PointState.RIGHT));
    service.pressProtection(id);
    service.tick();
    service.tick();
    service.pressProtection(id);
    assertEquals(8, service.marks(id).orElseThrow().points().size());
  }

  @Test
  void removedDepotFinishesProtectedJobWithoutReassigning() {
    protect();
    service.applyRoster(new InspectorDepotRepository.Snapshot(3, java.util.Set.of()));
    service.applyRoster(new InspectorDepotRepository.Snapshot(2, java.util.Set.of(LWN2)));
    service.tick();
    assertTrue(service.protecting(TRAIN));
    assertFalse(service.available());
    service.pressProtection(id);
    service.tick();
    assertFalse(service.onDuty(id));
    assertEquals(1, requests);
  }

  @Test
  void cannotStartWithoutChestProtection() {
    service.setDutyListener(
        new InspectorService.DutyListener() {
          public boolean secure(UUID player) {
            return false;
          }

          public void started(UUID player) {
            throw new AssertionError();
          }

          public void ended(UUID player) {
            throw new AssertionError();
          }
        });
    assertEquals(InspectorService.DutyStart.CHEST_UNSAFE, service.startDuty(id, "P", true));
    assertFalse(service.onDuty(id));
  }
}
