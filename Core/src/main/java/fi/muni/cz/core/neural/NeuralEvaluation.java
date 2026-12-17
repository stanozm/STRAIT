package fi.muni.cz.core.neural;

import java.util.List;

/** Actual and predicted daily reports on a held-out historical interval. */
public final class NeuralEvaluation {
  private final String modelId;
  private final String featureSet;
  private final String protocol;
  private final double mae;
  private final double rmse;
  private final List<EvaluatedDay> days;

  /**
   * @param modelId model that produced the evaluation
   * @param featureSet model's input feature set
   * @param protocol protocol used for the evaluation
   * @param mae mean absolute error over the evaluated days
   * @param rmse root mean squared error over the evaluated days
   * @param days nonempty list of evaluated days in chronological order
   */
  public NeuralEvaluation(
      String modelId,
      String featureSet,
      String protocol,
      double mae,
      double rmse,
      List<EvaluatedDay> days) {
    this.modelId = modelId;
    this.featureSet = featureSet;
    this.protocol = protocol;
    this.mae = mae;
    this.rmse = rmse;
    this.days = List.copyOf(days);
    if (this.days.isEmpty()) {
      throw new IllegalArgumentException("Neural evaluation requires at least one held-out day");
    }
  }

  /** @return the model used for the historical evaluation */
  public String modelId() {
    return modelId;
  }

  /** @return the model's input feature set */
  public String featureSet() {
    return featureSet;
  }

  /** @return the API's evaluation protocol */
  public String protocol() {
    return protocol;
  }

  /** @return mean absolute error over the held-out days */
  public double mae() {
    return mae;
  }

  /** @return root mean squared error over the held-out days */
  public double rmse() {
    return rmse;
  }

  /** @return the first held-out project day */
  public int firstDay() {
    return days.getFirst().day();
  }

  /** @return the final held-out project day */
  public int lastDay() {
    return days.getLast().day();
  }

  /** @return the held-out days in chronological order */
  public List<EvaluatedDay> days() {
    return days;
  }

  /** Observed and predicted report counts for one held-out day. */
  public static final class EvaluatedDay {
    private final int day;
    private final double target;
    private final double prediction;

    /**
     * @param day day index on the project timeline
     * @param target observed report count
     * @param prediction predicted report count
     */
    public EvaluatedDay(int day, double target, double prediction) {
      this.day = day;
      this.target = target;
      this.prediction = prediction;
    }

    /** @return the day index on the project timeline */
    public int day() {
      return day;
    }

    /** @return the number of reports observed on this day */
    public double target() {
      return target;
    }

    /** @return the final one-day-ahead prediction */
    public double prediction() {
      return prediction;
    }
  }
}
