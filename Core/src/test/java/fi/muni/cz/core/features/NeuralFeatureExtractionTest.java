package fi.muni.cz.core.features;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;

import fi.muni.cz.core.ArgsParser;
import fi.muni.cz.core.analysis.phases.dataprocessing.NeuralFeatureExtractionPhase;
import fi.muni.cz.core.analysis.phases.dataprocessing.TimeBetweenIssuesCalculationPhase;
import fi.muni.cz.core.dto.ReliabilityAnalysisDto;
import fi.muni.cz.dataprocessing.features.IssueFeatureExtractor;
import fi.muni.cz.dataprocessing.features.IssueFeatureRow;
import fi.muni.cz.dataprocessing.persistence.GeneralIssuesCollection;
import fi.muni.cz.dataprovider.GeneralIssue;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import org.testng.annotations.Test;

public class NeuralFeatureExtractionTest {
  private GeneralIssuesCollection collection(String name, List<GeneralIssue> issues) {
    var set = new GeneralIssuesCollection();
    set.setSnapshotName(name);
    set.setListOfGeneralIssues(issues);
    return set;
  }

  private List<GeneralIssue> fixture() {
    List<GeneralIssue> result = new ArrayList<>();
    Instant base = Instant.parse("2024-03-30T23:30:00Z");
    for (long hours : new long[] {0, 0, 49, 53}) {
      var issue = new GeneralIssue();
      issue.setCreatedAt(Date.from(base.plusSeconds(hours * 3600)));
      result.add(issue);
    }
    return result;
  }

  @Test
  public void phaseKeepsCollectionsSeparateAndClearsTransientData() {
    var dto = new ReliabilityAnalysisDto(null);
    var malformed = new GeneralIssue();
    malformed.setCreatedAt(new Date(0));
    malformed.setLabels(Collections.singletonList(null));
    dto.setIssueReportSets(
        List.of(
            collection("a", fixture()),
            collection("malformed", List.of(malformed)),
            collection("b", fixture().subList(2, 4)),
            collection("empty", List.of())));
    assertSame(new NeuralFeatureExtractionPhase(new IssueFeatureExtractor()).execute(dto), dto);
    var results = dto.getNeuralFeatureResults();
    assertEquals(results.size(), 4);
    assertEquals(results.get(0).projectId(), "a");
    assertTrue(results.get(0).features().isPresent());
    assertEquals(results.get(1).projectId(), "malformed");
    assertTrue(results.get(1).features().isEmpty());
    assertTrue(results.get(1).failureMessage().orElseThrow().contains("null entries"));
    var recovered = results.get(2);
    assertEquals(recovered.projectId(), "b");
    var recoveredRows = recovered.features().orElseThrow().rows();
    assertEquals(recoveredRows.stream().map(IssueFeatureRow::tbf).toList(), List.of(0, 4));
    assertEquals(recoveredRows.stream().map(IssueFeatureRow::activeIssues).toList(), List.of(0L, 1L));

    assertEquals(results.get(3).projectId(), "empty");
    assertTrue(results.get(3).features().orElseThrow().rows().isEmpty());
    dto.clearIssueReportsAndDataPoints();
    assertTrue(dto.getNeuralFeatureResults().isEmpty());
  }

  @Test
  public void fallsBackFromSnapshotNameToProjectUrlThenProjectName() {
    var dto = new ReliabilityAnalysisDto(null);
    var projectUrl = "https://github.com/example/project";
    dto.setProjectUrl(projectUrl);
    dto.setProjectName("example-project");
    var issues = fixture();
    dto.setIssueReportSets(
        List.of(
            collection("named snapshot", issues),
            collection(" ", issues),
            collection(null, issues)));
    var phase = new NeuralFeatureExtractionPhase(new IssueFeatureExtractor());

    phase.execute(dto);

    var results = dto.getNeuralFeatureResults();
    assertEquals(results.get(0).projectId(), "named snapshot");
    assertEquals(results.get(1).projectId(), projectUrl);
    assertEquals(results.get(2).projectId(), projectUrl);

    dto.setProjectUrl(" ");
    phase.execute(dto);

    assertEquals(dto.getNeuralFeatureResults().get(2).projectId(), "example-project");
  }

  @Test
  public void neuralExtractionUsesHoursWhenClassicalAnalysisUsesDays() throws Exception {
    var args = new ArgsParser();
    args.parse(
        new String[] {
          "-url",
          "https://github.com/example/project",
          "--neuralApiUrl",
          "http://localhost:8000",
          "-tb",
          "Days"
        });
    var dto = new ReliabilityAnalysisDto(args);
    dto.setIssueReportSets(List.of(collection("fixture", fixture())));

    new TimeBetweenIssuesCalculationPhase(args.getOptionValueTimeBetweenIssuesUnit()).execute(dto);
    new NeuralFeatureExtractionPhase(new IssueFeatureExtractor()).execute(dto);

    assertEquals(dto.getTimeBetweenDefectsUnit(), "Days");
    var classicalGaps = dto.getTimeBetweenDefectsCollections().getFirst().getDataPoints();
    assertEquals(classicalGaps.get(2).getSecond().intValue(), 2);
    var features = dto.getNeuralFeatureResults().getFirst().features().orElseThrow();
    assertEquals(features.settings().tbfUnit(), "Hours");
    assertEquals(features.rows().get(2).tbf(), 49);
    assertEquals(features.rows().get(3).lagTbf1(), 49);
  }
}
