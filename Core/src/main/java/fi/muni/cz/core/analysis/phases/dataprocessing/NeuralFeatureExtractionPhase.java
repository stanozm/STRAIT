package fi.muni.cz.core.analysis.phases.dataprocessing;

import static fi.muni.cz.dataprocessing.issuesprocessing.modeldata.IssuesCounter.HOURS;

import fi.muni.cz.core.analysis.phases.ReliabilityAnalysisPhase;
import fi.muni.cz.core.dto.ReliabilityAnalysisDto;
import fi.muni.cz.core.neural.NeuralFeatureExtractionResult;
import fi.muni.cz.dataprocessing.features.FeatureExtractionSettings;
import fi.muni.cz.dataprocessing.features.IssueFeatureExtractor;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Objects;

/** Prepares neural features and records malformed snapshots without stopping analysis. */
public final class NeuralFeatureExtractionPhase implements ReliabilityAnalysisPhase {
  private final IssueFeatureExtractor extractor;
  private final FeatureExtractionSettings settings;

  /**
   * Create the optional extraction phase.
   *
   * @param extractor feature calculation service
   */
  //the HOURS is hardcoded because neural models are trained on TBF in hours only
  public NeuralFeatureExtractionPhase(IssueFeatureExtractor extractor) {
    this.extractor = Objects.requireNonNull(extractor);
    this.settings = 
        new FeatureExtractionSettings(HOURS, ZoneId.systemDefault(), Locale.getDefault());
  }

  @Override
  public ReliabilityAnalysisDto execute(ReliabilityAnalysisDto dto) {
    var results = new ArrayList<NeuralFeatureExtractionResult>();
    for (var snapshot : dto.getIssueReportSets()) {
      String projectId = projectId(dto, snapshot.getSnapshotName());
      try {
        var features = extractor.extract(snapshot.getListOfGeneralIssues(), settings);
        results.add(NeuralFeatureExtractionResult.success(projectId, features));
      } catch (IllegalArgumentException error) {
        results.add(
            NeuralFeatureExtractionResult.failure(
                projectId, "Neural feature extraction failed: " + error.getMessage()));
      }
    }
    dto.setNeuralFeatureResults(results);
    return dto;
  }

  private String projectId(ReliabilityAnalysisDto dto, String snapshotName) {
    if (snapshotName != null && !snapshotName.isBlank()) {
      return snapshotName;
    }
    String url = dto.getProjectUrl();
    if (url != null && !url.isBlank()) {
      return url;
    }
    return dto.getProjectName();
  }
}
