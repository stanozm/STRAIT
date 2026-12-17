package fi.muni.cz.core.support;

import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public final class MockHttpTransport {
  private MockHttpTransport() {}

  public static <T> T createWith(HttpClient client, Supplier<T> factory) {
    var builder = mock(HttpClient.Builder.class, RETURNS_SELF);
    when(builder.build()).thenReturn(client);
    try (var http = mockStatic(HttpClient.class)) {
      http.when(HttpClient::newBuilder).thenReturn(builder);
      return factory.get();
    }
  }

  @SuppressWarnings("unchecked")
  public static CompletableFuture<HttpResponse<String>> completedResponse(int status, String body) {
    HttpResponse<String> response = mock(HttpResponse.class);
    when(response.statusCode()).thenReturn(status);
    when(response.body()).thenReturn(body);
    return CompletableFuture.completedFuture(response);
  }

  public static String requestBody(HttpRequest request) throws Exception {
    var body = new CompletableFuture<String>();
    request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
      private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

      @Override
      public void onSubscribe(Flow.Subscription subscription) {
        subscription.request(Long.MAX_VALUE);
      }

      @Override
      public void onNext(ByteBuffer buffer) {
        byte[] chunk = new byte[buffer.remaining()];
        buffer.get(chunk);
        bytes.writeBytes(chunk);
      }

      @Override
      public void onError(Throwable error) {
        body.completeExceptionally(error);
      }

      @Override
      public void onComplete() {
        body.complete(bytes.toString(StandardCharsets.UTF_8));
      }
    });
    return body.get(1, TimeUnit.SECONDS);
  }
}
