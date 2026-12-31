package org.fetarute.fetaruteTCAddon.editor;

import static org.fetarute.fetaruteTCAddon.editor.EditorJson.*;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** 单房间传输。每次只向 JDK 申请一条消息，分片合并时即检查上限，慢客户端不会积压业务队列。 */
final class EditorSocket implements WebSocket.Listener, AutoCloseable {
  private final AtomicBoolean closed = new AtomicBoolean();
  private final ArrayBlockingQueue<String> inbox = new ArrayBlockingQueue<>(1);
  private final StringBuilder partial = new StringBuilder();
  private final Thread owner = Thread.currentThread();
  private volatile WebSocket socket;
  private volatile boolean waitingForReply;
  private volatile int limit = 1024;

  /** 建房响应仅供本地生成邀请和接入首帧，不能打印或回传给网页。 */
  static JsonObject create(HttpClient http, EditorSettings settings)
      throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(settings.relay().resolve("/v2/sessions"))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"v\":2}"))
            .build();
    var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    try (var stream = response.body()) {
      require(response.statusCode() == 201);
      byte[] raw = stream.readNBytes(4097);
      require(raw.length <= 4096);
      JsonObject room = parse(utf8(raw));
      fields(room, "v", "sid", "pluginTicket", "browserTicket", "inviteSeconds", "maxSeconds");
      require(
          number(room, "v") == 2
              && number(room, "inviteSeconds") == 120
              && number(room, "maxSeconds") == 1800);
      require(
          decode(text(room, "sid"), 16).length == 16
              && decode(text(room, "pluginTicket"), 32).length == 32
              && decode(text(room, "browserTicket"), 32).length == 32
              && !text(room, "pluginTicket").equals(text(room, "browserTicket")));
      return room;
    }
  }

  void attach(HttpClient http, EditorSettings settings, JsonObject room) throws Exception {
    String sid = text(room, "sid");
    String protocol = "ftca-v2." + sid;
    socket =
        http.newWebSocketBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .subprotocols(protocol)
            .buildAsync(settings.socket(), this)
            .get(12, TimeUnit.SECONDS);
    require(protocol.equals(socket.getSubprotocol()));
    JsonObject auth = new JsonObject();
    auth.addProperty("v", 2);
    auth.addProperty("role", "plugin");
    auth.addProperty("sid", sid);
    auth.addProperty("ticket", text(room, "pluginTicket"));
    send(auth.toString());
    JsonObject reply = parse(take(TimeUnit.SECONDS.toNanos(5)));
    fields(reply, "v", "attached");
    require(
        number(reply, "v") == 2
            && reply.getAsJsonPrimitive("attached").isBoolean()
            && reply.get("attached").getAsBoolean());
    limit = EditorCrypto.MAX_WIRE;
    socket.request(1);
  }

  void send(String data) throws Exception {
    require(!closed.get() && !owner.isInterrupted());
    socket.sendText(data, true).get(5, TimeUnit.SECONDS);
  }

  /** 等待游戏配对、确认或业务结果期间保留对关闭事件的接收，禁止提前排队第二个请求。 */
  String read(long nanos) throws InterruptedException, TimeoutException {
    String value = take(nanos);
    waitingForReply = true;
    socket.request(1);
    return value;
  }

  /** 仅终态响应允许下一次请求。中间的 preview.ready 仍由 send 直接发送。 */
  void reply(String data) throws Exception {
    waitingForReply = false;
    send(data);
  }

  private String take(long nanos) throws InterruptedException, TimeoutException {
    require(!closed.get());
    String value = inbox.poll(nanos, TimeUnit.NANOSECONDS);
    if (value == null) {
      throw new TimeoutException("编辑器会话超时");
    }
    return value;
  }

  @Override
  public void onOpen(WebSocket webSocket) {
    socket = webSocket;
    if (closed.get()) {
      webSocket.abort();
    } else {
      webSocket.request(1);
    }
  }

  @Override
  public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
    if (waitingForReply || data.length() > limit - partial.length()) {
      close();
    } else {
      partial.append(data);
      if (last) {
        if (!inbox.offer(partial.toString())) {
          close();
        }
        partial.setLength(0);
      } else {
        ws.request(1);
      }
    }
    return java.util.concurrent.CompletableFuture.completedFuture(null);
  }

  @Override
  public CompletionStage<?> onBinary(WebSocket ws, java.nio.ByteBuffer data, boolean last) {
    close();
    return java.util.concurrent.CompletableFuture.completedFuture(null);
  }

  @Override
  public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
    close();
    return java.util.concurrent.CompletableFuture.completedFuture(null);
  }

  @Override
  public void onError(WebSocket ws, Throwable failure) {
    close();
  }

  @Override
  public void close() {
    if (closed.compareAndSet(false, true)) {
      WebSocket ws = socket;
      if (ws != null) {
        // 先发送无原因的关闭帧，避免正常退出被中转记为网络故障。绝不阻塞主线程。
        if (ws.isOutputClosed()) {
          ws.abort();
        } else {
          ws.sendClose(WebSocket.NORMAL_CLOSURE, "")
              .orTimeout(1, TimeUnit.SECONDS)
              .whenComplete((ignored, error) -> ws.abort());
        }
      }
      if (owner != Thread.currentThread()) {
        owner.interrupt();
      }
    }
  }
}
