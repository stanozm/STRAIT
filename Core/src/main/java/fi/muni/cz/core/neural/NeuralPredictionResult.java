package fi.muni.cz.core.neural;

import java.util.Objects;
import java.util.Optional;

/**
 * The stored outcome of one snapshot's forecast or evaluation.
 *
 * @param <T> type of the requested result
 */
public final class NeuralPredictionResult<T> {
  private final String projectId;
  private final T value;
  private final String failureMessage;

  private NeuralPredictionResult(String projectId, T value, String failureMessage) {
    this.projectId = projectId;
    this.value = value;
    this.failureMessage = failureMessage;
  }

  /**
   * @param projectId identifier of the successful snapshot
   * @param value result returned by the API
   * @param <T> type of the result
   * @return the result to store on the analysis
   */
  public static <T> NeuralPredictionResult<T> success(String projectId, T value) {
    return new NeuralPredictionResult<>(projectId, Objects.requireNonNull(value), null);
  }

  /**
   * @param projectId identifier of the attempted snapshot
   * @param message reason the forecast or evaluation could not be produced
   * @param <T> type of the result
   * @return a failure to display in the report
   */
  public static <T> NeuralPredictionResult<T> failure(String projectId, String message) {
    return new NeuralPredictionResult<>(projectId, null, Objects.requireNonNull(message));
  }

  /** @return the project or snapshot identifier */
  public String projectId() {
    return projectId;
  }

  /** @return the forecast or evaluation on success */
  public Optional<T> value() {
    return Optional.ofNullable(value);
  }

  /** @return the failure message, if any */
  public Optional<String> failureMessage() {
    return Optional.ofNullable(failureMessage);
  }
}
