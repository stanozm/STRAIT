package fi.muni.cz.dataprocessing.features;

/** The per-issue values required by the neural prediction service. */
public final class IssueFeatureRow {
  private final long daysSinceStart;
  private final int tbf;
  private final long daysSinceLastFailure;
  private final int titleLength;
  private final int descriptionLength;
  private final long activeIssues;
  private final int dayOfWeek;
  private final int isWeekend;
  private final int lagTbf1;
  private final int lagTbf2;
  private final int lagTbf3;
  private final double rollingStdTbf;

  /**
   * Create a feature row for one issue.
   *
   * @param daysSinceStart day index relative to the first issue
   * @param tbf elapsed time since the preceding issue in the extraction unit
   * @param daysSinceLastFailure days since the previous issue identified as a defect
   * @param titleLength length of the issue title
   * @param descriptionLength length of the issue description
   * @param activeIssues number of earlier issues still open at creation
   * @param dayOfWeek day of the week in Java Calendar numbering
   * @param isWeekend one for Saturday or Sunday, otherwise zero
   * @param lagTbf1 TBF one issue back
   * @param lagTbf2 TBF two issues back
   * @param lagTbf3 TBF three issues back
   * @param rollingStdTbf rolling sample standard deviation of TBF
   */
  public IssueFeatureRow(
      long daysSinceStart,
      int tbf,
      long daysSinceLastFailure,
      int titleLength,
      int descriptionLength,
      long activeIssues,
      int dayOfWeek,
      int isWeekend,
      int lagTbf1,
      int lagTbf2,
      int lagTbf3,
      double rollingStdTbf) {
    this.daysSinceStart = daysSinceStart;
    this.tbf = tbf;
    this.daysSinceLastFailure = daysSinceLastFailure;
    this.titleLength = titleLength;
    this.descriptionLength = descriptionLength;
    this.activeIssues = activeIssues;
    this.dayOfWeek = dayOfWeek;
    this.isWeekend = isWeekend;
    this.lagTbf1 = lagTbf1;
    this.lagTbf2 = lagTbf2;
    this.lagTbf3 = lagTbf3;
    this.rollingStdTbf = rollingStdTbf;
  }

  /** @return daysSinceStart. */
  public long daysSinceStart() {
    return daysSinceStart;
  }

  /** @return tbf. */
  public int tbf() {
    return tbf;
  }

  /** @return daysSinceLastFailure. */
  public long daysSinceLastFailure() {
    return daysSinceLastFailure;
  }

  /** @return titleLength. */
  public int titleLength() {
    return titleLength;
  }

  /** @return descriptionLength. */
  public int descriptionLength() {
    return descriptionLength;
  }

  /** @return activeIssues. */
  public long activeIssues() {
    return activeIssues;
  }

  /** @return dayOfWeek. */
  public int dayOfWeek() {
    return dayOfWeek;
  }

  /** @return isWeekend. */
  public int isWeekend() {
    return isWeekend;
  }

  /** @return lagTbf1. */
  public int lagTbf1() {
    return lagTbf1;
  }

  /** @return lagTbf2. */
  public int lagTbf2() {
    return lagTbf2;
  }

  /** @return lagTbf3. */
  public int lagTbf3() {
    return lagTbf3;
  }

  /** @return rollingStdTbf. */
  public double rollingStdTbf() {
    return rollingStdTbf;
  }
}
