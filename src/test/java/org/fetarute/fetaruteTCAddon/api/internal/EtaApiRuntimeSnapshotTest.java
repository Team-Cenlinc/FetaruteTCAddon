package org.fetarute.fetaruteTCAddon.api.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.EtaService;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.runtime.TrainRuntimeSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.junit.jupiter.api.Test;

/** 自动点保留给内部精确 ETA；对外诊断不能暴露 Graph API 中不存在的节点。 */
class EtaApiRuntimeSnapshotTest {
  @Test
  void anonymousProgressIsHiddenWithoutChangingTheInternalSnapshot() {
    NodeId auto = NodeId.of("AUTO:world:10:64:0");
    TrainRuntimeSnapshot snapshot = snapshot(Optional.of(auto), Optional.of(auto));
    EtaService service = mock(EtaService.class);
    when(service.getRuntimeSnapshot("T")).thenReturn(Optional.of(snapshot));

    var external = new EtaApiImpl(service).getRuntimeSnapshot("T").orElseThrow();

    assertTrue(external.currentNode().isEmpty());
    assertTrue(external.lastPassedNode().isEmpty());
    assertEquals(Optional.of(auto), snapshot.lastPassedNodeId());
    assertEquals(2, external.routeIndex());
  }

  @Test
  void namedNodesAndMissingProgressKeepTheirOriginalMeaning() {
    NodeId station = NodeId.of("OP:S:A:1");
    EtaService service = mock(EtaService.class);
    when(service.getRuntimeSnapshot("T"))
        .thenReturn(Optional.of(snapshot(Optional.of(station), Optional.empty())));

    var external = new EtaApiImpl(service).getRuntimeSnapshot("T").orElseThrow();

    assertEquals(Optional.of(station.value()), external.currentNode());
    assertTrue(external.lastPassedNode().isEmpty());
  }

  private static TrainRuntimeSnapshot snapshot(Optional<NodeId> current, Optional<NodeId> last) {
    return new TrainRuntimeSnapshot(
        1,
        Instant.EPOCH,
        UUID.randomUUID(),
        UUID.randomUUID(),
        RouteId.of("OP:L:R"),
        2,
        current,
        last,
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }
}
