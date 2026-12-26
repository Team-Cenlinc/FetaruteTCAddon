package org.fetarute.fetaruteTCAddon.inspector;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** 按服务器隔离列检作业范围。车库或股道用节点代码表示，图重建后仍能重新匹配。 */
public interface InspectorDepotRepository {
  /** 不可变快照。版本 0 仅供尚未加载的服务使用，空名单也有自己的持久版本。 */
  record Snapshot(long revision, Set<String> selectors) {
    public Snapshot {
      selectors =
          Set.copyOf(
              selectors.stream()
                  .map(String::trim)
                  .filter(s -> !s.isEmpty())
                  .map(s -> s.toUpperCase(Locale.ROOT))
                  .toList());
    }

    /** 股道精确命中或整库命中，不匹配相同前缀的其他车库。 */
    public boolean accepts(String node) {
      String key = node.toUpperCase(Locale.ROOT);
      return selectors.contains(key) || selectors.contains(InspectorService.depotOf(key));
    }

    /** 保存回执只显示本次变动所属车库，避免大名单挤满聊天栏。 */
    public static String scope(Set<String> entries, String key) {
      String depot = key.split(":").length == 4 ? InspectorService.depotOf(key) : key;
      String result =
          entries.stream()
              .filter(entry -> entry.equals(depot) || entry.startsWith(depot + ":"))
              .sorted()
              .collect(java.util.stream.Collectors.joining("、"));
      return result.isEmpty() ? "—" : result;
    }

    /** 加整库时归并已有股道。已覆盖的范围保持原样，避免重复写入。 */
    public Set<String> add(String key) {
      if (accepts(key)) {
        return selectors;
      }
      var next = new TreeSet<>(selectors);
      next.removeIf(item -> item.startsWith(key + ":"));
      next.add(key);
      return Set.copyOf(next);
    }

    /** 删整库也清除散列的股道。整库减一道时只保留当前图上其余股道，图不认识该股道时不拆整库。 */
    public Set<String> remove(String key, Collection<String> candidates) {
      if (!removable(candidates).contains(key)) {
        return selectors;
      }
      var next = new TreeSet<>(selectors);
      next.removeIf(item -> item.equals(key) || item.startsWith(key + ":"));
      String depot = InspectorService.depotOf(key);
      if (candidates.contains(key) && next.remove(depot)) {
        candidates.stream()
            .filter(item -> item.startsWith(depot + ":") && !item.equals(key))
            .forEach(next::add);
      }
      return Set.copyOf(next);
    }

    /** 删除提示包括整库下可拆出的股道、散列股道所属的整库和图中已经消失的登记。 */
    public Set<String> removable(Collection<String> candidates) {
      var keys = new TreeSet<>(selectors);
      selectors.stream()
          .filter(key -> key.split(":").length == 4)
          .map(InspectorService::depotOf)
          .forEach(keys::add);
      candidates.stream().filter(this::accepts).forEach(keys::add);
      return keys;
    }
  }

  /** 改码预览一次读取各服已登记的完整范围与版本。只读，不触发旧配置导入。 */
  Map<String, Snapshot> registered();

  /** 首次初始化时在同一事务导入旧配置。后续即使清空也不重新导入。 */
  Snapshot load(String server, Collection<String> legacy);

  /** 仅替换预期版本。并发修改时返回最新快照，调用者应提示管理员重新操作。 */
  Result replace(String server, long expectedRevision, Set<String> selectors);

  /** 写入是否成功及事务内确认的名单。 */
  record Result(boolean applied, Snapshot snapshot) {}
}
