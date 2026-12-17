package fi.muni.cz.core.executions;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import com.opencsv.CSVReader;
import fi.muni.cz.core.analysis.ReliabilityAnalysis;
import fi.muni.cz.core.analysis.phases.dataprocessing.NeuralFeatureExtractionPhase;
import fi.muni.cz.core.analysis.phases.modelfitting.TrendTestResult;
import fi.muni.cz.core.analysis.phases.output.HtmlReportOutputPhase;
import fi.muni.cz.core.analysis.phases.output.writers.CsvFileBatchAnalysisReportWriter;
import fi.muni.cz.core.analysis.phases.output.writers.ModelResult;
import fi.muni.cz.core.analysis.phases.prediction.NeuralPredictionPhase;
import fi.muni.cz.core.dto.DataPointCollection;
import fi.muni.cz.core.dto.ReliabilityAnalysisDto;
import fi.muni.cz.core.neural.NeuralApiException;
import fi.muni.cz.core.neural.NeuralEvaluation;
import fi.muni.cz.core.neural.NeuralForecast;
import fi.muni.cz.core.neural.NeuralPredictionClient;
import fi.muni.cz.dataprocessing.features.IssueFeatureExtractor;
import fi.muni.cz.dataprocessing.persistence.GeneralIssuesCollection;
import fi.muni.cz.dataprovider.GeneralIssue;
import java.io.File;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.apache.commons.math3.util.Pair;
import org.testng.annotations.Test;

