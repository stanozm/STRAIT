package fi.muni.cz.core.neural;

import static fi.muni.cz.core.support.MockHttpTransport.completedResponse;
import static fi.muni.cz.core.support.MockHttpTransport.createWith;
import static fi.muni.cz.core.support.MockHttpTransport.requestBody;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.testng.Assert.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import fi.muni.cz.dataprocessing.features.FeatureExtractionSettings;
import fi.muni.cz.dataprocessing.features.IssueFeatureCollection;
import fi.muni.cz.dataprocessing.features.IssueFeatureRow;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.mockito.ArgumentCaptor;
import org.testng.annotations.Test;

public class HttpNeuralPredictionClientTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final URI BASE_URL = URI.create("http://neural.test/");
  private static final Duration TIMEOUT = Duration.ofSeconds(4);
  private static final String PROJECT = "sample/project";
  private static final String SUCCESS =
      """
      {
        "model":{"model_id":"lstm","model_family":"keras","protocol":"final_v1",
                 "feature_set":"test-features","artifact_sha256":"sample"},
        "project":{"project_id":"sample/project","filename":"sample/project.json",
                   "n_events":2,"n_events_used":2,"n_days":4,"first_day":0,"last_day":3},
        "protocol":"forecast_v1",
        "warmup":{"n_sequences":5,"first_day":0,"last_day":3,"total_failures":2.0,
                  "mean_daily_failures":0.5,"calibration":1.0,"epsilon":0.05},
        "summary":{"horizon":2,"total_predicted_failures":2.75,"mean_daily_failures":1.375,
                   "max_daily_failures":1.75,"active_days":2},
        "days":[{"step":1,"day":4,"prediction":1.75},
                {"step":2,"day":5,"prediction":1.0}]
      }
      """;

  @Test
  public void sendsOrderedIssueRowsAndReturnsTypedForecast() throws Exception {
    var http = mock(HttpClient.class);
    when(http.<String>sendAsync(any(), any())).thenAnswer(ignored -> completedResponse(200, SUCCESS));
    var forecast = client(http, TIMEOUT).forecast(PROJECT, issues("Hours"), 2);

    var requests = ArgumentCaptor.forClass(HttpRequest.class);
    verify(http).sendAsync(requests.capture(), any());
    var request = requests.getValue();
    assertEquals(request.uri(), BASE_URL.resolve("/api/v1/forecast/json"));
    assertEquals(request.method(), "POST");
    assertEquals(request.headers().firstValue("Content-Type").orElseThrow(), "application/json");
    assertEquals(request.timeout().orElseThrow(), TIMEOUT);
    assertEquals(
        (Object) JSON.readTree(requestBody(request)),
        JSON.readTree(
            """
{"schema_version":"neural-issue-features-v1","project_id":"sample/project",
 "tbf_unit":"Hours","horizon":2,"rows":[
 {"DaysSinceStart":0,"TBF":0,"DaysSinceLastFailure":2,"TitleLength":6,
  "DescriptionLength":7,"ActiveIssues":0,"DayOfWeek":4,"IsWeekend":0,
  "LagTBF1":0,"LagTBF2":0,"LagTBF3":0,"RollingStdTBF":0.0},
 {"DaysSinceStart":3,"TBF":73,"DaysSinceLastFailure":13,"TitleLength":17,
  "DescriptionLength":18,"ActiveIssues":1,"DayOfWeek":7,"IsWeekend":1,
  "LagTBF1":0,"LagTBF2":0,"LagTBF3":0,"RollingStdTBF":51.6188}
 ]}
"""));
    assertEquals(forecast.modelId(), "lstm");
    assertEquals(forecast.featureSet(), "test-features");
    assertEquals(forecast.protocol(), "forecast_v1");
    assertEquals(forecast.lastObservedDay(), 3);
    assertEquals(forecast.observedReportCount(), 2);
    assertEquals(forecast.days().size(), 2);
    assertEquals(forecast.days().get(0).day(), 4);
    assertEquals(forecast.days().get(0).prediction(), 1.75);
    assertEquals(forecast.days().get(1).day(), 5);
  }

  @Test
  public void reportsApiRejectionWithStatusAndValidationMessage() {
    var http = mock(HttpClient.class);
    when(http.<String>sendAsync(any(), any()))
        .thenAnswer(
            ignored -> completedResponse(
                422,
                """
                {"detail":[{"loc":["body","rows",0,"TBF"],"msg":"Invalid gap","input":"omitted"}]}
                """));

    var error =
        expectThrows(
            NeuralApiException.class,
            () -> client(http, TIMEOUT).forecast(PROJECT, issues("Hours"), 2));
    assertTrue(error.getMessage().contains("Forecast API returned HTTP 422"));
    assertTrue(error.getMessage().contains("TBF"));
    assertTrue(error.getMessage().contains("Invalid gap"));
    assertFalse(error.getMessage().contains("omitted"));
  }

  @Test
  public void timesOutAndCancelsAnIncompleteResponse() {
    var http = mock(HttpClient.class);
    var pending = new CompletableFuture<HttpResponse<String>>();
    when(http.<String>sendAsync(any(), any())).thenReturn(pending);

    var error =
        expectThrows(
            NeuralApiException.class,
            () -> client(http, Duration.ofMillis(20)).forecast(PROJECT, issues("Hours"), 2));
    assertTrue(error.getMessage().contains("Forecast API timed out"));
    assertTrue(pending.isCancelled());
  }

  @Test
  public void usesHttp11DecodesJsonAndTimesOutAfterHeaders() throws Exception {
    var requests = new AtomicInteger();
    var upgradeRequested = new AtomicBoolean();
    var partialResponseSent = new CountDownLatch(1);
    var releaseResponse = new CountDownLatch(1);
    String featureSet = "test-features-\u017e";
    byte[] body = SUCCESS.replace("test-features", featureSet).getBytes(StandardCharsets.UTF_8);
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/forecast/json",
        exchange -> {
          try (exchange) {
            exchange.getRequestBody().readAllBytes();
            if (exchange.getRequestHeaders().getFirst("Upgrade") != null) {
              upgradeRequested.set(true);
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            if (requests.getAndIncrement() == 0) {
              exchange.sendResponseHeaders(200, body.length);
              exchange.getResponseBody().write(body);
              return;
            }

            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            partialResponseSent.countDown();
            try {
              releaseResponse.await(8, TimeUnit.SECONDS);
            } catch (InterruptedException error) {
              Thread.currentThread().interrupt();
            }
          }
        });
    server.start();
    try {
      URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
      var forecast =
          new HttpNeuralPredictionClient(url, TIMEOUT).forecast(PROJECT, issues("Hours"), 2);
      assertEquals(forecast.featureSet(), featureSet);
      assertEquals(forecast.days().getFirst().prediction(), 1.75);

      var client = new HttpNeuralPredictionClient(url, Duration.ofSeconds(2));
      var error =
          expectThrows(NeuralApiException.class, () -> client.forecast(PROJECT, issues("Hours"), 2));
      assertEquals(partialResponseSent.getCount(), 0L, "Server must start sending the response");
      assertTrue(error.getMessage().contains("Forecast API timed out"));
      assertFalse(upgradeRequested.get(), "Java must not send an HTTP/2 Upgrade header");
    } finally {
      releaseResponse.countDown();
      server.stop(0);
    }
  }

  @Test
  public void rejectsResponseForADifferentProject() {
    var http = mock(HttpClient.class);
    when(http.<String>sendAsync(any(), any()))
        .thenAnswer(ignored -> completedResponse(200, SUCCESS.replace(PROJECT, "other")));

    var error =
        expectThrows(
            NeuralApiException.class,
            () -> client(http, TIMEOUT).forecast(PROJECT, issues("Hours"), 2));
    assertTrue(error.getMessage().contains("Response project identifier differs from the request"));
  }

  @Test
  public void refusesToSendNonHourFeatures() {
    var http = mock(HttpClient.class);
    var error =
        expectThrows(
            NeuralApiException.class,
            () -> client(http, TIMEOUT).forecast(PROJECT, issues("Days"), 2));
    assertEquals(error.getMessage(), "The neural API requires TBF in hours");
    verifyNoInteractions(http);
  }

  @Test
  public void rejectsAnEmptyEvaluationResult() {
    var error =
        expectThrows(
            IllegalArgumentException.class,
            () -> new NeuralEvaluation("lstm", "test", "final_v1", 0.0, 0.0, List.of()));
    assertEquals(error.getMessage(), "Neural evaluation requires at least one held-out day");
  }

  @Test
  public void rejectsAnEvaluationThatIncludesTheWarmupDay() {
    var mapper = new NeuralPredictionJsonMapper();
    var error =
        expectThrows(
            IOException.class,
            () ->
                mapper.evaluationResponse(
                    """
{"project":{"project_id":"sample/project","last_day":3},
 "model":{"model_id":"lstm","feature_set":"test"},
 "protocol":"final_v1","warmup":{"last_day":1},
 "metrics":{"n_days":2,"mae":0.5,"rmse":0.5},
 "days":[{"day":1,"target":0,"prediction":0.5},{"day":3,"target":1,"prediction":0.5}]}
""",
                    PROJECT));
    assertTrue(error.getMessage().contains("after warm-up"));
  }

  private static HttpNeuralPredictionClient client(HttpClient http, Duration timeout) {
    return createWith(http, () -> new HttpNeuralPredictionClient(BASE_URL, timeout));
  }

  private static IssueFeatureCollection issues(String unit) {
    return new IssueFeatureCollection(
        new FeatureExtractionSettings(unit, ZoneOffset.UTC, Locale.US),
        List.of(
            new IssueFeatureRow(0, 0, 2, 6, 7, 0, 4, 0, 0, 0, 0, 0.0),
            new IssueFeatureRow(3, 73, 13, 17, 18, 1, 7, 1, 0, 0, 0, 51.6188)));
  }
}
