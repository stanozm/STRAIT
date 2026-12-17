package fi.muni.cz.dataprocessing.features;

import java.util.List;
import java.util.Objects;

/** Immutable feature rows and extraction settings for one STRAIT snapshot. */
public final class IssueFeatureCollection {
  private static final String SCHEMA_VERSION = "neural-issue-features-v1";
  private final FeatureExtractionSettings settings;
  private final List<IssueFeatureRow> rows;

  /**
   * Create a feature collection without retaining the source issue list.
   *
   * @param settings used to calculate the features
   * @param rows extracted features in issue order
   */
  public IssueFeatureCollection(FeatureExtractionSettings settings, List<IssueFeatureRow> rows) {
    this.settings = Objects.requireNonNull(settings);
    this.rows = List.copyOf(rows);
  }

  /** @return the extraction settings. */
  public FeatureExtractionSettings settings() {
    return settings;
  }

  /** @return the feature rows. */
  public List<IssueFeatureRow> rows() {
    return rows;
  }

  /** @return the extraction schema version. */
  public String schemaVersion() {
    return SCHEMA_VERSION;
  }
}
