package org.fetarute.fetaruteTCAddon.interlink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("跨服接口")
class InterlinkTest {

  private static TrainHandoff handoff(String to) {
    return new TrainHandoff(
        "h-1",
        "east",
        to,
        "g-1",
        "uid-42",
        "OP-L1-A01-0042",
        "OP:S:BBB:1",
        "members:\n- type: minecart\n",
        Optional.of(UUID.randomUUID()),
        3,
        Optional.of(
            new TrainHandoff.Timetable(UUID.randomUUID(), "1023", LocalDate.of(2026, 10, 3), 45)),
        Optional.of(new TrainHandoff.Driver(UUID.randomUUID(), 0, "ATO")),
        12.5,
        Instant.parse("2026-10-03T08:00:00Z"));
  }

  @Test
  @DisplayName("整车快照：编码再解码原样还原；版本不认识或缺字段一律拒收")
  void codec() {
    TrainHandoff original = handoff("west");
    String json = TrainHandoffCodec.encode(original);
    assertEquals(Optional.of(original), TrainHandoffCodec.decode(json));
    assertTrue(
        TrainHandoffCodec.decode(json.replace("\"formatVersion\":1", "\"formatVersion\":2"))
            .isEmpty());
    assertTrue(TrainHandoffCodec.decode(json.replace("\"trainUid\"", "\"other\"")).isEmpty());
    assertTrue(TrainHandoffCodec.decode("not json").isEmpty());
    assertTrue(TrainHandoffCodec.decode("").isEmpty());
  }

  @Test
  @DisplayName("未配置跨服：一律拒绝，对端离线")
  void noop() {
    NoopInterlinkGateway gateway = new NoopInterlinkGateway("east");
    var grant =
        gateway
            .requestBoundary(
                new InterlinkGateway.BoundaryRequest(
                    "r-1",
                    "west",
                    new RailBoundaryLink("OP:S:AAA:1", Optional.of("west"), "OP:S:BBB:1"),
                    "uid-42",
                    "T",
                    Instant.EPOCH))
            .join();
    assertFalse(grant.granted());
    assertFalse(gateway.sendHandoff(handoff("west")).join().accepted());
    assertEquals(InterlinkGateway.PeerStatus.OFFLINE, gateway.peerStatus("west"));
  }

  @Test
  @DisplayName("进程内回环：对端在线才授予，快照经编解码送达")
  void loopback() {
    LoopbackInterlinkGateway.Hub hub = new LoopbackInterlinkGateway.Hub();
    LoopbackInterlinkGateway east = new LoopbackInterlinkGateway(hub, "east");
    var request =
        new InterlinkGateway.BoundaryRequest(
            "r-1",
            "west",
            new RailBoundaryLink("OP:S:AAA:1", Optional.of("west"), "OP:S:BBB:1"),
            "uid-42",
            "T",
            Instant.EPOCH);
    assertFalse(east.requestBoundary(request).join().granted(), "对端不在线时拒绝");

    LoopbackInterlinkGateway west = new LoopbackInterlinkGateway(hub, "west");
    List<TrainHandoff> received = new ArrayList<>();
    west.onBoundaryRequest(
        req ->
            new InterlinkGateway.BoundaryGrant(
                req.requestId(), true, Optional.of("g-1"), "", Optional.empty()));
    west.onHandoff(
        h -> {
          received.add(h);
          return new InterlinkGateway.HandoffAck(h.handoffId(), true, "");
        });
    var train = handoff("west");
    assertFalse(east.sendHandoff(train).join().accepted());
    var grant = east.requestBoundary(request).join();
    assertTrue(grant.granted());
    assertEquals(grant, east.requestBoundary(request).join());
    assertTrue(east.sendHandoff(train).join().accepted());
    assertTrue(east.sendHandoff(train).join().accepted());
    assertFalse(east.sendHandoff(handoff("west")).join().accepted());
    assertEquals(1, received.size());
    east.releaseBoundary("west", "g-1");
    assertFalse(east.sendHandoff(train).join().accepted());
    assertFalse(east.requestBoundary(request).join().granted());
    assertEquals(List.of(handoff("west")).get(0).trainUid(), received.get(0).trainUid());
    assertEquals(InterlinkGateway.PeerStatus.ONLINE, east.peerStatus("west"));
    west.close();
    assertEquals(InterlinkGateway.PeerStatus.OFFLINE, east.peerStatus("west"));
  }

  private static InterlinkGateway.BoundaryRequest request(String id, String uid, String node) {
    return new InterlinkGateway.BoundaryRequest(
        id,
        "west",
        new RailBoundaryLink("OP:S:AAA:1", Optional.of("west"), node),
        uid,
        "T",
        Instant.EPOCH);
  }

