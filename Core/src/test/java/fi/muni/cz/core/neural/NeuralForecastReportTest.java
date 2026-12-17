package fi.muni.cz.core.neural;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.testng.Assert.*;

import fi.muni.cz.core.ArgsParser;
import fi.muni.cz.core.analysis.phases.dataprocessing.NeuralFeatureExtractionPhase;
import fi.muni.cz.core.analysis.phases.modelfitting.TrendTestResult;
import fi.muni.cz.core.analysis.phases.output.writers.HtmlReportWriter;
import fi.muni.cz.core.analysis.phases.output.writers.ModelResult;
import fi.muni.cz.core.analysis.phases.prediction.NeuralPredictionPhase;
import fi.muni.cz.core.dto.DataPointCollection;
import fi.muni.cz.core.dto.ReliabilityAnalysisDto;
import fi.muni.cz.dataprocessing.features.FeatureExtractionSettings;
import fi.muni.cz.dataprocessing.features.IssueFeatureCollection;
import fi.muni.cz.dataprocessing.features.IssueFeatureExtractor;
import fi.muni.cz.dataprocessing.persistence.GeneralIssuesCollection;
import fi.muni.cz.dataprovider.GeneralIssue;
import fi.muni.cz.models.LogLogisticModelImpl;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.apache.commons.math3.util.Pair;
import org.testng.annotations.Test;

public class NeuralForecastReportTest {
  @Test
  public void rendersForecastAndEvaluationPerSnapshot() throws Exception {
    var dto = reportData();
    var args = new ArgsParser();
    args.parse(new String[] {"-url", "https://github.com/example/repo", "-e", "-fc"});
    dto.setConfiguration(args);
    var forecast =
        new NeuralForecast(
            "LSTM",
            "test-features",
            "forecast_v1",
            3,
            10,
            List.of(
                new NeuralForecast.DailyPrediction(4, 1.25),
                new NeuralForecast.DailyPrediction(5, 0.0),
                new NeuralForecast.DailyPrediction(6, 2.5)));
    var failed =
        NeuralPredictionResult.<NeuralForecast>failure(
            "snapshot B", "Forecast API returned HTTP 422: <invalid row>");
    var features = featuresForProjectDays(0, 0, 0, 0, 0, 2, 2, 3, 3, 3);

    var evaluation =
        new NeuralEvaluation(
            "LSTM",
            "test-features",
            "final_v1",
            0.25,
            0.3536,
            List.of(
                new NeuralEvaluation.EvaluatedDay(2, 0, 0.5),
                new NeuralEvaluation.EvaluatedDay(3, 1, 1)));
    dto.setNeuralSnapshotResults(
        List.of(
            new NeuralSnapshotResult(
                failed, NeuralPredictionResult.success("snapshot B", evaluation), List.of()),
            NeuralSnapshotResult.fromPredictions(
                features,
                NeuralPredictionResult.success("snapshot <A>", forecast),
                NeuralPredictionResult.failure(
                    "snapshot <A>", "Evaluation API returned HTTP 422"))));

    String html = render(dto);
    String evaluationSection = section(html, "neural-evaluation-title");
    assertTrue(
        evaluationSection.contains("<h3 id=\"neural-evaluation-title\">Neural evaluation</h3>"));
    assertTrue(evaluationSection.contains("held out from this run’s fine-tuning"));
    assertTrue(
        evaluationSection.contains(
            "The closed-issue filter uses issue status at collection time."));

    String acceptedEvaluation = snapshotPanel(evaluationSection, "snapshot B");
    assertTrue(acceptedEvaluation.contains("<b>Protocol:</b> final_v1<br>"));
    assertTrue(acceptedEvaluation.contains("2–3"));
    assertTrue(acceptedEvaluation.contains("<b>MAE:</b> " + formatReportCount(0.25) + " reports/day"));
    assertTrue(
        acceptedEvaluation.contains("<b>RMSE:</b> " + formatReportCount(0.3536) + " reports/day"));
    assertTrue(acceptedEvaluation.contains("Show cumulative counts within the held-out window"));
    assertTrue(acceptedEvaluation.contains("data-days=\"[[2,0,0.5],[3,1,1]]\""));
    assertFalse(acceptedEvaluation.contains("Neural evaluation failed."));

    String rejectedEvaluation = snapshotPanel(evaluationSection, "snapshot &lt;A&gt;");
    assertTrue(rejectedEvaluation.contains("Neural evaluation failed."));
    assertTrue(rejectedEvaluation.contains("Evaluation API returned HTTP 422"));
    assertFalse(rejectedEvaluation.contains("data-days="));

    String forecastSection = section(html, "neural-forecast-title");
    assertTrue(forecastSection.contains("Neural forecasts"));

    String acceptedForecast = snapshotPanel(forecastSection, "snapshot &lt;A&gt;");
    assertTrue(acceptedForecast.contains("<b>Protocol:</b> forecast_v1<br>"));
    assertTrue(acceptedForecast.contains("data-origin=\"3\""));
    assertTrue(acceptedForecast.contains("data-observed=\"10\""));
    assertTrue(acceptedForecast.contains("data-history=\"[[0,5],[2,7],[3,10]]\""));
    assertTrue(acceptedForecast.contains("Cumulative reports (observed + predicted)"));
    assertFalse(acceptedForecast.contains("Neural forecast failed."));
    assertDay(acceptedForecast, 4, "1.25", "11.25");
    assertDay(acceptedForecast, 5, "0", "11.25");
    assertDay(acceptedForecast, 6, "2.5", "13.75");

    String rejectedForecast = snapshotPanel(forecastSection, "snapshot B");
    assertTrue(rejectedForecast.contains("Neural forecast failed."));
    assertTrue(rejectedForecast.contains("HTTP 422: &lt;invalid row&gt;"));
    assertFalse(rejectedForecast.contains("<table"));
    assertFalse(rejectedForecast.contains("data-origin="));
    assertTrue(html.contains("Comparison of 1 models"));
  }

