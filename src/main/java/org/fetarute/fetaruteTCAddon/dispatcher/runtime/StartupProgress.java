package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import java.time.Instant;
import java.util.function.Consumer;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/** 启动时暂存的经过或到站事实。先按候选位置申请实占，只有整批重建成功才写回进度。 */
sealed interface StartupProgress
    permits PassageCheckpoint,
        PassageCheckpoint.MissedPass,
        StationDepartureCheckpoint,
        DynamicTerminalCheckpoint {
  NodeId node();

  /** 不重播停站、发车或班次事件，也不直接授予下一跳。 */
  void restore(RouteProgressRegistry registry, Instant now, Consumer<String> log);
}
