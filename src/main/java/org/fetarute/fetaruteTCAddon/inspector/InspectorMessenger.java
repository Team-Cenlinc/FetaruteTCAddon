package org.fetarute.fetaruteTCAddon.inspector;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** 给列检员发消息、放声音。测试用假实现替换。 */
interface InspectorMessenger {

  /** 聊天消息。 */
  void send(UUID player, String key, Map<String, String> values);

  /** 提醒：聊天消息，另在动作栏显示 {@code key + "-bar"} 并响一声。 */
  void alert(UUID player, String key, Map<String, String> values);

  /** 只在动作栏显示，不响。 */
  void cue(UUID player, String key, Map<String, String> values);

  /** 一下敲击声（含粒子），只给本人。 */
  void knock(UUID player, InspectorWorld.Spot at, KnockSound sound);

  /** 只对本人播放题目声音，正式客户端另附可点击的答案。 */
  default void quiz(UUID player, UUID question, KnockSound sound, InspectorWorld.Spot at) {
    knock(player, at, sound);
  }

  /** 一条聊天消息同时说明作答结果与正确答案，答案不再绑定点击事件。 */
  void quizResult(UUID player, String feedbackKey, KnockSound correct);

  /** 风管漏风的嘶嘶声与白汽，只给本人。 */
  void leak(UUID player, InspectorWorld.Spot at);

  /** 第一次遇到某种作业时的提示的种类（{@code inspector.tips.<key>}）。 */
  enum Tip {
    ON_DUTY,
    PROTECT,
    KNOCK,
    REVIEW;

    /** 语言文件里的键名。 */
    String key() {
      return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
  }

  /** 第一次遇到某种作业时的提示：每名玩家每种只出一次。 */
  default void tip(UUID player, Tip tip) {}
}
