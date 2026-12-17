package fi.muni.cz.core.neural;

import fi.muni.cz.dataprocessing.features.IssueFeatureCollection;
import java.util.Objects;
import java.util.Optional;

/** The outcome of preparing neural features locally for one snapshot. */
public final class NeuralFeatureExtractionResult {
  private final String projectId;
  private final IssueFeatureCollection features;
  private final String failureMessage;

  private NeuralFeatureExtractionResult(
      String projectId, IssueFeatureCollection features, String failureMessage) {
    this.projectId = projectId;
    this.features = features;
    this.failureMessage = failureMessage;
  }

  /**
   * @param projectId project or snapshot identifier
   * @param features issue features prepared for the prediction service
   * @return the successfully prepared snapshot
   */
  public static NeuralFeatureExtractionResult success(
      String projectId, IssueFeatureCollection features) {
    return new NeuralFeatureExtractionResult(projectId, Objects.requireNonNull(features), null);
  }

  /**
   * @param projectId project or snapshot identifier
   * @param message reason feature extraction failed
   * @return the failed extraction
   */
  public static NeuralFeatureExtractionResult failure(String projectId, String message) {
    return new NeuralFeatureExtractionResult(projectId, null, Objects.requireNonNull(message));
  }

  /** @return the project or snapshot identifier */
  public String projectId() {
    return projectId;
  }

  /** @return the issue features on success */
  public Optional<IssueFeatureCollection> features() {
    return Optional.ofNullable(features);
  }

  /** @return the extraction error on failure */
  public Optional<String> failureMessage() {
    return Optional.ofNullable(failureMessage);
  }
}
