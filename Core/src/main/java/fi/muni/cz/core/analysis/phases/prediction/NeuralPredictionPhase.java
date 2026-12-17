package fi.muni.cz.core.analysis.phases.prediction;

import fi.muni.cz.core.analysis.phases.ReliabilityAnalysisPhase;
import fi.muni.cz.core.dto.ReliabilityAnalysisDto;
import fi.muni.cz.core.neural.NeuralApiException;
import fi.muni.cz.core.neural.NeuralEvaluation;
import fi.muni.cz.core.neural.NeuralForecast;
import fi.muni.cz.core.neural.NeuralPredictionClient;
import fi.muni.cz.core.neural.NeuralPredictionResult;
import fi.muni.cz.core.neural.NeuralSnapshotResult;
import fi.muni.cz.dataprocessing.features.IssueFeatureCollection;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Requests a forecast and an evaluation for each successfully prepared snapshot. */
public final class NeuralPredictionPhase implements ReliabilityAnalysisPhase {
  private final NeuralPredictionClient client;
  private final int horizon;

  /**
   * @param client client used to request forecasts and evaluations
   * @param horizon number of days to predict
   */
  public NeuralPredictionPhase(NeuralPredictionClient client, int horizon) {
    this.client = Objects.requireNonNull(client);
    this.horizon = horizon;
  }

  @Override
  public ReliabilityAnalysisDto execute(ReliabilityAnalysisDto dto) {
    var results = new ArrayList<NeuralSnapshotResult>();
    for (var extraction : dto.getNeuralFeatureResults()) {
      String projectId = extraction.projectId();
      var prepared = extraction.features();
      if (prepared.isEmpty()) {
        String message = extraction.failureMessage().orElseThrow();
        results.add(
            new NeuralSnapshotResult(
                NeuralPredictionResult.failure(projectId, message),
                NeuralPredictionResult.failure(projectId, message),
                List.of()));
        continue;
      }

      var features = prepared.get();
      var forecast = requestForecast(projectId, features);
      var evaluation = requestEvaluation(projectId, features);
      results.add(NeuralSnapshotResult.fromPredictions(features, forecast, evaluation));
    }
    dto.setNeuralSnapshotResults(results);
    return dto;
  }

  private NeuralPredictionResult<NeuralForecast> requestForecast(
      String projectId, IssueFeatureCollection features) {
    try {
      return NeuralPredictionResult.success(
          projectId, client.forecast(projectId, features, horizon));
    } catch (NeuralApiException error) {
      return NeuralPredictionResult.failure(projectId, error.getMessage());
    }
  }

  private NeuralPredictionResult<NeuralEvaluation> requestEvaluation(
      String projectId, IssueFeatureCollection features) {
    try {
      return NeuralPredictionResult.success(projectId, client.evaluate(projectId, features));
    } catch (NeuralApiException error) {
      return NeuralPredictionResult.failure(projectId, error.getMessage());
    }
  }
}
