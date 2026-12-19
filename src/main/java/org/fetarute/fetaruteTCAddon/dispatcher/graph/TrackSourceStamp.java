package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.util.Objects;
import java.util.UUID;

/** 一次构建所读取的轨道来源凭据；会话标记防止重启后复用相同数值的 epoch。 */
public record TrackSourceStamp(UUID sessionId, long epoch) {
  public TrackSourceStamp {
    Objects.requireNonNull(sessionId, "sessionId");
    if (epoch < 0) {
      throw new IllegalArgumentException("轨道来源 epoch 不能为负数");
    }
  }
}
