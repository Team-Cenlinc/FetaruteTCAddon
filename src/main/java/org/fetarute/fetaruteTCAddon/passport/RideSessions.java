package org.fetarute.fetaruteTCAddon.passport;

import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.PlatformResolution;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;

/** 主线程的乘车会话。一次发车只能消费一次，抵达后保留每名乘客的旅程标识，直到下车或交路变更。 */
final class RideSessions {
  private final Map<String, Session> trains = new HashMap<>();

  private record Session(
      StationStopEvent stop,
      Optional<String> variant,
      boolean moving,
      Map<UUID, UUID> riders,
      Map<Integer, NodeId> platforms) {
    boolean sameRoute(StationStopEvent next) {
      return stop.routeUuid().equals(next.routeUuid()) && stop.routeKey().equals(next.routeKey());
    }
  }

  record Completed(
      StationStopEvent departure,
      Optional<String> variant,
      long seconds,
      Map<UUID, UUID> riders,
      Map<Integer, NodeId> platforms) {
    Completed {
      riders = Map.copyOf(riders);
      platforms = Map.copyOf(platforms);
    }
  }

  void depart(
      StationStopEvent stop,
      Optional<String> variant,
      java.util.Set<UUID> passengers,
      Map<Integer, NodeId> selected) {
    String key = key(stop.trainName());
    Session previous = trains.get(key);
    boolean continuing =
        previous != null
            && previous.sameRoute(stop)
            && previous.stop.stopIndex() == stop.stopIndex()
            && previous.variant.equals(variant);
    if (continuing && previous.moving) {
      return;
    }
    Map<UUID, UUID> riders = new HashMap<>();
    for (UUID id : passengers) {
      UUID ride = continuing ? previous.riders.get(id) : null;
      riders.put(id, ride == null ? UUID.randomUUID() : ride);
    }
    if (riders.isEmpty()) {
      trains.remove(key);
    } else {
      trains.put(key, new Session(stop, variant, true, riders, new HashMap<>(selected)));
    }
  }

  Optional<Completed> arrive(StationStopEvent stop, java.util.Set<UUID> passengers) {
    String key = key(stop.trainName());
    Session session = trains.get(key);
    if (session == null || !session.moving) {
      return Optional.empty();
    }
    if (!session.sameRoute(stop)) {
      trains.remove(key);
      return Optional.empty();
    }
    if (stop.stopIndex() <= session.stop.stopIndex() || !stop.at().isAfter(session.stop.at())) {
      return Optional.empty();
    }
    session.riders.keySet().retainAll(passengers);
    if (session.riders.isEmpty()) {
      trains.remove(key);
      return Optional.empty();
    }
    trains.put(key, new Session(stop, session.variant, false, session.riders, Map.of()));
    return Optional.of(
        new Completed(
            session.stop,
            session.variant,
            Duration.between(session.stop.at(), stop.at()).toSeconds(),
            session.riders,
            session.platforms));
  }

  /** 选台与改选只影响同一交路的在途区间。到站时覆盖可能已被调度清理，必须先记住途经股道。 */
  void resolved(PlatformResolution platform) {
    Session session = trains.get(key(platform.trainName()));
    if (session != null
        && session.moving
        && session.stop.routeKey().equals(platform.routeKey())
        && platform.stopIndex() > session.stop.stopIndex()) {
      session.platforms.put(platform.stopIndex(), platform.node());
    }
  }

  /** 越站时实测股道优先于预选结果，既不结束乘车区间，也不把通过站加入到访图鉴。 */
  void passed(StationStopEvent event) {
    Session session = trains.get(key(event.trainName()));
    if (session != null
        && session.moving
        && session.sameRoute(event)
        && event.stopIndex() > session.stop.stopIndex()) {
      session.platforms.put(event.stopIndex(), NodeId.of(event.nodeId()));
    }
  }

  void release(String train) {
    trains.remove(key(train));
  }

  /** 换座事件在下一刻确认实际座位，同车换座不中断行程。 */
  void leaveExcept(UUID player, Optional<String> seated) {
    trains.forEach(
        (train, session) -> {
          if (seated.map(RideSessions::key).filter(train::equals).isEmpty()) {
            session.riders.remove(player);
          }
        });
    trains.values().removeIf(session -> session.riders.isEmpty());
  }

  private static String key(String train) {
    return train.toLowerCase(Locale.ROOT);
  }
}
