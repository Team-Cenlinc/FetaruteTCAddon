package org.fetarute.fetaruteTCAddon.passport;

import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;

/** 主线程的乘车会话。一次发车只能消费一次，抵达后保留同车连续站数，直到下车或交路变更。 */
final class RideSessions {
  private final Map<String, Session> trains = new HashMap<>();

  private record Session(
      StationStopEvent stop, Optional<String> variant, boolean moving, Map<UUID, Long> riders) {
    boolean sameRoute(StationStopEvent next) {
      return stop.routeUuid().equals(next.routeUuid()) && stop.routeKey().equals(next.routeKey());
    }
  }

  record Completed(
      StationStopEvent departure, Optional<String> variant, long seconds, Map<UUID, Long> riders) {
    Completed {
      riders = Map.copyOf(riders);
    }
  }

  void depart(StationStopEvent stop, Optional<String> variant, java.util.Set<UUID> passengers) {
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
    Map<UUID, Long> riders = new HashMap<>();
    for (UUID id : passengers) {
      riders.put(id, continuing ? previous.riders.getOrDefault(id, 0L) : 0L);
    }
    if (riders.isEmpty()) {
      trains.remove(key);
    } else {
      trains.put(key, new Session(stop, variant, true, riders));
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
    session.riders.replaceAll((id, count) -> count + 1);
    trains.put(key, new Session(stop, session.variant, false, session.riders));
    return Optional.of(
        new Completed(
            session.stop,
            session.variant,
            Duration.between(session.stop.at(), stop.at()).toSeconds(),
            session.riders));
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
