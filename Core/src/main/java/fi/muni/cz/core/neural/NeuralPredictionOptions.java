package fi.muni.cz.core.neural;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/** Validated settings for STRAIT's optional neural prediction phases. */
public final class NeuralPredictionOptions {
  public static final int MIN_HORIZON = 1;
  public static final int MAX_HORIZON = 90;
  public static final int DEFAULT_HORIZON = 30;
  public static final int DEFAULT_TIMEOUT_SECONDS = 120;

  private final URI apiUrl;
  private final Duration timeout;
  private final int horizon;
  private final String modelId;

  /**
   * @param apiUrl prediction service base URL
   * @param timeout timeout for one API request
   * @param horizon number of days to forecast
   * @param modelId model ID, or null to use the API default
   */
  public NeuralPredictionOptions(URI apiUrl, Duration timeout, int horizon, String modelId) {
    if (!isValidApiUrl(apiUrl)) {
      throw new IllegalArgumentException(
          "API base URL must be an HTTP(S) URL without credentials, query or fragment");
    }
    Objects.requireNonNull(timeout, "API timeout");
    if (timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException("API timeout must be positive");
    }
    if (horizon < MIN_HORIZON || horizon > MAX_HORIZON) {
      throw new IllegalArgumentException(
          "Forecast horizon must be between " + MIN_HORIZON + " and " + MAX_HORIZON + " days");
    }
    this.apiUrl = apiUrl;
    this.timeout = timeout;
    this.horizon = horizon;
    this.modelId = modelId;
  }

  /** @return the prediction service base URL */
  public URI apiUrl() {
    return apiUrl;
  }

  /** @return the per-request deadline */
  public Duration timeout() {
    return timeout;
  }

  /** @return the number of days to forecast */
  public int horizon() {
    return horizon;
  }

  /** @return the selected model ID, or null to use the API default */
  public String modelId() {
    return modelId;
  }

  /**
   * @param url candidate prediction service base URL
   * @return whether the URL can be used to configure neural prediction
   */
  public static boolean isValidApiUrl(URI url) {
    return url != null
        && ("http".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme()))
        && url.getHost() != null
        && url.getRawUserInfo() == null
        && url.getRawQuery() == null
        && url.getRawFragment() == null;
  }
}
