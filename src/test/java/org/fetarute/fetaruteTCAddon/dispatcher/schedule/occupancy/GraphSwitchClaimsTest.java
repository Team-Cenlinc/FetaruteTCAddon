package org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.GraphSwitchScope;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

/** 换一个世界的图时，别的世界的车不该挡路，判不清的要挡。 */
class GraphSwitchClaimsTest {

  private static final NodeId HERE_A = NodeId.of("SURN:S:AAA:1");
  private static final NodeId HERE_B = NodeId.of("SURN:S:BBB:1");
  private static final NodeId THERE = NodeId.of("SURC:S:HHU:1");
  private static final NodeId THERE_SWITCH = NodeId.of("SWITCHER:Towny:502:74:996");

  private static final GraphSwitchScope WORLD =
      new GraphSwitchScope(Set.of(HERE_A, HERE_B), Set.of(EdgeId.undirected(HERE_A, HERE_B)), true);

  private static OccupancyClaim claim(String train, OccupancyResource resource) {
    return new OccupancyClaim(
        resource, train, Optional.empty(), Instant.EPOCH, Duration.ZERO, Optional.empty());
  }

  /** 别的世界的车占着节点、区间和道岔：不挡这个世界换图。 */
  @Test
  void aTrainInAnotherWorldDoesNotBlock() {
    List<OccupancyClaim> claims =
        List.of(
            claim("SURC-DS-LW-3193", OccupancyResource.forNode(THERE)),
            claim("SURC-DS-LW-3193", OccupancyResource.forNode(THERE_SWITCH)),
            claim(
                "SURC-DS-LW-3193",
                OccupancyResource.forEdge(EdgeId.undirected(THERE, THERE_SWITCH))),
            claim(
                "SURC-DS-LW-3193",
                OccupancyResource.forConflict("switcher:" + THERE_SWITCH.value())));

    assertEquals(Optional.empty(), GraphSwitchClaims.blockingTrain(claims, WORLD));
  }

  @Test
  void aTrainOnThisWorldsNodeBlocks() {
    assertEquals(
        Optional.of("t1"),
        GraphSwitchClaims.blockingTrain(
            List.of(claim("t1", OccupancyResource.forNode(HERE_A))), WORLD));
  }

  @Test
  void aTrainOnThisWorldsEdgeBlocksWhicheverWayTheEdgeIsWritten() {
    assertEquals(
        Optional.of("t1"),
        GraphSwitchClaims.blockingTrain(
            List.of(claim("t1", OccupancyResource.forEdge(new EdgeId(HERE_B, HERE_A)))), WORLD));
  }

  /** 跨世界开过来的车：车还在别的世界，授权窗口已经伸进这个世界。 */
  @Test
  void aTrainWithOneFootInThisWorldBlocks() {
    assertEquals(
        Optional.of("t1"),
        GraphSwitchClaims.blockingTrain(
            List.of(
                claim("t1", OccupancyResource.forNode(THERE)),
                claim("t1", OccupancyResource.forNode(HERE_A))),
            WORLD));
  }

  /** 只占着冲突资源：看不出属于哪个世界，要挡。 */
  @Test
  void aTrainHoldingOnlyConflictsBlocks() {
    assertEquals(
        Optional.of("t1"),
        GraphSwitchClaims.blockingTrain(
            List.of(claim("t1", OccupancyResource.forConflict("interlocking:zone-1"))), WORLD));
  }

  /** 旧图的范围读不全：无法判断，有占用就挡。 */
  @Test
  void anIncompleteScopeBlocksOnAnyClaim() {
    GraphSwitchScope unknown = new GraphSwitchScope(Set.of(HERE_A), Set.of(), false);

    assertEquals(
        Optional.of("t1"),
        GraphSwitchClaims.blockingTrain(
            List.of(claim("t1", OccupancyResource.forNode(THERE))), unknown));
  }

  @Test
  void noClaimsNeverBlock() {
    assertEquals(Optional.empty(), GraphSwitchClaims.blockingTrain(List.of(), WORLD));
    assertEquals(
        Optional.empty(),
        GraphSwitchClaims.blockingTrain(
            List.of(), new GraphSwitchScope(Set.of(), Set.of(), false)));
  }

  /** 报出来的车是确定的，日志不跟着集合顺序变。 */
  @Test
  void theReportedTrainIsDeterministic() {
    assertEquals(
        Optional.of("a-train"),
        GraphSwitchClaims.blockingTrain(
            List.of(
                claim("z-train", OccupancyResource.forNode(HERE_A)),
                claim("other-world", OccupancyResource.forNode(THERE)),
                claim("a-train", OccupancyResource.forNode(HERE_B))),
            WORLD));
  }
}
