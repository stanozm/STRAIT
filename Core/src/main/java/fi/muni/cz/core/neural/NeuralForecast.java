package fi.muni.cz.core.neural;

import java.util.List;

/** A forecast of daily report counts returned by the neural service. */
public final class NeuralForecast {
  private final String modelId;
  private final String featureSet;
  private final String protocol;
  private final int lastObservedDay;
  private final int observedReportCount;
  private final List<DailyPrediction> days;

  /**
   * @param modelId model that produced the forecast
   * @param featureSet model's input feature set
   * @param protocol protocol used for the forecast
   * @param lastObservedDay final day of the observed history
   * @param observedReportCount number of reports in the observed history
   * @param days daily predictions in chronological order after the last observed day
   */
  public NeuralForecast(
      String modelId,
      String featureSet,
      String protocol,
      int lastObservedDay,
      int observedReportCount,
      List<DailyPrediction> days) {
    this.modelId = modelId;
    this.featureSet = featureSet;
    this.protocol = protocol;
    this.lastObservedDay = lastObservedDay;
    this.observedReportCount = observedReportCount;
    this.days = List.copyOf(days);
    if (this.days.isEmpty()) {
      throw new IllegalArgumentException("Neural forecast requires at least one forecast day");
    }
  }

  /** @return the model selected by the API */
  public String modelId() {
    return modelId;
  }

  /** @return the model feature set */
  public String featureSet() {
    return featureSet;
  }

  /** @return the forecast protocol reported by the API */
  public String protocol() {
    return protocol;
  }

  /** @return the last observed day index */
  public int lastObservedDay() {
    return lastObservedDay;
  }

  /** @return the number of observed reports used by the forecast API */
  public int observedReportCount() {
    return observedReportCount;
  }

  /** @return the predictions in forecast order */
  public List<DailyPrediction> days() {
    return days;
  }

  /** One day's predicted report count. */
  public static final class DailyPrediction {
    private final int day;
    private final double prediction;

    /**
     * @param day day index on the project timeline
     * @param prediction predicted report count
     */
    public DailyPrediction(int day, double prediction) {
      this.day = day;
      this.prediction = prediction;
    }

    /** @return the day index on the project timeline */
    public int day() {
      return day;
    }

    /** @return the predicted number of reports */
    public double prediction() {
      return prediction;
    }
  }
}
