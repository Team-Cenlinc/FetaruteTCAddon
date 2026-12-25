package org.fetarute.fetaruteTCAddon.company.repository;

import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

/** 改码涉及的历史 JSON。只带回发生变化的行，用原文做并发校验，避免覆盖玩家刚结算的进度。 */
public interface OperatorHistoryRepository {
  enum Kind {
    PASSPORT,
    CREW
  }

  record Change(Kind kind, UUID id, String before, String after) {}

  Set<Change> preview(UnaryOperator<String> passport, UnaryOperator<String> crew);

  void apply(Set<Change> changes);
}
