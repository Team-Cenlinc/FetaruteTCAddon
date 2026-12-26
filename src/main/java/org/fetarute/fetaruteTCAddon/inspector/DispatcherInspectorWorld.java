package org.fetarute.fetaruteTCAddon.inspector;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.InspectorRename;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainNameFormatter;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.EarlySpawnYard;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SimpleTicketAssigner;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.TimetableSpawnManager;

/** 列检模块看到的外部世界：从插件主类取在线玩家、调度图上的车库股道、时刻表提前出车与列车。 */
final class DispatcherInspectorWorld implements InspectorWorld {

  /** 往后找下一班至少找这么远。 */
  private static final Duration MIN_HORIZON = Duration.ofMinutes(1);

  private final FetaruteTCAddon plugin;
  private final java.util.Set<String> returnTracks =
      new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);

  DispatcherInspectorWorld(FetaruteTCAddon plugin) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    replaceReturnTracks(plugin.getConfig().getStringList(InspectorRename.RETURN_TRACKS));
  }

  @Override
  public void replaceReturnTracks(List<String> tracks) {
    returnTracks.clear();
    returnTracks.addAll(tracks);
  }

  @Override
  public Optional<PlayerSpot> player(UUID player) {
    Player online = player == null ? null : Bukkit.getPlayer(player);
    if (online == null || !online.isOnline()) {
      return Optional.empty();
    }
    Location eye = online.getEyeLocation();
    Vector look = eye.getDirection();
    return Optional.of(
        new PlayerSpot(
            online.getName(),
            spot(online.getLocation()),
            spot(eye),
            look.getX(),
            look.getY(),
            look.getZ(),
            !online.isDead()));
  }

  @Override
  public List<Track> depotTracks() {
    RailGraphService graphs = plugin.getRailGraphService();
    if (graphs == null) {
      return List.of();
    }
    List<Track> tracks = new ArrayList<>();
    graphs
        .snapshotAll()
        .forEach(
            (worldId, snapshot) -> {
              World world = Bukkit.getWorld(worldId);
              if (world == null) {
                return;
              }
              for (RailNode node : snapshot.graph().nodes()) {
                Optional<WaypointMetadata> meta = node.waypointMetadata();
                if (node.type() == NodeType.DEPOT
                    && meta.isPresent()
                    && meta.get().kind() == WaypointKind.DEPOT) {
                  tracks.add(
                      new Track(
                          node.id().value(),
                          meta.get().trackNumber(),
                          new Spot(
                              world.getName(),
                              node.worldPosition().getX(),
                              node.worldPosition().getY(),
                              node.worldPosition().getZ())));
                }
              }
            });
    tracks.sort(Comparator.comparing(Track::node));
    return List.copyOf(tracks);
  }

  @Override
  public Early requestEarly(Predicate<String> acceptsTrack, Instant now, Duration maxLead) {
    Optional<TimetableSpawnManager> manager = manager();
    Optional<SimpleTicketAssigner> assigner = assigner();
    if (manager.isEmpty() || assigner.isEmpty()) {
      return Early.of(EarlyOutcome.UNAVAILABLE);
    }
    Optional<org.fetarute.fetaruteTCAddon.storage.api.StorageProvider> provider =
        plugin.getStorageManager() == null
            ? Optional.empty()
            : plugin.getStorageManager().provider();
    if (provider.isEmpty()) {
      return Early.of(EarlyOutcome.UNAVAILABLE);
    }
    Duration horizon = maxLead.compareTo(MIN_HORIZON) > 0 ? maxLead : MIN_HORIZON;
    TimetableSpawnManager.EarlySpawn result =
        manager
            .get()
            .issueEarlyFromTracks(
                acceptsTrack,
                now,
                horizon,
                maxLead,
                plan -> {
                  try {
                    return assigner.get().chooseEarlySpawnTrack(provider.get(), plan, now);
                  } catch (RuntimeException ex) {
                    plugin.getLogger().warning("列检提前出车挑股道失败：" + ex);
                    return EarlySpawnYard.Decision.blocked(
                        EarlySpawnYard.Reason.YARD_UNKNOWN, plan.requestedNode());
                  }
                });
    return switch (result.outcome()) {
      case ISSUED -> new Early(
          EarlyOutcome.ISSUED,
          result.ticket().orElse(null),
          result.tripCode(),
          result.plannedDeparture().orElse(now),
          result.depotNode().orElse(""));
      case TOO_EARLY -> Early.of(EarlyOutcome.TOO_EARLY);
      case ALREADY_OUT -> Early.of(EarlyOutcome.ALREADY_OUT);
      default -> Early.of(EarlyOutcome.UNAVAILABLE);
    };
  }

  private Optional<TimetableSpawnManager> manager() {
    return plugin
        .getSpawnManager()
        .filter(TimetableSpawnManager.class::isInstance)
        .map(TimetableSpawnManager.class::cast);
  }

  @Override
  public boolean returnTrack(String track) {
    return returnTracks.contains(track);
  }

  @Override
  public Optional<Instant> returnUntil(
      String train, String track, Object identity, Instant now, Instant limit) {
    if (group(train).orElse(null) != identity) {
      return Optional.empty();
    }
    return manager()
        .flatMap(
            manager ->
                assigner()
                    .map(
                        assigner ->
                            manager.returnInspectionUntil(assigner, train, track, now, limit)));
  }

  @Override
  public boolean returnClear(String train, String track, Object identity, Instant now) {
    return group(train).orElse(null) == identity
        && manager()
            .flatMap(
                manager ->
                    assigner().map(assigner -> manager.returnClear(assigner, train, track, now)))
            .orElse(false);
  }

  @Override
  public Optional<String> heldTrain(UUID ticket) {
    return assigner().flatMap(found -> found.earlySpawnTrainOf(ticket));
  }

  private Optional<SimpleTicketAssigner> assigner() {
    return plugin
        .getSpawnTicketAssigner()
        .filter(SimpleTicketAssigner.class::isInstance)
        .map(SimpleTicketAssigner.class::cast);
  }

  @Override
  @SuppressFBWarnings(
      value = "BC_UNCONFIRMED_CAST_OF_RETURN_VALUE",
      justification = "MinecartMember 的实体本来就是矿车实体，转型来自 BKCommonLib 的泛型。")
  public Optional<Train> train(String trainName, Optional<Object> identity) {
    Optional<MinecartGroup> found =
        group(trainName).filter(group -> identity.isEmpty() || identity.get() == group);
    if (found.isEmpty() || found.get().isEmpty()) {
      return Optional.empty();
    }
    MinecartGroup group = found.get();
    List<Car> cars = new ArrayList<>(group.size());
    for (MinecartMember<?> member : group) {
      Location location = member.getEntity().getLocation();
      Spot center = spot(location);
      Spot front = wheel(member, true, location);
      Spot rear = wheel(member, false, location);
      cars.add(new Car(center, front, rear));
    }
    Spot headCenter = cars.get(0).center();
    Vector forward = travelOf(group, cars);
    double half = StopAlignment.frontOffsetBlocks(group);
    Spot headSpot =
        new Spot(
            headCenter.world(),
            headCenter.x() + forward.getX() * half,
            headCenter.y(),
            headCenter.z() + forward.getZ() * half);
    return Optional.of(
        new Train(
            TrainNameFormatter.sequence(trainName).orElse(trainName),
            headSpot,
            forward.getX(),
            forward.getZ(),
            cars));
  }

  /** 列车前进方向（水平单位向量）：两节以上看第二节到第一节，一节看车厢朝向。 */
  private static Vector travelOf(MinecartGroup group, List<Car> cars) {
    Vector forward;
    if (cars.size() > 1) {
      Spot first = cars.get(0).center();
      Spot second = cars.get(1).center();
      forward = new Vector(first.x() - second.x(), 0.0, first.z() - second.z());
    } else {
      Vector orientation = group.head().getOrientationForward();
      forward = orientation == null ? new Vector(1.0, 0.0, 0.0) : orientation.clone();
    }
    forward.setY(0.0);
    return forward.lengthSquared() < 1.0e-6 ? new Vector(1.0, 0.0, 0.0) : forward.normalize();
  }

  private static Spot wheel(MinecartMember<?> member, boolean front, Location fallback) {
    try {
      var wheels = member.getWheels();
      Vector position = (front ? wheels.front() : wheels.back()).getAbsolutePosition();
      return new Spot(
          fallback.getWorld().getName(), position.getX(), fallback.getY(), position.getZ());
    } catch (RuntimeException ex) {
      return spot(fallback);
    }
  }

  static Optional<MinecartGroup> group(String trainName) {
    return Optional.ofNullable(trainName)
        .map(TrainPropertiesStore::get)
        .map(TrainProperties::getHolder)
        .filter(MinecartGroup::isValid);
  }

  private static Spot spot(Location location) {
    return new Spot(
        location.getWorld().getName(), location.getX(), location.getY(), location.getZ());
  }
}
