package org.fetarute.fetaruteTCAddon.interlink;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 进程内的网关：若干个实例挂在同一个 {@link Hub} 上互发消息，供测试与协议演练。真正的传输（共享数据库、WebSocket）实现同一个接口。
 *
 * <p>快照经编码再解码后才交给对端，与跨进程时一样检查格式版本。
 */
public final class LoopbackInterlinkGateway implements InterlinkGateway {

  private static final int MAX_REQUESTS = 4096;

  private record Key(String destination, String id) {}

  /** 绑定连接代次，不持有已关闭网关的回调。完成后只保留快照摘要和应答。 */
  private static final class Lease {
    final String sourceId;
    final Object source;
    final Object destination;
    final BoundaryRequest request;
    final CompletableFuture<BoundaryGrant> answer = new CompletableFuture<>();
    final CompletableFuture<HandoffAck> receipt = new CompletableFuture<>();
    Optional<Instant> expiry = Optional.empty();
    boolean released;
    boolean resolved;
    String fingerprint;

    Lease(LoopbackInterlinkGateway from, LoopbackInterlinkGateway to, BoundaryRequest request) {
      this.sourceId = from.serverId;
      this.source = from.session;
      this.destination = to.session;
      this.request = request;
    }

    /** 已送达回调的快照必须等明确应答并释放，过期或断线都不能当作尚未生成列车。 */
    boolean holds(Hub hub) {
      if (fingerprint != null) {
        return !resolved || !released;
      }
      var from = hub.members.get(sourceId);
      var to = hub.members.get(request.toServer());
      return from != null && to != null && valid(from, to);
    }

    boolean valid(LoopbackInterlinkGateway from, LoopbackInterlinkGateway to) {
      return !released
          && source == from.session
          && destination == to.session
          && from.connected()
          && to.connected()
          && (fingerprint != null || expiry.isEmpty() || Instant.now().isBefore(expiry.get()));
    }
  }

  /** 同一轮演练跨连接保留幂等记录。达到上限拒绝新请求，绝不淘汰旧记录后重新交车。 */
  public static final class Hub {
    private final Map<String, LoopbackInterlinkGateway> members = new ConcurrentHashMap<>();
    private final Map<Key, Lease> requests = new HashMap<>();
    private final Map<Key, Lease> grants = new HashMap<>();
    private final Map<Key, Lease> deliveries = new HashMap<>();
    // 按全局车号跨目标服串行化，换消息 ID 不会绕过正在办理的移交。
    private final Map<String, Lease> active = new HashMap<>();
    private final Map<String, String> owners = new HashMap<>();

    private synchronized void connect(LoopbackInterlinkGateway gateway) {
      members.put(gateway.serverId, gateway);
    }

    private synchronized void disconnect(LoopbackInterlinkGateway gateway) {
      members.remove(gateway.serverId, gateway);
    }
  }

  private final Object session = new Object();
  private final Hub hub;
  private final String serverId;
  private volatile Function<TrainHandoff, HandoffAck> handoffReceiver;
  private volatile Function<BoundaryRequest, Reservation> boundaryResponder;

  /** 接收端已预留、尚未对外发布的授权。仅登记失败时按原件撤销，不得用来清理已交车的占用。 */
  public record Reservation(BoundaryGrant grant, Runnable rollback) {
    public Reservation {
      java.util.Objects.requireNonNull(grant);
      java.util.Objects.requireNonNull(rollback);
    }
  }

  public LoopbackInterlinkGateway(Hub hub, String serverId) {
    this.hub = java.util.Objects.requireNonNull(hub, "hub");
    this.serverId = java.util.Objects.requireNonNull(serverId, "serverId");
    if (serverId.isBlank()) {
      throw new IllegalArgumentException("serverId");
    }
    hub.connect(this);
  }

  @Override
  public String serverId() {
    return serverId;
  }

  private boolean connected() {
    return hub.members.get(serverId) == this;
  }

  /** 先登记再调用响应方，重试只获得结果副本，回调和完成通知均在锁外执行。 */
  @Override
  public CompletableFuture<BoundaryGrant> requestBoundary(BoundaryRequest request) {
    var peer = hub.members.get(request.toServer());
    var responder = peer == null ? null : peer.boundaryResponder;
    String id = request.requestId();
    if (responder == null
        || peer == this
        || id.isBlank()
        || request.trainUid().isBlank()
        || request.boundary().remoteServerId().filter(request.toServer()::equals).isEmpty()
        || request.boundary().remoteNodeId().isBlank()
        || request.boundary().localNodeId().isBlank()) {
      return CompletableFuture.completedFuture(BoundaryGrant.denied(id, "invalid-boundary"));
    }
    Lease lease;
    synchronized (hub) {
      var key = new Key(request.toServer(), id);
      var old = hub.requests.get(key);
      if (old != null) {
        return old.valid(this, peer)
                && old.request.equals(request)
                && (old.expiry.isEmpty() || hub.active.get(request.trainUid()) == old)
            ? old.answer.copy()
            : CompletableFuture.completedFuture(BoundaryGrant.denied(id, "stale-request"));
      }
      if (!connected() || !peer.connected() || hub.requests.size() >= MAX_REQUESTS) {
        return CompletableFuture.completedFuture(BoundaryGrant.denied(id, "unavailable"));
      }
      var active = hub.active.get(request.trainUid());
      if ((active != null && active.holds(hub))
          || !serverId.equals(hub.owners.getOrDefault(request.trainUid(), serverId))) {
        return CompletableFuture.completedFuture(BoundaryGrant.denied(id, "train-owned"));
      }
      lease = new Lease(this, peer, request);
      hub.active.put(request.trainUid(), lease);
      hub.requests.put(key, lease);
    }
    BoundaryGrant result;
    try {
      var reservation = responder.apply(request);
      result = register(lease, peer, reservation.grant());
      if (reservation.grant().granted() && !result.granted()) {
        // 尚未交车的登记失败是确定结果，锁外补偿；应答丢失、交车超时不走这条路径。
        reservation.rollback().run();
      }
    } catch (RuntimeException error) {
      result = BoundaryGrant.denied(id, "responder-failed");
    }
    if (!result.granted()) {
      synchronized (hub) {
        hub.active.remove(request.trainUid(), lease);
      }
    }
    lease.answer.complete(result);
    return lease.answer.copy();
  }

