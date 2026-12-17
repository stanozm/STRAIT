package fi.muni.cz.dataprocessing.features;

import fi.muni.cz.dataprocessing.issuesprocessing.modeldata.IssuesCounter;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Calculation settings for issue features. */
public final class FeatureExtractionSettings {
  private static final Set<String> SUPPORTED_TBF_UNITS =
      Set.of(
          IssuesCounter.SECONDS,
          IssuesCounter.MINUTES,
          IssuesCounter.HOURS,
          IssuesCounter.DAYS,
          IssuesCounter.WEEKS);

  private final String tbfUnit;
  private final ZoneId zoneId;
  private final Locale labelLocale;

  /**
   * @param tbfUnit unit used to measure elapsed time between issue reports
   * @param zoneId time zone used to determine weekdays and weekends
   * @param labelLocale locale used to lowercase labels before matching defect keywords
   */
  public FeatureExtractionSettings(String tbfUnit, ZoneId zoneId, Locale labelLocale) {
    this.tbfUnit = Objects.requireNonNull(tbfUnit);
    this.zoneId = Objects.requireNonNull(zoneId);
    this.labelLocale = Objects.requireNonNull(labelLocale);
    if (!SUPPORTED_TBF_UNITS.contains(tbfUnit)) {
      throw new IllegalArgumentException("Unsupported TBF unit: " + tbfUnit);
    }
  }

  /** @return the TBF unit. */
  public String tbfUnit() {
    return tbfUnit;
  }

  /** @return the timezone. */
  public ZoneId zoneId() {
    return zoneId;
  }

  /** @return the label-normalization locale. */
  public Locale labelLocale() {
    return labelLocale;
  }
}
