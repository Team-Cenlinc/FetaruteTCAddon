package org.fetarute.fetaruteTCAddon.editor;

import static org.fetarute.fetaruteTCAddon.editor.EditorJson.*;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteStopDirectives;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteTerminals;

/** 每步按前一步的完整停靠表定位，包含通过点。移动目的地指移完后的下标。 */
sealed interface StopChange {
  int LIMIT = 20;

  /** 批次只接受单步动作，不能嵌套或带有独立版本。 */
  record Batch(List<Step> steps) implements StopChange {
    public Batch {
      require(!steps.isEmpty() && steps.size() <= LIMIT);
      steps = List.copyOf(steps);
    }
  }

  /** 固定节点与动态股道二选一。解析一次后，预览、差异清单和事务重放使用同一份不可变指令。 */
  record Platform(int index, Optional<String> nodeId, Optional<DynamicStopMatcher.DynamicSpec> spec)
      implements Step {
    public Platform {
      require(nodeId.isPresent() != spec.isPresent());
    }

    static Platform parse(int index, String ref, boolean dynamic) {
      require(!ref.isBlank() && ref.length() <= 255);
      if (!dynamic) {
        require(RouteTerminals.stationRefOfNode(ref).isPresent());
        return new Platform(index, Optional.of(ref), Optional.empty());
      }
      var spec =
          DynamicStopMatcher.parseDynamicSpec("DYNAMIC:" + ref)
              .orElseThrow(IllegalArgumentException::new);
      int max = DynamicStopMatcher.MAX_TRACK_CANDIDATES;
      require(
          spec.isStation()
              && spec.tracks().cardinality().orElseThrow(IllegalArgumentException::new) <= max);
      // 只接收按升序列举的股道。拒绝重复号、隐藏指令和未列出的范围。
      var tracks = spec.tracks().firstTracks(max).stream().map(String::valueOf).toList();
      require(ref.equals(spec.allTracks().payload() + ":[" + String.join(",", tracks) + "]"));
      return new Platform(index, Optional.empty(), Optional.of(spec));
    }
  }

  record Dwell(int index, int seconds) implements Step {}

  record Add(int index, String node, RouteStopPassType type) implements Step {}

  record Remove(int index) implements Step {}

  record Move(int index, int to) implements Step {}

  record SetType(int index, RouteStopPassType type) implements Step {}

  /** 逐项限制可提交的字段，防止客户端夹带动作、站点外键或另一项修改。 */
  static StopChange parse(JsonObject query) {
    text(query, "routeId");
    text(query, "baseRevision");
    if (text(query, "action").equals("route.stop.batch")) {
      fields(query, "routeId", "baseRevision", "action", "changes");
      require(query.has("changes") && query.get("changes").isJsonArray());
      var steps = new ArrayList<Step>();
      for (var value : query.getAsJsonArray("changes")) {
        require(value.isJsonObject());
        steps.add(step(value.getAsJsonObject()));
      }
      return new Batch(steps);
    }
    var single = query.deepCopy();
    single.remove("routeId");
    single.remove("baseRevision");
    var change = step(single);
    require(!(change instanceof Platform));
    return change;
  }

  private static Step step(JsonObject query) {
    int index = integer(query, "sequence");
    return switch (text(query, "action")) {
      case "route.stop.setPlatform" -> {
        boolean dynamic = query.has("dynamic");
        String field = dynamic ? "dynamic" : "nodeId";
        fields(query, "sequence", "action", field);
        yield Platform.parse(index, text(query, field), dynamic);
      }
      case "route.stop.add" -> {
        fields(query, "sequence", "action", "nodeId", "passType");
        String node = text(query, "nodeId");
        require(!node.isBlank() && node.length() <= 255);
        yield new Add(index, node, RouteStopPassType.valueOf(text(query, "passType")));
      }
      case "route.stop.remove" -> {
        fields(query, "sequence", "action");
        yield new Remove(index);
      }
      case "route.stop.move" -> {
        fields(query, "sequence", "action", "toSequence");
        yield new Move(index, integer(query, "toSequence"));
      }
      case "route.stop.setType" -> {
        fields(query, "sequence", "action", "passType");
        yield new SetType(index, RouteStopPassType.valueOf(text(query, "passType")));
      }
      case "route.stop.setDwell" -> {
        fields(query, "sequence", "action", "seconds");
        yield new Dwell(index, integer(query, "seconds"));
      }
      default -> throw new IllegalArgumentException("未知停靠表操作");
    };
  }

  private static int integer(JsonObject query, String key) {
    long n = number(query, key);
    require(n >= 0 && n <= Integer.MAX_VALUE);
    return (int) n;
  }

