package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.OptionalInt;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.junit.jupiter.api.Test;

class RouteIndexResolverTest {

  /** 同站容错以及精确占位匹配都必须服从动态允许集合。 */
  @Test
  void restrictedDynamicStopRejectsExcludedTrackBeforeStationTolerance() {
    NodeId placeholder = NodeId.of("OP:S:DEST:2");
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("sparse"), List.of(NodeId.of("A"), placeholder), java.util.Optional.empty());
    var stop = RuntimeDispatchTestFixtures.dynamicStop(1, placeholder, "DYNAMIC:OP:S:DEST:[1,3,5]");
    assertEquals(
        -1,
        RouteIndexResolver.resolveCurrentIndexWithDynamic(
            route,
            List.of(
                RuntimeDispatchTestFixtures.routeStop(
                    0,
                    NodeId.of("A"),
                    org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType.PASS),
                stop),
            OptionalInt.of(0),
            placeholder));
    assertEquals(
        1,
        RouteIndexResolver.resolveCurrentIndexWithDynamic(
            route,
            List.of(
                RuntimeDispatchTestFixtures.routeStop(
                    0,
                    NodeId.of("A"),
                    org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType.PASS),
                stop),
            OptionalInt.of(0),
            NodeId.of("OP:S:DEST:3")));
  }

  @Test
  void resolveCurrentIndexFallsBackToStationKeyWhenTrackDiffers() {
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("r"),
            List.of(NodeId.of("A"), NodeId.of("SURN:S:PTK:1"), NodeId.of("B")),
            java.util.Optional.empty());

    int idx =
        RouteIndexResolver.resolveCurrentIndex(route, OptionalInt.of(0), NodeId.of("SURN:S:PTK:2"));

    assertEquals(1, idx);
  }

  @Test
  void resolveCurrentIndex_throatDoesNotMatchStationBody() {
    // Route 定义中只有站点本体，没有咽喉
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("r"),
            List.of(
                NodeId.of("SURC:S:CSB:1"), // index 0
                NodeId.of("SURC:S:JBS:2"), // index 1 - 站点本体
                NodeId.of("SURC:S:SPB:1")), // index 2
            java.util.Optional.empty());

    // 列车经过站咽喉 SURC:S:JBS:2:001（5 段格式），不应该匹配到站点本体（4 段）
    int idx =
        RouteIndexResolver.resolveCurrentIndex(
            route, OptionalInt.of(0), NodeId.of("SURC:S:JBS:2:001"));

    // 应该返回 -1，因为咽喉不在 route 定义中，且不应容错匹配到站点本体
    assertEquals(-1, idx);
  }

  @Test
  void resolveCurrentIndex_stationBodyMatchesDifferentTrack() {
    // Route 定义中有站点本体
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("r"),
            List.of(
                NodeId.of("SURC:S:CSB:1"), // index 0
                NodeId.of("SURC:S:JBS:2"), // index 1
                NodeId.of("SURC:S:SPB:1")), // index 2
            java.util.Optional.empty());

    // 列车到达 SURC:S:JBS:3（同站不同站台，都是 4 段），应该容错匹配
    int idx =
        RouteIndexResolver.resolveCurrentIndex(route, OptionalInt.of(0), NodeId.of("SURC:S:JBS:3"));

    // 应该返回 1（匹配到 SURC:S:JBS:2）
    assertEquals(1, idx);
  }

  @Test
  void resolveCurrentIndex_throatMatchesThroatDifferentTrack() {
    // Route 定义中有站咽喉
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("r"),
            List.of(
                NodeId.of("SURC:S:CSB:1"), // index 0
                NodeId.of("SURC:S:JBS:2:001"), // index 1 - 站咽喉
                NodeId.of("SURC:S:JBS:2"), // index 2 - 站点本体
                NodeId.of("SURC:S:SPB:1")), // index 3
            java.util.Optional.empty());

    // 列车经过同站不同股道的咽喉 SURC:S:JBS:3:001，应该容错匹配到咽喉（index 1）
    int idx =
        RouteIndexResolver.resolveCurrentIndex(
            route, OptionalInt.of(0), NodeId.of("SURC:S:JBS:3:001"));

    // 应该返回 1（匹配到同站的咽喉 SURC:S:JBS:2:001）
    assertEquals(1, idx);
  }

  @Test
  void resolveCurrentIndex_exactMatchTakesPrecedence() {
    // Route 定义中同时有咽喉和站点本体
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("r"),
            List.of(
                NodeId.of("SURC:S:JBS:2:001"), // index 0 - 咽喉
                NodeId.of("SURC:S:JBS:2")), // index 1 - 站点本体
            java.util.Optional.empty());

    // 精确匹配咽喉
    int idx1 =
        RouteIndexResolver.resolveCurrentIndex(
            route, OptionalInt.empty(), NodeId.of("SURC:S:JBS:2:001"));
    assertEquals(0, idx1);

    // 精确匹配站点本体
    int idx2 =
        RouteIndexResolver.resolveCurrentIndex(
            route, OptionalInt.empty(), NodeId.of("SURC:S:JBS:2"));
    assertEquals(1, idx2);
  }

  /** 车库咽喉折返：途经同车库别的股道咽喉不算到达终点咽喉，开到折返咽喉本身才算。 */
  @Test
  void stoppingThroatRequiresExactArrival() {
    NodeId station = NodeId.of("SURC:S:OFL:2");
    NodeId turnback = NodeId.of("SURC:D:OFL:6:001");
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("SURC:DS:DS-2F_Short"),
            List.of(station, turnback),
            java.util.Optional.empty());
    List<org.fetarute.fetaruteTCAddon.company.model.RouteStop> stops =
        List.of(
            RuntimeDispatchTestFixtures.routeStop(0, station, RouteStopPassType.STOP),
            RuntimeDispatchTestFixtures.routeStop(1, turnback, RouteStopPassType.TERMINATE));

    assertEquals(
        -1,
        RouteIndexResolver.resolveCurrentIndexWithDynamic(
            route, stops, OptionalInt.of(0), NodeId.of("SURC:D:OFL:2:001")));
    assertEquals(
        1,
        RouteIndexResolver.resolveCurrentIndexWithDynamic(
            route, stops, OptionalInt.of(0), turnback));
  }

  /** 途经（PASS）的咽喉照旧允许同站不同股道容错。 */
  @Test
  void passingThroatStillMatchesThroatOfAnotherTrack() {
    NodeId origin = NodeId.of("SURC:S:CSB:1");
    NodeId throat = NodeId.of("SURC:S:JBS:2:001");
    RouteDefinition route =
        new RouteDefinition(RouteId.of("r"), List.of(origin, throat), java.util.Optional.empty());
    List<org.fetarute.fetaruteTCAddon.company.model.RouteStop> stops =
        List.of(
            RuntimeDispatchTestFixtures.routeStop(0, origin, RouteStopPassType.STOP),
            RuntimeDispatchTestFixtures.routeStop(1, throat, RouteStopPassType.PASS));

    assertEquals(
        1,
        RouteIndexResolver.resolveCurrentIndexWithDynamic(
            route, stops, OptionalInt.of(0), NodeId.of("SURC:S:JBS:3:001")));
  }

  /** 从车库咽喉出发的交路：首站就是停车咽喉，途经同车库别的咽喉不能反复判"到达首站"、每个点都停一次站。 */
  @Test
  void passingOtherThroatsDoesNotReArriveAtStoppingThroatStart() {
    NodeId start = NodeId.of("SURC:D:OFL:6:001");
    NodeId next = NodeId.of("SURC:S:OFL:1");
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("SURC:DS:DS-2N_ShortD"), List.of(start, next), java.util.Optional.empty());
    List<org.fetarute.fetaruteTCAddon.company.model.RouteStop> stops =
        List.of(
            RuntimeDispatchTestFixtures.routeStop(0, start, RouteStopPassType.STOP),
            RuntimeDispatchTestFixtures.routeStop(1, next, RouteStopPassType.STOP));

    assertEquals(
        -1,
        RouteIndexResolver.resolveCurrentIndexWithDynamic(
            route, stops, OptionalInt.of(0), NodeId.of("SURC:D:OFL:2:002")));
  }
}