  @Test
  public void forecastUsesObservedTotalWithoutChartHistory() throws Exception {
    var dto = reportData();
    String snapshot = "snapshot without history";
    var forecast =
        new NeuralForecast(
            "LSTM",
            "test-features",
            "forecast",
            3,
            10,
            List.of(new NeuralForecast.DailyPrediction(4, 1.25)));
    dto.setNeuralSnapshotResults(
        List.of(
            NeuralSnapshotResult.fromPredictions(
                featuresForProjectDays(0),
                NeuralPredictionResult.success(snapshot, forecast),
                NeuralPredictionResult.failure(snapshot, "Evaluation unavailable"))));

    String panel = snapshotPanel(section(render(dto), "neural-forecast-title"), snapshot);
    assertTrue(panel.contains("data-observed=\"10\""));
    assertTrue(panel.contains("data-history=\"[]\""));
    assertFalse(panel.contains("The gray line shows observed counts."));
    assertDay(panel, 4, "1.25", "11.25");
  }

  @Test
  public void extractionFailureAppearsAlongsideClassicalStatistics() throws Exception {
    var dto = reportData();
    var snapshot = dto.getIssueReportSets().getFirst();
    snapshot.setSnapshotName("bad snapshot");
    var issue = new GeneralIssue();
    issue.setCreatedAt(new Date(0));
    issue.setLabels(Collections.singletonList(null));
    snapshot.setListOfGeneralIssues(List.of(issue));

    var model = configureClassicalModel(dto, "GO", "fixture");
    model.setGoodnessOfFitData(Map.of("GO AIC = ", "17.5"));

    var client = mock(NeuralPredictionClient.class);
    new NeuralFeatureExtractionPhase(new IssueFeatureExtractor()).execute(dto);
    new NeuralPredictionPhase(client, 1).execute(dto);
    verifyNoInteractions(client);

    String html = render(dto);
    assertTrue(html.contains("Snapshot: bad snapshot"));
    assertTrue(html.contains("Neural forecast failed."));
    assertTrue(html.contains("Neural evaluation failed."));
    assertTrue(
        html.contains(
            "Neural feature extraction failed: Issue labels must not contain null entries"));
    assertTrue(html.contains("GO AIC = 17.5"));
  }

  @Test
  public void classicalReportOmitsNeuralSectionWhenThereAreNoOutcomes() throws Exception {
    String html = render(reportData());
    assertFalse(html.contains("Neural forecasts"));
    assertFalse(html.contains("id=\"neural-evaluation-title\""));
    assertTrue(html.contains("Comparison of 1 models"));
  }

  @Test
  public void escapesRepositoryMetadataAndUsesJavaScriptStringEscapingForChartLabels()
      throws Exception {
    var dto = reportData();
    dto.setProjectDescription("A <sample> & \"description\"");
    configureClassicalModel(
        dto, "GO's curve", "x<html><sup>2</sup></html> & y<sub>1</sub><br>done");

    String html = render(dto);
    assertTrue(html.contains("A &lt;sample&gt; &amp; &quot;description&quot;"));
    assertTrue(html.contains("x<sup>2</sup> &amp; y<sub>1</sub><br>done"));
    assertTrue(html.contains("['GO\\'s curve',"));
  }

  @Test
  public void rendersLogLogisticFormulaWithFractionSlash() throws Exception {
    var dto = reportData();
    var logLogistic = new LogLogisticModelImpl(List.of(), List.of(), null);
    configureClassicalModel(dto, logLogistic.getModelName(), logLogistic.getTextFormOfTheFunction());

    String html = render(dto);
    assertTrue(html.contains("</sup>⁄<sub>"));
    assertFalse(html.contains("&amp;frasl;"));
  }

