package fi.muni.cz.core.neural;

import fi.muni.cz.dataprocessing.features.IssueFeatureCollection;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Calls the STRAIT neural forecast and evaluation endpoints over HTTP. */
public final class HttpNeuralPredictionClient implements NeuralPredictionClient {
  private final URI forecastEndpoint;
  private final URI evaluationEndpoint;
  private final Duration timeout;
  private final String modelId;
  private final HttpClient http;
  private final NeuralPredictionJsonMapper mapper = new NeuralPredictionJsonMapper();

  /**
   * Create a client that can be reused across projects.
   *
   * @param baseUrl HTTP or HTTPS base URL of the prediction service
   * @param timeout maximum time to receive the response
   */
  public HttpNeuralPredictionClient(URI baseUrl, Duration timeout) {
    this(baseUrl, timeout, null);
  }

  /**
   * @param baseUrl HTTP or HTTPS base URL of the prediction service
   * @param timeout maximum time to receive the response
   * @param modelId model ID to request, or null to use the API default
   */
  public HttpNeuralPredictionClient(URI baseUrl, Duration timeout, String modelId) {
    Objects.requireNonNull(baseUrl, "API base URL");
    this.timeout = Objects.requireNonNull(timeout, "API timeout");
    this.modelId = modelId;
    if (timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException("API timeout must be positive");
    }
    if (!NeuralPredictionOptions.isValidApiUrl(baseUrl)) {
      throw new IllegalArgumentException(
          "API base URL must be an HTTP(S) URL without credentials, query or fragment");
    }
    String apiPath = baseUrl.toString().replaceFirst("/+$", "") + "/api/v1/";
    this.forecastEndpoint = URI.create(apiPath + "forecast/json");
    this.evaluationEndpoint = URI.create(apiPath + "evaluate/json");
    // Uvicorn serves HTTP/1.1; avoid the default cleartext HTTP/2 upgrade.
    this.http =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(timeout)
            .build();
  }

  @Override
  public NeuralForecast forecast(String projectId, IssueFeatureCollection features, int horizon)
      throws NeuralApiException {
    return request(
        forecastEndpoint,
        "Forecast",
        () -> mapper.forecastRequest(projectId, features, horizon, modelId),
        body -> mapper.forecastResponse(body, projectId, horizon));
  }

  @Override
  public NeuralEvaluation evaluate(String projectId, IssueFeatureCollection features)
      throws NeuralApiException {
    return request(
        evaluationEndpoint,
        "Evaluation",
        () -> mapper.evaluationRequest(projectId, features, modelId),
        body -> mapper.evaluationResponse(body, projectId));
  }

  private <T> T request(URI endpoint, String task, RequestBody body, ResponseBody<T> reader)
      throws NeuralApiException {
    String payload;
    try {
      payload = body.encode();
    } catch (IllegalArgumentException | IOException e) {
      throw new NeuralApiException(e.getMessage(), e);
    }
    HttpRequest request =
        HttpRequest.newBuilder(endpoint)
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload))
            .build();

    HttpResponse<String> response = send(request, task);
    if (response.statusCode() < 200 || response.statusCode() >= 300) {
      String detail = mapper.rejectionDetail(response.body());
      if (detail.length() > 500) {
        detail = detail.substring(0, 500);
      }
      throw new NeuralApiException(
          task
              + " API returned HTTP "
              + response.statusCode()
              + (detail.isBlank() ? "" : ": " + detail));
    }
    try {
      return reader.decode(response.body());
    } catch (IOException e) {
      throw new NeuralApiException(
          "Invalid " + task.toLowerCase(Locale.ROOT) + " response: " + e.getMessage(), e);
    }
  }

  @FunctionalInterface
  private interface RequestBody {
    String encode() throws IOException;
  }

  @FunctionalInterface
  private interface ResponseBody<T> {
    T decode(String body) throws IOException;
  }

  private HttpResponse<String> send(HttpRequest request, String task) throws NeuralApiException {
    var pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    try {
      // Bound receipt of the entire body, including a server that stalls after sending headers.
      return pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      pending.cancel(true);
      throw new NeuralApiException(task + " API timed out after " + timeout, e);
    } catch (InterruptedException e) {
      pending.cancel(true);
      Thread.currentThread().interrupt();
      throw new NeuralApiException(task + " request was interrupted", e);
    } catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof HttpTimeoutException) {
        throw new NeuralApiException(task + " API timed out after " + timeout, cause);
      }
      throw new NeuralApiException(task + " API could not be reached", cause);
    }
  }
}
