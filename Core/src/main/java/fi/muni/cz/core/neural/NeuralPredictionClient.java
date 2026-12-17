package fi.muni.cz.core.neural;

import fi.muni.cz.dataprocessing.features.IssueFeatureCollection;

/** Obtains neural predictions for a single project or snapshot. */
public interface NeuralPredictionClient {
  /**
   * Request predictions for the days following the supplied history.
   *
   * @param projectId project or snapshot identifier
   * @param features prepared issue rows
   * @param horizon number of days to forecast
   * @return the forecast returned by the service
   * @throws NeuralApiException if a forecast cannot be obtained
   */
  NeuralForecast forecast(String projectId, IssueFeatureCollection features, int horizon)
      throws NeuralApiException;

  /**
   * Evaluate one-day-ahead predictions on held-out historical days.
   *
   * @param projectId project or snapshot identifier
   * @param features prepared issue rows
   * @return the evaluation returned by the service
   * @throws NeuralApiException if an evaluation cannot be obtained
   */
  NeuralEvaluation evaluate(String projectId, IssueFeatureCollection features)
      throws NeuralApiException;
}
