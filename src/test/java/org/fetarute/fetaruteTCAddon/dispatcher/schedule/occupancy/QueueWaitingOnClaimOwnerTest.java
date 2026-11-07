package org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

/**
 * 正在等本车让出占用的车，不能反用排队位挡住本车。
 *
 * <p>形态：待命车 A 占着尽头折返咽喉；站台上的 B 下一站就是这个咽喉，被 A 的占用挡着，同时在咽喉前的单线桥上排了队。A 折返出站要过这段单线桥，若被 B 的排队位挡住， 两车互等到底。
 */
class QueueWaitingOnClaimOwnerTest {

  private static final OccupancyResource TURNBACK_THROAT =
      OccupancyResource.forNode(NodeId.of("SURC:D:OFL:6:001"));
  private static final OccupancyResource BRIDGE =
      OccupancyResource.forConflict("single:section:bridge:SWITCHER:A~SWITCHER:B");

  @Test
  void ownerOfTheBlockingClaimPassesTheQueueOfATrainWaitingOnIt() {
    SimpleOccupancyManager manager = manager();
    assertTrue(manager.acquire(request("turning", List.of(TURNBACK_THROAT))).allowed());
    String platform = explain(manager, "platform", List.of(BRIDGE, TURNBACK_THROAT));
    assertTrue(platform.startsWith("false"), platform);
    assertTrue(queued(manager, "platform"), "前提：它在单线桥上排了队");

    String turning = explain(manager, "turning", List.of(TURNBACK_THROAT, BRIDGE));
    assertTrue(turning.startsWith("true"), platform + " || " + turning);
    assertFalse(queued(manager, "platform"), "等它的车退出队列，下次重新排到后面");
  }

  /** 排队的车等的是别的车：它排队是正当的，照旧挡住。 */
  @Test
  void aQueueOfATrainWaitingOnSomeoneElseStillBlocks() {
    SimpleOccupancyManager manager = manager();
    assertTrue(manager.acquire(request("other", List.of(TURNBACK_THROAT))).allowed());
    assertFalse(manager.canEnter(request("platform", List.of(BRIDGE, TURNBACK_THROAT))).allowed());

    assertFalse(manager.canEnter(request("turning", List.of(BRIDGE))).allowed());
    assertTrue(queued(manager, "platform"));
  }

  private static SimpleOccupancyManager manager() {
    return new SimpleOccupancyManager(
        (routeId, resource) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy());
  }

  /** 站台上的车经单线桥驶向咽喉（A→B），咽喉上的车折返出站反向过桥（B→A）。 */
  private static OccupancyRequest request(String train, List<OccupancyResource> resources) {
    CorridorDirection direction =
        "turning".equals(train) ? CorridorDirection.B_TO_A : CorridorDirection.A_TO_B;
    return new OccupancyRequest(
        train, Optional.empty(), Instant.now(), resources, Map.of(BRIDGE.key(), direction));
  }

  /** 判定结果与原因，断言失败时一并打印。 */
  static String explain(SimpleOccupancyManager manager, String train, List<OccupancyResource> r) {
    OccupancyDecision d = manager.canEnter(request(train, r));
    return d.allowed() + " " + d.reason() + " " + d.blockers();
  }

  private static boolean queued(SimpleOccupancyManager manager, String train) {
    return manager.snapshotQueues().stream()
        .flatMap(queue -> queue.entries().stream())
        .anyMatch(entry -> train.equals(entry.trainName()));
  }
}
