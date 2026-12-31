package org.fetarute.fetaruteTCAddon.editor;

import static org.fetarute.fetaruteTCAddon.editor.EditorJson.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.repository.RouteRepository.CatalogEntry;

/** 只读交路目录。游标仅在本会话有效，当前可见条目有任何变化就整页重取。 */
final class EditorCatalog {
  private Optional<Page> continuation = Optional.empty();

  /** 会话期间新增的授权要到重新配对才会生效，撤销的授权在本次读取即生效。 */
  static List<CatalogEntry> visible(List<CatalogEntry> all, Set<UUID> initial, Set<UUID> current) {
    return all.stream()
        .filter(e -> initial.contains(e.companyId()) && current.contains(e.companyId()))
        .toList();
  }

  private record Page(
      List<CatalogEntry> snapshot, long revision, String token, int offset, int size, long since) {}

  /** 线路显示信息与四级代码在同一页返回，按公司限定目录匹配，不逐条查询数据库。 */
  EditorReply list(
      JsonObject query, List<CatalogEntry> visible, StationDirectory.Snapshot directory, long now) {
    require(query.keySet().stream().allMatch(k -> k.equals("limit") || k.equals("cursor")));
    int size = query.has("limit") ? sizeFor(query) : 25;
    require(size >= 1 && size <= 100);
    int offset = 0;
    if (query.has("cursor")) {
      String token = text(query, "cursor");
      require(!token.isEmpty() && token.length() <= 256);
      Optional<Page> next =
          continuation.filter(
              p ->
                  p.token().equals(token)
                      && now - p.since() < Duration.ofSeconds(60).toNanos()
                      && p.snapshot().equals(visible)
                      && p.revision() == directory.revision()
                      && (!query.has("limit") || p.size() == sizeFor(query)));
      if (next.isEmpty()) {
        return EditorReply.error("STALE_CURSOR");
      }
      offset = next.get().offset();
      size = next.get().size();
    }
    continuation = Optional.empty();
    JsonArray rows = new JsonArray();
    int end = Math.min(offset + size, visible.size());
    for (CatalogEntry e : visible.subList(offset, end)) {
      JsonObject row = new JsonObject();
      row.addProperty("routeId", e.routeId().toString());
      row.addProperty("company", e.company());
      row.addProperty("operator", e.operator());
      row.addProperty("line", e.line());
      row.addProperty("route", e.route());
      directory
          .uniqueLine(Optional.of(e.companyId()), e.operator(), e.line())
          .ifPresent(
              found -> {
                row.addProperty("operatorName", found.operator().name());
                row.addProperty("lineName", found.line().name());
                found
                    .color()
                    .filter(color -> color.matches("#[0-9a-fA-F]{6}"))
                    .ifPresent(color -> row.addProperty("color", color));
              });
      rows.add(row);
    }
    JsonObject body = new JsonObject();
    body.add("routes", rows);
    if (end < visible.size()) {
      String token = UUID.randomUUID().toString();
      continuation =
          Optional.of(new Page(List.copyOf(visible), directory.revision(), token, end, size, now));
      body.addProperty("nextCursor", token);
    }
    return new EditorReply("catalog.page", body);
  }

  private static int sizeFor(JsonObject query) {
    return Math.toIntExact(number(query, "limit"));
  }
}