  @Test
  @DisplayName("并发申请使用不同消息 ID 仍只有一份授权，同一快照并发重试也只接车一次")
  void concurrentTransfer() throws Exception {
    var hub = new LoopbackInterlinkGateway.Hub();
    var train = handoff("west");
    var approvals = new java.util.concurrent.atomic.AtomicInteger();
    var deliveries = new java.util.concurrent.atomic.AtomicInteger();
    var east = new LoopbackInterlinkGateway(hub, "east");
    var west = new LoopbackInterlinkGateway(hub, "west");
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(16)) {
      west.onBoundaryRequest(
          r -> {
            approvals.incrementAndGet();
            return new InterlinkGateway.BoundaryGrant(
                r.requestId(), true, Optional.of(train.grantId()), "", Optional.empty());
          });
      west.onHandoff(
          h -> {
            deliveries.incrementAndGet();
            return new InterlinkGateway.HandoffAck(h.handoffId(), true, "ok");
          });
      List<java.util.concurrent.Callable<Boolean>> requests = new ArrayList<>();
      List<java.util.concurrent.Callable<Boolean>> retries = new ArrayList<>();
      for (int i = 0; i < 512; i++) {
        var claim = request(Integer.toString(i), train.trainUid(), train.boundaryNodeId());
        requests.add(() -> east.requestBoundary(claim).join().granted());
        retries.add(() -> east.sendHandoff(train).join().accepted());
      }
      int grants = 0;
      for (var result : pool.invokeAll(requests)) {
        if (result.get()) {
          grants++;
        }
      }
      assertEquals(1, grants);
      assertEquals(1, approvals.get());
      for (var result : pool.invokeAll(retries)) {
        assertTrue(result.get());
      }
      assertEquals(1, deliveries.get());
    }
  }

  @Test
  @DisplayName("授权限定连接代次、目标节点和列车，过期或重连拒绝旧快照")
  void leaseScope() {
    var train = handoff("west");
    for (var req :
        List.of(
            request("expired", train.trainUid(), train.boundaryNodeId()),
            request("other", "uid-2", train.boundaryNodeId()),
            request("node", train.trainUid(), "OP:S:BBB:2"),
            request("active", train.trainUid(), train.boundaryNodeId()))) {
      var hub = new LoopbackInterlinkGateway.Hub();
      var east = new LoopbackInterlinkGateway(hub, "east");
      var west = new LoopbackInterlinkGateway(hub, "west");
      var other = new LoopbackInterlinkGateway(hub, "other");
      west.onBoundaryRequest(
          r ->
              new InterlinkGateway.BoundaryGrant(
                  r.requestId(),
                  true,
                  Optional.of("g-1"),
                  "",
                  r.requestId().equals("expired") ? Optional.of(Instant.EPOCH) : Optional.empty()));
      west.onHandoff(
          h -> {
            throw new AssertionError("不能接车");
          });
      assertEquals(!req.requestId().equals("expired"), east.requestBoundary(req).join().granted());
      assertFalse(other.sendHandoff(train).join().accepted());
      assertFalse(
          east.requestBoundary(request(req.requestId(), "different", train.boundaryNodeId()))
              .join()
              .granted());
      if (!req.requestId().equals("active")) {
        assertFalse(east.sendHandoff(train).join().accepted());
      }
      var replacement = new LoopbackInterlinkGateway(hub, "east");
      assertFalse(east.sendHandoff(train).join().accepted());
      assertFalse(replacement.sendHandoff(train).join().accepted());
      assertFalse(replacement.requestBoundary(req).join().granted());
    }
  }

  @Test
  @DisplayName("回调期间重发共享一次结果，错误确认和异常不会触发再次接车")
  void singleDelivery() {
    for (String mode : List.of("success", "exception", "wrong-id")) {
      var hub = new LoopbackInterlinkGateway.Hub();
      var east = new LoopbackInterlinkGateway(hub, "east");
      var west = new LoopbackInterlinkGateway(hub, "west");
      var train = handoff("west");
      var req = request("r", train.trainUid(), train.boundaryNodeId());
      var attempts = new java.util.concurrent.atomic.AtomicInteger();
      west.onBoundaryRequest(
          r -> {
            assertEquals(1, attempts.incrementAndGet());
            return new InterlinkGateway.BoundaryGrant(
                r.requestId(), true, Optional.of(train.grantId()), "", Optional.empty());
          });
      var retries =
          new ArrayList<java.util.concurrent.CompletableFuture<InterlinkGateway.HandoffAck>>();
      west.onHandoff(
          h -> {
            assertTrue(retries.isEmpty());
            retries.add(east.sendHandoff(h));
            assertFalse(retries.getFirst().isDone());
            if (mode.equals("exception")) {
              throw new IllegalStateException("接车状态未知");
            }
            return new InterlinkGateway.HandoffAck(
                mode.equals("success") ? h.handoffId() : "wrong", true, "");
          });
      assertTrue(east.requestBoundary(req).join().granted());
      assertTrue(east.requestBoundary(req).join().granted());
      var ack = east.sendHandoff(train).join();
      assertEquals(mode.equals("success"), ack.accepted());
      assertEquals(ack, retries.getFirst().join());
      assertEquals(ack, east.sendHandoff(train).join());
    }
  }

  @Test
  @DisplayName("同一车号先锁申请，接车期间提前释放也不允许另一目标服抢车，成功后只能由接收服发起下一跳")
  void oneTransferPerTrainAcrossRequestsAndPeers() {
    var hub = new LoopbackInterlinkGateway.Hub();
    var east = new LoopbackInterlinkGateway(hub, "east");
    var west = new LoopbackInterlinkGateway(hub, "west");
    var north = new LoopbackInterlinkGateway(hub, "north");
    var train = handoff("west");
    var first = request("1", train.trainUid(), train.boundaryNodeId());
    var duplicate = request("2", train.trainUid(), train.boundaryNodeId());
    var onward =
        new InterlinkGateway.BoundaryRequest(
            "3",
            "north",
            new RailBoundaryLink("B", Optional.of("north"), "C"),
            train.trainUid(),
            "T",
            Instant.EPOCH);
    west.onBoundaryRequest(
        r -> {
          assertEquals("1", r.requestId());
          assertFalse(east.requestBoundary(duplicate).join().granted());
          return new InterlinkGateway.BoundaryGrant(
              r.requestId(), true, Optional.of(train.grantId()), "", Optional.empty());
        });
    north.onBoundaryRequest(
        r ->
            new InterlinkGateway.BoundaryGrant(
                r.requestId(), true, Optional.of("north-grant"), "", Optional.empty()));
    west.onHandoff(
        h -> {
          east.releaseBoundary("west", train.grantId());
          assertFalse(east.requestBoundary(onward).join().granted());
          return new InterlinkGateway.HandoffAck(h.handoffId(), true, "");
        });
    assertTrue(east.requestBoundary(first).join().granted());
    assertFalse(east.requestBoundary(duplicate).join().granted());
    assertFalse(east.requestBoundary(onward).join().granted());
    assertTrue(east.sendHandoff(train).join().accepted());
    assertFalse(east.requestBoundary(duplicate).join().granted());
    assertFalse(east.requestBoundary(onward).join().granted());
    assertTrue(west.requestBoundary(onward).join().granted());
  }

  @Test
  @DisplayName("未移交的释放和明确拒绝允许重新申请，结果未知则保持锁定")
  void abandonedOrUncertainTransfer() {
    for (String mode : List.of("abandon", "denied", "uncertain")) {
      var hub = new LoopbackInterlinkGateway.Hub();
      var east = new LoopbackInterlinkGateway(hub, "east");
      var west = new LoopbackInterlinkGateway(hub, "west");
      var train = handoff("west");
      west.onBoundaryRequest(
          r ->
              new InterlinkGateway.BoundaryGrant(
                  r.requestId(), true, Optional.of("g-" + r.requestId()), "", Optional.empty()));
      west.onHandoff(
          h ->
              new InterlinkGateway.HandoffAck(
                  mode.equals("uncertain") ? "wrong" : h.handoffId(), false, ""));
      assertTrue(
          east.requestBoundary(request("1", train.trainUid(), train.boundaryNodeId()))
              .join()
              .granted());
      if (!mode.equals("abandon")) {
        assertFalse(east.sendHandoff(train).join().accepted());
      }
      east.releaseBoundary("west", train.grantId());
      assertEquals(
          !mode.equals("uncertain"),
          east.requestBoundary(request("2", train.trainUid(), train.boundaryNodeId()))
              .join()
              .granted());
    }
  }

  @Test
  @DisplayName("边界与服务器 ID")
  void boundaryAndIdentity() {
    assertFalse(
        new RailBoundaryLink("PORTAL:a:1:2:3", Optional.empty(), "PORTAL:b:1:2:3").remote());
    assertFalse(new RailBoundaryLink("A", Optional.of(" "), "B").remote(), "空白服务器 ID 视为本服");
    assertTrue(new RailBoundaryLink("A", Optional.of("west"), "B").remote());
    ServerIdentity.configure("  east ");
    assertEquals(Optional.of("east"), ServerIdentity.id());
    ServerIdentity.configure("");
    assertTrue(ServerIdentity.id().isEmpty());
  }
}
