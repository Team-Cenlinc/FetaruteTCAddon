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

/** 单次确认只携带一个动作。下标一律包含通过点，移动目的地指移完后的下标。 */
sealed interface StopChange {
  int index();

  record Dwell(int index, int seconds) implements StopChange {}

  record Add(int index, String node, RouteStopPassType type) implements StopChange {}

  record Remove(int index) implements StopChange {}

  record Move(int index, int to) implements StopChange {}

  record SetType(int index, RouteStopPassType type) implements StopChange {}

  /** 逐项限制可提交的字段，防止客户端夹带动作、站点外键或另一项修改。 */
  static StopChange parse(JsonObject query) {
    int index = integer(query, "sequence");
    return switch (text(query, "action")) {
      case "route.stop.add" -> {
        fields(query, "routeId", "baseRevision", "sequence", "action", "nodeId", "passType");
        String node = text(query, "nodeId");
        require(!node.isBlank() && node.length() <= 255);
        yield new Add(index, node, RouteStopPassType.valueOf(text(query, "passType")));
      }
      case "route.stop.remove" -> {
        fields(query, "routeId", "baseRevision", "sequence", "action");
        yield new Remove(index);
      }
      case "route.stop.move" -> {
        fields(query, "routeId", "baseRevision", "sequence", "action", "toSequence");
        yield new Move(index, integer(query, "toSequence"));
      }
      case "route.stop.setType" -> {
        fields(query, "routeId", "baseRevision", "sequence", "action", "passType");
        yield new SetType(index, RouteStopPassType.valueOf(text(query, "passType")));
      }
      case "route.stop.setDwell" -> {
        fields(query, "routeId", "baseRevision", "sequence", "action", "seconds");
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
            && DynamicStopMatcher.parseDynamicSpec(stop).isPresent());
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
      } else {
        // 运行缓存至少需要两个节点。只限制删除，仍允许空交路从第一站开始分步建表。
        if (rows.size() <= 2 || !removable(old)) {
          return Optional.empty();
        }
        rows.remove(i);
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
