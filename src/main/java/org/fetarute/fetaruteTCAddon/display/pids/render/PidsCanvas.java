package org.fetarute.fetaruteTCAddon.display.pids.render;

import java.awt.Shape;
import java.util.List;

/**
 * 活动页（{@code display.pids.campaign}）作画用的画布：渲染器画笔里活动页用得到的那几样，量宽、省略与仿粗体规则与其他页面一致。
 *
 * <p>坐标以像素计、原点在左上角；{@code top} 为文字的顶边。主文字（中文、数字）按字号仿粗体，次要文字（英文）始终常规。
 */
public interface PidsCanvas {

  /** 这一帧的配色。 */
  PidsTheme theme();

  /** 主文字的宽度（含仿粗体多出的 1 像素）。 */
  int width(String text, int size);

  /** 常规字重文字的宽度。 */
  int regularWidth(String text, int size);

  /** 按字截断并加省略号，放得下时原样返回。 */
  String ellipsize(String text, int size, int maxWidth);

  /** 英文按词截断并加省略号，放得下时原样返回。 */
  String ellipsizeWords(String text, int size, int maxWidth);

  /** 英文按词排成最多 {@code maxLines} 行，最后一行放不下时加省略号。 */
  List<String> wordLines(String text, int size, int maxWidth, int maxLines);

  /**
   * 写主文字。
   *
   * @return 写下的宽度
   */
  int text(String text, int size, int x, int top, int rgb);

  /**
   * 写常规字重的文字。
   *
   * @return 写下的宽度
   */
  int regular(String text, int size, int x, int top, int rgb, boolean struck);

  /** 以 {@code centerX} 为中线写主文字。 */
  void textCentered(String text, int size, int centerX, int top, int rgb);

  /** 填充任意形状，不抗锯齿。 */
  void shape(Shape shape, int rgb);
}