public class BatchReportOutputTest {
  @Test
  public void writesNeuralHtmlAndPreservesClassicalCsvRowsAfterCleanup() throws Exception {
    Path directory = Files.createTempDirectory("strait-batch-report-test");
    Path log = directory.resolve("batch.log");
    Path csv = directory.resolve("batchAnalysisReport.csv");
    Path firstHtml = directory.resolve("output/alpha.html");
    Path secondHtml = directory.resolve("output/beta.html");
    try (AutoCloseable cleanup = () -> deleteReportFiles(directory, firstHtml, secondHtml, csv, log)) {
      var process =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                  "-cp", testClasspath(), BatchReportOutputTest.class.getName())
              .directory(directory.toFile())
              .redirectErrorStream(true)
              .redirectOutput(log.toFile())
              .start();
      try (AutoCloseable stopProcess = () -> {
        if (process.isAlive()) {
          process.destroyForcibly().waitFor();
        }
      }) {
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Batch report process timed out");
        assertEquals(process.exitValue(), 0, Files.readString(log));
      }

      assertNeuralHtml(firstHtml, "alpha", "1", "[[0,1],[3,2]]");
      assertNeuralHtml(secondHtml, "beta", "1.5", "[[0,1],[1,2],[3,3]]");

      try (var reader = new CSVReader(Files.newBufferedReader(csv))) {
        var rows = reader.readAll().stream().map(Arrays::asList).toList();
        assertEquals(
            rows,
            List.of(
                List.of("Project name", "Issue amount", "Trend test", "GO AIC", "GO MSE", "Retained"),
                List.of("alpha", "2", "false", "10.5", "0.25", "2"),
                List.of("beta", "3", "true", "12.5", "0.75", "3")));
      }
    }
  }

  private static void deleteReportFiles(
      Path directory, Path firstHtml, Path secondHtml, Path csv, Path log) throws IOException {
    for (Path path :
        List.of(
            firstHtml, secondHtml, directory.resolve("output"), csv, directory.resolve("log.out"),
            log, directory)) {
      Files.deleteIfExists(path);
    }
  }

  private static String testClasspath() throws Exception {
    var entries = new LinkedHashSet<String>();
    // Surefire can load test dependencies through a separate loader from the Maven launcher.
    for (ClassLoader loader = BatchReportOutputTest.class.getClassLoader();
        loader != null;
        loader = loader.getParent()) {
      if (loader instanceof URLClassLoader urlLoader) {
        for (var url : urlLoader.getURLs()) {
          if ("file".equals(url.getProtocol())) {
            entries.add(Path.of(url.toURI()).toAbsolutePath().toString());
          }
        }
      }
    }
    String[] launcherClasspath =
        System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator));
    for (String entry : launcherClasspath) {
      entries.add(Path.of(entry).toAbsolutePath().toString());
    }
    return String.join(File.pathSeparator, entries);
  }

  private static void assertNeuralHtml(Path path, String project, String prediction, String history)
      throws IOException {
    String html = Files.readString(path);
    String evaluation = onlySnapshotPanel(html, "evaluation", project, path);
    String forecast = onlySnapshotPanel(html, "forecast", project, path);
    assertTrue(
        evaluation.contains("data-days=\"[[2,0," + prediction + "],[3,1,1]]\""),
        "Missing evaluation in " + path);
    assertTrue(forecast.contains("data-history=\"" + history + "\""), "Missing history in " + path);
    assertTrue(
        forecast.contains("data-prediction=\"" + prediction + "\""), "Missing forecast in " + path);
  }

  private static String onlySnapshotPanel(String html, String task, String project, Path path) {
    var section =
        Pattern.compile(
                "<section aria-labelledby=\"neural-" + task + "-title\">(.*?)</section>",
                Pattern.DOTALL)
            .matcher(html);
    assertTrue(section.find(), "Missing " + task + " section in " + path);
    String panel = section.group(1);
    assertFalse(section.find(), "Duplicate " + task + " section in " + path);
    assertEquals(
        Pattern.compile("<article ").matcher(panel).results().count(),
        1L,
        "Expected one " + task + " panel in " + path);
    assertTrue(
        panel.contains("<h4>Snapshot: " + project + "</h4>"),
        "Wrong snapshot in " + task + " panel in " + path);
    return panel;
  }

  public static void main(String[] args) throws NeuralApiException {
    var results =
        BatchExecution.runAnalyses(
            List.of(
                reportAnalysis("alpha", List.of(1, 4), false, "10.5", "0.25"),
                reportAnalysis("beta", List.of(1, 2, 4), true, "12.5", "0.75")),
            null);
    for (var dto : results) {
      assertTrue(dto.getNeuralFeatureResults().isEmpty());
      assertTrue(dto.getNeuralSnapshotResults().isEmpty());
      assertTrue(dto.getIssueReportSets().isEmpty());
    }
    new CsvFileBatchAnalysisReportWriter().writeBatchOutputDataToFile(results);
  }

  private static ReliabilityAnalysis reportAnalysis(
      String project, List<Integer> issueDates, boolean trendFound, String aic, String mse)
      throws NeuralApiException {
    int issueCount = issueDates.size();
    double prediction = issueCount / 2.0;
    var client = mock(NeuralPredictionClient.class);
    when(client.forecast(
            eq(project), argThat(features -> features.rows().size() == issueCount), eq(1)))
        .thenReturn(
            new NeuralForecast(
                "test-model", "test-features", "forecast", 3, issueCount,
                List.of(new NeuralForecast.DailyPrediction(4, prediction))));
    when(client.evaluate(eq(project), argThat(features -> features.rows().size() == issueCount)))
        .thenReturn(
            new NeuralEvaluation(
                "test-model", "test-features", "eval", prediction / 2, prediction / Math.sqrt(2),
                List.of(
                    new NeuralEvaluation.EvaluatedDay(2, 0, prediction),
                    new NeuralEvaluation.EvaluatedDay(3, 1, 1))));
    return new ReliabilityAnalysis(
        List.of(
            dto -> {
              var snapshot = new GeneralIssuesCollection();
              snapshot.setSnapshotName(project);
              snapshot.setListOfGeneralIssues(
                  issueDates.stream().map(BatchReportOutputTest::issue).toList());
              dto.setIssueReportSets(List.of(snapshot));
              dto.setProjectName(project);
              dto.setProjectUrl("https://example.test/" + project);
              dto.setProjectUser("test-user");
              dto.setProjectDescription("Batch report fixture");
              dto.setProjectFirstPushedAt(new Date(0));
              dto.setProjectLastPushedAt(new Date(0));
              dto.setReleases(List.of());
              return dto;
            },
            new NeuralFeatureExtractionPhase(new IssueFeatureExtractor()),
            dto -> withClassicalResults(dto, issueCount, trendFound, aic, mse),
            new NeuralPredictionPhase(client, 1),
            new HtmlReportOutputPhase()));
  }

  private static ReliabilityAnalysisDto withClassicalResults(
      ReliabilityAnalysisDto dto, int issueCount, boolean trendFound, String aic, String mse) {
    var trend = new TrendTestResult();
    trend.setTrendFound(trendFound);
    dto.setTrendTestResults(List.of(trend));
    dto.setIssueReportAmountBeforeProcessing(issueCount);
    dto.setIssueReportAmountAfterProcessing(issueCount);
    dto.setIssueProcessingResults(List.of(Map.of("Retained", String.valueOf(issueCount))));
    var points = new DataPointCollection();
    points.setDataPoints(List.of(new Pair<>(0, 1)));
    dto.setTimeBetweenDefectsCollections(List.of(points));
    dto.setTimeBetweenDefectsUnit("Hours");
    dto.setCumulativeIssueReportCollections(List.of(points));
    dto.setCumulativeTimePeriodUnit("Days");
    var model = new ModelResult();
    model.setModelName("GO");
    model.setIgnoredModel(false);
    model.setFunctionTextForm("a * (1 - exp(-b*t))");
    model.setModelParameters(Map.of("a", 3.0, "b", 0.1));
    model.setGoodnessOfFitData(Map.of("GO AIC", aic));
    model.setPredictiveAccuracyData(Map.of("GO MSE", mse));
    model.setIssuesPrediction(List.of(new Pair<>(0, 1)));
    dto.setSolver("test solver");
    dto.setModelResults(List.of(List.of(model)));
    return dto;
  }

  private static GeneralIssue issue(int dayOfMonth) {
    var issue = new GeneralIssue();
    issue.setCreatedAt(Date.from(Instant.parse("2024-01-0" + dayOfMonth + "T12:00:00Z")));
    return issue;
  }
}