  private BoundaryGrant register(Lease lease, LoopbackInterlinkGateway peer, BoundaryGrant grant) {
    String id = lease.request.requestId();
    if (grant == null || !grant.requestId().equals(id)) {
      return BoundaryGrant.denied(id, "invalid-response");
    }
    if (!grant.granted()) {
      return BoundaryGrant.denied(id, grant.reason());
    }
    synchronized (hub) {
      lease.expiry = grant.expiresAt();
      if (hub.active.get(lease.request.trainUid()) != lease
          || !lease.valid(this, peer)
          || grant.grantId().filter(value -> !value.isBlank()).isEmpty()
          || hub.grants.putIfAbsent(new Key(peer.serverId, grant.grantId().get()), lease) != null) {
        return BoundaryGrant.denied(id, "invalid-grant");
      }
      return grant;
    }
  }

  @Override
  public void releaseBoundary(String toServer, String grantId) {
    synchronized (hub) {
      var lease = hub.grants.get(new Key(toServer, grantId));
      if (lease != null && lease.source == session && connected()) {
        lease.released = true;
        if (lease.fingerprint == null || lease.resolved) {
          hub.active.remove(lease.request.trainUid(), lease);
        }
      }
    }
  }

  @Override
  public CompletableFuture<HandoffAck> sendHandoff(TrainHandoff handoff) {
    var peer = hub.members.get(handoff.toServer());
    var receiver = peer == null ? null : peer.handoffReceiver;
    String id = handoff.handoffId();
    var denied = new HandoffAck(id, false, "invalid-handoff");
    if (receiver == null || id.isBlank() || !serverId.equals(handoff.fromServer())) {
      return CompletableFuture.completedFuture(denied);
    }
    String encoded;
    try {
      encoded = TrainHandoffCodec.encode(handoff);
    } catch (IllegalArgumentException invalid) {
      return CompletableFuture.completedFuture(denied);
    }
    String digest = fingerprint(encoded);
    Lease lease;
    synchronized (hub) {
      lease = hub.grants.get(new Key(peer.serverId, handoff.grantId()));
      if (lease == null
          || hub.active.get(handoff.trainUid()) != lease
          || !lease.valid(this, peer)
          || !lease.request.trainUid().equals(handoff.trainUid())
          || !lease.request.boundary().remoteNodeId().equals(handoff.boundaryNodeId())) {
        return CompletableFuture.completedFuture(denied);
      }
      if (lease.fingerprint != null) {
        return lease.fingerprint.equals(digest)
            ? lease.receipt.copy()
            : CompletableFuture.completedFuture(denied);
      }
      if (hub.deliveries.putIfAbsent(new Key(peer.serverId, id), lease) != null) {
        return CompletableFuture.completedFuture(denied);
      }
      lease.fingerprint = digest;
    }
    HandoffAck ack;
    try {
      var reply =
          TrainHandoffCodec.decode(encoded)
              .map(receiver)
              .filter(value -> value.handoffId().equals(id));
      if (reply.isPresent()) {
        ack = reply.get();
        synchronized (hub) {
          lease.resolved = true;
          if (ack.accepted()) {
            hub.owners.put(handoff.trainUid(), peer.serverId);
          }
          if (lease.released) {
            hub.active.remove(handoff.trainUid(), lease);
          }
        }
      } else {
        ack = denied;
      }
    } catch (RuntimeException error) {
      // 可能已经生成列车。异常或确认不匹配时保持车号锁定，禁止用新申请重试。
      ack = new HandoffAck(id, false, "receiver-failed");
    }
    lease.receipt.complete(ack);
    return lease.receipt.copy();
  }

  /** 对协议原文做摘要，区分相同 ID 下被替换的班次或编组，避免长期保留整车配置。 */
  private static String fingerprint(String encoded) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(encoded.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  @Override
  public void onHandoff(Function<TrainHandoff, HandoffAck> receiver) {
    this.handoffReceiver = receiver;
  }

  @Override
  public void onBoundaryRequest(Function<BoundaryRequest, BoundaryGrant> responder) {
    this.boundaryResponder =
        responder == null ? null : request -> new Reservation(responder.apply(request), () -> {});
  }

  /** 进程内演练使用带撤销动作的预约。相同请求重试复用原答复，撤销也只执行一次。 */
  public void onBoundaryReservation(Function<BoundaryRequest, Reservation> responder) {
    this.boundaryResponder = java.util.Objects.requireNonNull(responder);
  }

  @Override
  public PeerStatus peerStatus(String other) {
    return connected() && hub.members.containsKey(other) ? PeerStatus.ONLINE : PeerStatus.OFFLINE;
  }

  @Override
  public void close() {
    hub.disconnect(this);
  }
}