  private static String section(String html, String headingId) {
    var section =
        Pattern.compile(
                Pattern.quote("<section aria-labelledby=\"" + headingId + "\">")
                    + "(.*?)</section>",
                Pattern.DOTALL)
            .matcher(html);
    assertTrue(section.find(), "Missing report section " + headingId);
    return section.group(1);
  }

  private static String snapshotPanel(String section, String escapedSnapshotName) {
    var panel =
        Pattern.compile(
                "<article\\b[^>]*>\\s*"
                    + Pattern.quote("<h4>Snapshot: " + escapedSnapshotName + "</h4>")
                    + "(.*?)</article>",
                Pattern.DOTALL)
            .matcher(section);
    assertTrue(panel.find(), "Missing panel for " + escapedSnapshotName);
    return panel.group(1);
  }

  private static void assertDay(String forecastPanel, int day, String daily, String cumulative) {
    var row =
        Pattern.compile(
                "<tr\\b([^>]*)>\\s*"
                    + Pattern.quote("<th scope=\"row\">" + day + "</th>")
                    + "\\s*<td>([^<]*)</td>\\s*<td>([^<]*)</td>\\s*</tr>")
            .matcher(forecastPanel);
    assertTrue(row.find(), "Missing forecast row for day " + day);

    String attributes = row.group(1).replaceAll("\\s+", " ") + " ";
    assertTrue(attributes.contains(" data-day=\"" + day + "\" "), "Chart day for row " + day);
    assertTrue(
        attributes.contains(" data-prediction=\"" + daily + "\" "),
        "Daily chart value for day " + day);
    assertTrue(
        attributes.contains(" data-cumulative=\"" + cumulative + "\" "),
        "Cumulative chart value for day " + day);

    assertEquals(
        row.group(2).strip(),
        formatReportCount(Double.parseDouble(daily)),
        "Displayed daily value for day " + day);
    assertEquals(
        row.group(3).strip(),
        formatReportCount(Double.parseDouble(cumulative)),
        "Displayed cumulative value for day " + day);
  }

  private static String formatReportCount(double count) {
    return new DecimalFormat("0.####", DecimalFormatSymbols.getInstance(Locale.getDefault()))
        .format(count);
  }

  private static IssueFeatureCollection featuresForProjectDays(int... days) {
    var issues = new ArrayList<GeneralIssue>();
    for (int day : days) {
      var issue = new GeneralIssue();
      issue.setCreatedAt(new Date(day * 86_400_000L));
      issues.add(issue);
    }
    return new IssueFeatureExtractor()
        .extract(issues, new FeatureExtractionSettings("Hours", ZoneOffset.UTC, Locale.US));
  }

  private static ModelResult configureClassicalModel(
      ReliabilityAnalysisDto dto, String name, String formula) {
    var model = dto.getModelResults().getFirst().getFirst();
    model.setModelName(name);
    model.setIgnoredModel(false);
    model.setFunctionTextForm(formula);
    model.setModelParameters(Map.of("a", 1.0));
    model.setIssuesPrediction(List.of(new Pair<>(0, 1)));
    dto.setSolver("Least Squares");
    return model;
  }

  private static String render(ReliabilityAnalysisDto dto) throws Exception {
    String reportName = "neural-report-test-" + UUID.randomUUID();
    dto.setProjectName(reportName);
    Path report = Path.of("output", reportName + ".html");
    try {
      new HtmlReportWriter().writeOutputDataToFile(dto);
      return Files.readString(report);
    } finally {
      Files.deleteIfExists(report);
    }
  }

  private static ReliabilityAnalysisDto reportData() {
    var dto = new ReliabilityAnalysisDto(null);
    dto.setProjectName("Example");
    dto.setProjectUrl("https://github.com/example/repo");
    dto.setProjectUser("example");
    dto.setProjectDescription("Report test");
    dto.setProjectFirstPushedAt(new Date(0));
    dto.setProjectLastPushedAt(new Date(0));
    dto.setReleases(List.of());
    dto.setIssueReportSets(List.of(new GeneralIssuesCollection()));
    dto.setIssueProcessingResults(List.of());
    dto.setTrendTestResults(List.of(new TrendTestResult()));
    var points = new DataPointCollection();
    points.setDataPoints(List.of(new Pair<>(0, 0)));
    dto.setTimeBetweenDefectsCollections(List.of(points));
    dto.setTimeBetweenDefectsUnit("Hours");
    dto.setCumulativeIssueReportCollections(List.of(points));
    dto.setCumulativeTimePeriodUnit("Days");
    var model = new ModelResult();
    model.setModelName("GO");
    model.setIgnoredModel(true);
    dto.setModelResults(List.of(List.of(model)));
    return dto;
  }
}
