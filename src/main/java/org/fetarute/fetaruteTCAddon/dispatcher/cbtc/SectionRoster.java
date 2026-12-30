package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockIds;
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
      return sameConsist(t.name(), t.route(), t.routeCode(), t.cars())
          && sameService(
              s.uid().orElse(""), s.run().orElse(""), s.ticket().orElse(""), s.duty().orElse(""));
    }

    /** 重新确认与逐帧续权共用身份核验，避免首次恢复在监督预算内链接 record 的动态比较器。 */
    @Override
    public boolean equals(Object other) {
      return other instanceof Member m
          && sameConsist(m.name, m.route, m.code, m.cars)
          && sameService(m.uid, m.run, m.ticket, m.duty);
    }

    private boolean sameConsist(String name, UUID route, String code, List<UUID> cars) {
      return this.name.equals(name)
          && this.route.equals(route)
          && this.code.equals(code)
          && this.cars.equals(cars);
    }

    private boolean sameService(String uid, String run, String ticket, String duty) {
      return this.uid.equals(uid)
          && this.run.equals(run)
          && this.ticket.equals(ticket)
          && this.duty.equals(duty);
    }
  }

  SectionRoster {
    Objects.requireNonNull(server);
    Objects.requireNonNull(world);
    nodes = List.copyOf(nodes);
    ends = List.copyOf(ends);
    members = List.copyOf(members);
    if ((format != 1 && format != 2)
        || (format == 2
            && (!StationSpan.withinWindow(nodes, n -> n.startsWith(AutoBlockIds.PREFIX))
                || exit != ends.size() - 2
                || members.size() != 2))
        || nodes.size() != ends.size() + 1
        || exit < 2
        || exit >= ends.size()
        || members.size() < 2
        || nodes.size() > StationSpan.MAX_NODES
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
      if (!names.add(TrainNameNormalizer.normalizeKey(m.name()))) {
        throw new IllegalArgumentException("duplicate");
      }
      for (var car : m.cars()) {
        if (!cars.add(car)) {
          throw new IllegalArgumentException("duplicate");
        }
      }
    }
  }

  /** 入口至少留一条固定边，出口按最长车长再留一段完整的交接距离。 */
  static SectionRoster create(
      String server, UUID world, SectionPlan plan, List<Double> ends, MovingAuthority.Batch batch) {
    var grants = batch.grants();
    var members = new ArrayList<Member>(grants.size());
    double length = 0;
    for (var grant : grants) {
      var train = grant.train();
      members.add(Member.of(train));
      length = Math.max(length, train.head() - train.tail());
    }
    int exit = ends.size() - 2;
    while (exit >= 2
        && (ends.getLast() - ends.get(exit - 1) < StationSpan.clearance(length)
            || ends.getLast() - ends.get(exit) < StationSpan.HANDOVER)) {
      exit--;
    }
    if (exit < 2) {
      throw new IllegalArgumentException("handover distance");
    }
    if (plan.stationSpan()) {
      if (exit != ends.size() - 2
          || grants.size() != 2
          || ends.getFirst() <= length
          || grants.getFirst().tail() <= ends.getFirst() + StationSpan.clearance(length)
          || grants.getLast().train().head()
              >= ends.get(exit - 1) - StationSpan.clearance(length)) {
        throw new IllegalArgumentException("station-clearance");
      }
    }
    var nodes = new ArrayList<String>(plan.nodes().size());
    for (var node : plan.nodes()) {
      nodes.add(node.id().value());
    }
    return new SectionRoster(plan.stationSpan() ? 2 : 1, server, world, nodes, ends, exit, members);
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

    /** 单份旧封锁也必须恢复。空数组、空元素或损坏的名单不能按无车处理。 */
    List<SectionRoster> read() throws IOException {
      if (Files.notExists(file)) {
        return List.of();
      }
      String json = Files.readString(file).stripLeading();
      var gson = new Gson();
      if (!json.startsWith("[")) {
        return List.of(gson.fromJson(json, SectionRoster.class));
      }
      var saved = gson.fromJson(json, SectionRoster[].class);
      if (saved.length == 0) {
        throw new IOException("empty-section-journal");
      }
      return List.of(saved);
    }

    void replace(List<SectionRoster> next) throws IOException {
      if (next.isEmpty()) {
        Files.delete(file);
      } else {
        var bytes =
            ByteBuffer.wrap(
                new Gson().toJson(next).getBytes(java.nio.charset.StandardCharsets.UTF_8));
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
