package fi.muni.cz.core.neural;

import fi.muni.cz.dataprocessing.features.IssueFeatureCollection;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/** The forecast, evaluation, and observed history for one snapshot's report. */
public final class NeuralSnapshotResult {
  private final NeuralPredictionResult<NeuralForecast> forecast;
  private final NeuralPredictionResult<NeuralEvaluation> evaluation;
  private final List<ObservedDay> observedHistory;

  /**
   * @param forecast outcome of the future forecast
   * @param evaluation outcome of the held-out evaluation
   * @param observedHistory cumulative observed counts for the forecast chart
   */
  public NeuralSnapshotResult(
      NeuralPredictionResult<NeuralForecast> forecast,
      NeuralPredictionResult<NeuralEvaluation> evaluation,
      List<ObservedDay> observedHistory) {
    if (!Objects.equals(forecast.projectId(), evaluation.projectId())) {
      throw new IllegalArgumentException(
          "Forecast and evaluation must belong to the same snapshot");
    }
    this.forecast = forecast;
    this.evaluation = evaluation;
    this.observedHistory = List.copyOf(observedHistory);
  }

  /** @return the future forecast outcome */
  public NeuralPredictionResult<NeuralForecast> forecast() {
    return forecast;
  }

  /** @return the held-out evaluation outcome */
  public NeuralPredictionResult<NeuralEvaluation> evaluation() {
    return evaluation;
  }

  /** @return the observed cumulative counts supplied to the report */
  public List<ObservedDay> observedHistory() {
    return observedHistory;
  }

  /**
   * @param features issue features submitted for this snapshot
   * @param forecast outcome of the future forecast
   * @param evaluation outcome of the held-out evaluation
   * @return the paired outcomes and any observed history compatible with the forecast
   */
  public static NeuralSnapshotResult fromPredictions(
      IssueFeatureCollection features,
      NeuralPredictionResult<NeuralForecast> forecast,
      NeuralPredictionResult<NeuralEvaluation> evaluation) {
    var history =
        forecast.value().map(value -> cumulativeHistory(features, value)).orElseGet(List::of);
    return new NeuralSnapshotResult(forecast, evaluation, history);
  }

  /** @return the outcomes without the chart data needed only during HTML rendering */
  public NeuralSnapshotResult withoutObservedHistory() {
    return observedHistory.isEmpty()
        ? this
        : new NeuralSnapshotResult(forecast, evaluation, List.of());
  }

  private static List<ObservedDay> cumulativeHistory(
      IssueFeatureCollection features, NeuralForecast forecast) {
    var rows = features.rows();
    if (rows.size() != forecast.observedReportCount()) {
      return List.of();
    }

    var reportCountsByDay = new TreeMap<Long, Integer>();
    for (var row : rows) {
      reportCountsByDay.merge(row.daysSinceStart(), 1, Integer::sum);
    }
    if (reportCountsByDay.isEmpty() || reportCountsByDay.lastKey() != forecast.lastObservedDay()) {
      return List.of();
    }

    var history = new ArrayList<ObservedDay>(reportCountsByDay.size());
    int total = 0;
    for (var entry : reportCountsByDay.entrySet()) {
      total += entry.getValue();
      history.add(new ObservedDay(entry.getKey(), total));
    }
    return history;
  }

  /** The cumulative number of observed reports at the end of one project day. */
  public static final class ObservedDay {
    private final long day;
    private final int cumulativeCount;

    private ObservedDay(long day, int cumulativeCount) {
      this.day = day;
      this.cumulativeCount = cumulativeCount;
    }

    /** @return the project day */
    public long day() {
      return day;
    }

    /** @return the observed cumulative report count */
    public int cumulativeCount() {
      return cumulativeCount;
    }
  }
}