  /** 出入库动作不可移动。单独的动态选台属于站点引用，其余隐藏动作或备注不可随站删除。 */
  static boolean anchor(RouteStop stop) {
    return RouteStopDirectives.target(stop, "CRET").isPresent()
        || RouteStopDirectives.target(stop, "DSTY").isPresent();
  }

  static boolean removable(RouteStop stop) {
    String notes = stop.notes().orElse("").strip();
    return notes.isEmpty()
        || (notes.lines().count() == 1
            && notes.regionMatches(true, 0, "DYNAMIC:", 0, 8)
            && DynamicStopMatcher.parseDynamicSpec(stop).isPresent()
            && RouteStopDirectives.target(stop, "DYNAMIC")
                .filter(t -> t.equals(notes.substring(8).strip()))
                .isPresent());
  }

  private static RouteStop copy(
      RouteStop stop, int sequence, Optional<Integer> dwell, RouteStopPassType type) {
    return new RouteStop(
        stop.routeId(),
        sequence,
        stop.stationId(),
        stop.waypointNodeId(),
        dwell,
        type,
        stop.notes());
  }

  /** 旧表允许 10、20 等非连续编号。移动后再移回时，单纯重新编号不构成用户修改。 */
  static boolean unchanged(List<RouteStop> before, List<RouteStop> after) {
    if (before.size() != after.size()) {
      return false;
    }
    for (int i = 0; i < before.size(); i++) {
      var row = before.get(i);
      var updated = after.get(i);
      if (!row.equals(updated)
          && !copy(row, updated.sequence(), row.dwellSeconds(), row.passType()).equals(updated)) {
        return false;
      }
    }
    return true;
  }

  sealed interface Step extends StopChange {
    int index();

    /** 从原始记录构造候选。仅增删和移动重排数据库序号，切换为通过时保留原停时供切回使用。 */
    default Optional<List<RouteStop>> apply(EditorRoutes.Target target) {
      var rows = new ArrayList<>(target.stops());
      int i = index();
      if (i < 0 || i > rows.size() || (i == rows.size() && !(this instanceof Add))) {
        return Optional.empty();
      }
      if (this instanceof Add add) {
        var stop =
            new RouteStop(
                target.route().id(),
                i,
                Optional.empty(),
                Optional.of(add.node()),
                Optional.empty(),
                add.type(),
                Optional.empty());
        if (!RouteTerminals.isStationStop(stop)) {
          return Optional.empty();
        }
        rows.add(i, stop);
      } else {
        RouteStop old = rows.get(i);
        if (this instanceof Dwell dwell) {
          if (!target.accepts(i, dwell.seconds())) {
            return Optional.empty();
          }
          rows.set(i, copy(old, old.sequence(), Optional.of(dwell.seconds()), old.passType()));
          return Optional.of(rows);
        }
        if (!RouteTerminals.isStationStop(old) || anchor(old)) {
          return Optional.empty();
        }
        if (this instanceof Platform platform) {
          if (!removable(old)
              || platform.spec().isPresent()
                  && platform.spec().equals(DynamicStopMatcher.parseDynamicSpec(old))) {
            return Optional.empty();
          }
          var replacement =
              new RouteStop(
                  old.routeId(),
                  old.sequence(),
                  Optional.empty(),
                  platform.nodeId(),
                  old.dwellSeconds(),
                  old.passType(),
                  platform.spec().map(spec -> "DYNAMIC:" + spec.payload()));
          if (old.equals(replacement)) {
            return Optional.empty();
          }
          rows.set(i, replacement);
          return Optional.of(rows);
        }
        if (this instanceof SetType change) {
          if (old.passType() == change.type()) {
            return Optional.empty();
          }
          rows.set(i, copy(old, old.sequence(), old.dwellSeconds(), change.type()));
          return Optional.of(rows);
        }
        if (this instanceof Move move) {
          if (move.to() < 0 || move.to() >= rows.size() || move.to() == i) {
            return Optional.empty();
          }
          rows.add(move.to(), rows.remove(i));
          if (rows.equals(target.stops())) {
            return Optional.empty();
          }
        } else if (this instanceof Remove) {
          // 运行缓存至少需要两个节点。只限制删除，仍允许空交路从第一站开始分步建表。
          if (rows.size() <= 2 || !removable(old)) {
            return Optional.empty();
          }
          rows.remove(i);
        } else {
          return Optional.empty();
        }
      }
      for (int j = 0; j < rows.size(); j++) {
        var row = rows.get(j);
        if (row.sequence() != j) {
          rows.set(j, copy(row, j, row.dwellSeconds(), row.passType()));
        }
      }
      return rows.equals(target.stops()) ? Optional.empty() : Optional.of(rows);
    }
  }
}
