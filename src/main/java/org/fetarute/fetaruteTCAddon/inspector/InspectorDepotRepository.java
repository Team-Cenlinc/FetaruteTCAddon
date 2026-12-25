package org.fetarute.fetaruteTCAddon.inspector;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;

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
  }

  /** 首次初始化时在同一事务导入旧配置。后续即使清空也不重新导入。 */
  Snapshot load(String server, Collection<String> legacy);

  /** 仅替换预期版本。并发修改时返回最新快照，调用者应提示管理员重新操作。 */
  Result replace(String server, long expectedRevision, Set<String> selectors);

  /** 写入是否成功及事务内确认的名单。 */
  record Result(boolean applied, Snapshot snapshot) {}
}
