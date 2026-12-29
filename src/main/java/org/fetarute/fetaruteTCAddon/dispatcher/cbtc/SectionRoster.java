package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;

/** 封闭区间的一批车，从前到后排列。日志只保存禁止通行的范围与身份，绝不保存速度许可。 重启必须按同一物理区间重新踏勘、恢复固定实占并逐车核对，不能按同名或时间推断出清。 */
record SectionRoster(
    int format,
    String server,
    UUID world,
    List<String> nodes,
    List<Double> ends,
    int exit,
    List<Member> members) {
  record Member(
      String name,
      UUID route,
      String code,
      List<UUID> cars,
      String uid,
      String run,
      String ticket,
      String duty) {
    Member {
      cars = List.copyOf(cars);
      if (cars.isEmpty()
          || name.isBlank()
          || code.isBlank()
          || route == null
          || (uid.isBlank() && run.isBlank())
          || ticket == null
          || duty == null) {
        throw new IllegalArgumentException("identity");
      }
    }

    static Member of(ShadowFrame.Train t) {
      var s = t.service();
      return new Member(
          t.name(),
          t.route(),
          t.routeCode(),
          t.cars(),
          s.uid().orElse(""),
          s.run().orElse(""),
          s.ticket().orElse(""),
          s.duty().orElse(""));
    }

    boolean matches(ShadowFrame.Train t) {
      var s = t.service();
      return name.equals(t.name())
          && route.equals(t.route())
          && code.equals(t.routeCode())
          && cars.equals(t.cars())
          && uid.equals(s.uid().orElse(""))
          && run.equals(s.run().orElse(""))
          && ticket.equals(s.ticket().orElse(""))
          && duty.equals(s.duty().orElse(""));
    }
  }

  SectionRoster {
    Objects.requireNonNull(server);
    Objects.requireNonNull(world);
    nodes = List.copyOf(nodes);
    ends = List.copyOf(ends);
    members = List.copyOf(members);
    if ((format != 1 && format != 2)
        || (format == 2 && (ends.size() != 4 || exit != 2 || members.size() != 2))
        || nodes.size() != ends.size() + 1
        || exit < 2
        || exit >= ends.size()
        || members.size() < 2
        || nodes.size() > 512
        || new HashSet<>(nodes).size() != nodes.size()) {
      throw new IllegalArgumentException("section");
    }
    double last = 0;
    for (double end : ends) {
      if (!Double.isFinite(end) || end <= last) {
        throw new IllegalArgumentException("position");
      }
      last = end;
    }
    var names = new HashSet<String>();
    var cars = new HashSet<UUID>();
    for (var m : members) {
      if (!names.add(TrainNameNormalizer.normalizeKey(m.name()))
          || !m.cars().stream().allMatch(cars::add)) {
        throw new IllegalArgumentException("duplicate");
      }
    }
  }

  /** 入口至少留一条固定边，出口按最长车长再留一段完整的交接距离。 */
  static SectionRoster create(
      String server, UUID world, SectionPlan plan, List<Double> ends, MovingAuthority.Batch batch) {
    var trains = batch.grants().stream().map(MovingAuthority.Grant::train).toList();
    double length = trains.stream().mapToDouble(t -> t.head() - t.tail()).max().orElseThrow();
    int exit = ends.size() - 2;
    while (exit >= 2
        && (ends.getLast() - ends.get(exit - 1) < length + 16
            || ends.getLast() - ends.get(exit) < 16)) {
      exit--;
    }
    if (exit < 2) {
      throw new IllegalArgumentException("handover distance");
    }
    if (plan.stationSpan()) {
      if (trains.size() != 2
          || ends.getFirst() <= length
          || batch.grants().getFirst().tail() <= ends.getFirst() + length + 16
          || trains.getLast().head() >= ends.get(1) - length - 16) {
        throw new IllegalArgumentException("station-clearance");
      }
    }
    return new SectionRoster(
        plan.stationSpan() ? 2 : 1,
        server,
        world,
        plan.nodes().stream().map(n -> n.id().value()).toList(),
        ends,
        exit,
        trains.stream().map(Member::of).toList());
  }

  /** 日志格式 2 标记两站之间的双车共享。不能把这种封锁按普通通过点恢复。 */
  boolean stationSpan() {
    return format == 2;
  }

  /** 运行后车体跨度和最长编组可能变化。恢复沿用已持久化出口，不允许缩短原固定缓冲。 */
  boolean sameSection(SectionRoster proposed) {
    return format == proposed.format
        && server.equals(proposed.server)
        && world.equals(proposed.world)
        && nodes.equals(proposed.nodes)
        && ends.equals(proposed.ends)
        && exit <= proposed.exit
        && members.equals(proposed.members);
  }

  SectionRoster following() {
    return new SectionRoster(
        format, server, world, nodes, ends, exit, members.subList(1, members.size()));
  }

  /** 只在启用、逐车交接及最后撤销时写入。先同步临时文件，再原子替换，失败时保留旧封锁。 */
  static final class Journal {
    private final Path directory;
    private final Path file;

    Journal(Path directory) {
      this.directory = Objects.requireNonNull(directory);
      file = directory.resolve("cbtc-occupied.json");
    }

    java.util.Optional<SectionRoster> read() throws IOException {
      if (Files.notExists(file)) {
        return java.util.Optional.empty();
      }
      return java.util.Optional.of(
          new Gson().fromJson(Files.readString(file), SectionRoster.class));
    }

    void replace(java.util.Optional<SectionRoster> next) throws IOException {
      if (next.isEmpty()) {
        Files.delete(file);
      } else {
        var bytes =
            ByteBuffer.wrap(
                new Gson().toJson(next.get()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var tmp = file.resolveSibling("cbtc-occupied.tmp");
        try (var out =
            FileChannel.open(
                tmp,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE)) {
          while (bytes.hasRemaining()) {
            out.write(bytes);
          }
          out.force(true);
        }
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      }
      try (var dir = FileChannel.open(directory, StandardOpenOption.READ)) {
        dir.force(true);
      }
    }
  }
}
