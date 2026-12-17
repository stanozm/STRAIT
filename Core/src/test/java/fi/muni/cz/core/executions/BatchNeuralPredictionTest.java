package fi.muni.cz.core.executions;

import static fi.muni.cz.core.support.MockHttpTransport.completedResponse;
import static fi.muni.cz.core.support.MockHttpTransport.createWith;
import static fi.muni.cz.core.support.MockHttpTransport.requestBody;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.testng.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fi.muni.cz.core.ArgsParser;
import fi.muni.cz.core.analysis.ReliabilityAnalysis;
import fi.muni.cz.core.analysis.phases.output.writers.ModelResult;
import fi.muni.cz.core.exception.InvalidInputException;
import fi.muni.cz.core.neural.NeuralSnapshotResult;
import fi.muni.cz.dataprocessing.persistence.GeneralIssuesCollection;
import fi.muni.cz.dataprovider.GeneralIssue;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import org.testng.annotations.Test;

public class BatchNeuralPredictionTest {
  private static final String TRANSFORMER = "universal_transformer_anchored";
  private static final List<List<ModelResult>> CLASSICAL_RESULTS = List.of(List.of());
  private static final String SUCCESS =
      """
      {"project":{"project_id":"second","last_day":3,"n_events_used":3},
       "model":{"model_id":"test-model","feature_set":"test-features"},
       "protocol":"forecast_v1","summary":{"horizon":1},
       "days":[{"step":1,"day":4,"prediction":1.25}]}
      """;

  private static final String EVALUATION =
      """
      {"project":{"project_id":"first","last_day":3},
       "model":{"model_id":"test-model","feature_set":"test-features"},
       "protocol":"final_v1","warmup":{"last_day":1},
       "metrics":{"n_days":2,"mae":0.25,"rmse":0.3535533906},
       "days":[{"day":2,"target":0,"prediction":0.5},{"day":3,"target":1,"prediction":1}]}
      """;

  @Test
  public void neuralFailuresDoNotStopLaterProjectsOrDiscardClassicalResults() throws Exception {
    var json = new ObjectMapper();
    var forecastRequests = new ArrayList<JsonNode>();
    var evaluationRequests = new ArrayList<JsonNode>();
    var reportedSnapshots = new ArrayList<NeuralSnapshotResult>();
    var http = mock(HttpClient.class);
    when(http.<String>sendAsync(any(), any()))
        .thenAnswer(
            invocation -> {
              HttpRequest httpRequest = invocation.getArgument(0);
              var request = json.readTree(requestBody(httpRequest));
              String project = request.path("project_id").asText();
              return switch (httpRequest.uri().getPath()) {
                case "/api/v1/forecast/json" -> {
                  forecastRequests.add(request);
                  yield project.equals("first")
                      ? completedResponse(422, "{\"detail\":\"Insufficient history\"}")
                      : completedResponse(200, SUCCESS);
                }
                case "/api/v1/evaluate/json" -> {
                  evaluationRequests.add(request);
                  yield project.equals("second")
                      ? completedResponse(422, "{\"detail\":\"Evaluation unavailable\"}")
                      : completedResponse(200, EVALUATION);
                }
                default -> throw new AssertionError("Unexpected endpoint " + httpRequest.uri());
              };
            });
    var args = new ArgsParser();
    args.parse(
        new String[] {
          "-bcf", "batchConfig.json", "-e", "--neuralApiUrl", "http://neural.test",
          "--neuralHorizon", "1", "--neuralTimeout", "5", "--neuralModel", TRANSFORMER
        });
    var phases = createWith(http, () -> StraitExecution.createNeuralPhases(args).orElseThrow());
    var malformed = issue("2024-01-01T12:00:00Z");
    malformed.setLabels(Collections.singletonList(null));
    var firstHistory =
        List.of(issue("2024-01-01T12:00:00Z"), issue("2024-01-04T12:00:00Z"));
    var secondHistory =
        List.of(
            issue("2024-01-01T12:00:00Z"),
            issue("2024-01-02T12:00:00Z"),
            issue("2024-01-04T12:00:00Z"));
    var results =
        BatchExecution.runAnalyses(
            List.of(
                analysis("malformed", List.of(malformed), phases, reportedSnapshots),
                analysis("first", firstHistory, phases, reportedSnapshots),
                analysis("second", secondHistory, phases, reportedSnapshots)),
            args);

    assertProjectFeatureRows(forecastRequests);
    assertProjectFeatureRows(evaluationRequests);
    for (JsonNode request : forecastRequests) {
      assertEquals(request.required("horizon").asInt(), 1);
      assertEquals(request.required("model_id").asText(), TRANSFORMER);
    }
    assertTrue(evaluationRequests.stream().noneMatch(request -> request.has("horizon")));
    for (JsonNode request : evaluationRequests) {
      assertEquals(request.required("model_id").asText(), TRANSFORMER);
    }
    assertEquals(
        reportedSnapshots.stream().map(result -> result.forecast().projectId()).toList(),
        List.of("malformed", "first", "second"));
    assertEquals(results.size(), 3);
    for (var dto : results) {
      assertSame(dto.getModelResults(), CLASSICAL_RESULTS);
      assertTrue(dto.getNeuralFeatureResults().isEmpty());
      assertTrue(dto.getNeuralSnapshotResults().isEmpty());
    }
    var malformedResult = reportedSnapshots.getFirst();
    for (var failure : List.of(malformedResult.forecast(), malformedResult.evaluation())) {
      assertEquals(failure.projectId(), "malformed");
      assertTrue(failure.value().isEmpty());
      assertTrue(failure.failureMessage().orElseThrow().contains("Neural feature extraction failed"));
    }

    var rejected = reportedSnapshots.get(1).forecast();
    assertEquals(rejected.projectId(), "first");
    assertTrue(rejected.value().isEmpty());
    assertTrue(rejected.failureMessage().orElseThrow().contains("HTTP 422"));
    assertTrue(rejected.failureMessage().orElseThrow().contains("Insufficient history"));

    var accepted = reportedSnapshots.get(2).forecast();
    assertEquals(accepted.projectId(), "second");
    assertTrue(accepted.failureMessage().isEmpty());
    assertEquals(accepted.value().orElseThrow().days().get(0).prediction(), 1.25);
    var evaluated =
        reportedSnapshots.get(1).evaluation().value().orElseThrow();
    assertEquals(evaluated.firstDay(), 2);
    assertEquals(evaluated.lastDay(), 3);
    assertEquals(evaluated.days().getLast().target(), 1.0);
    assertEquals(evaluated.mae(), 0.25);
    var failedEvaluation = reportedSnapshots.get(2).evaluation();
    assertTrue(failedEvaluation.value().isEmpty());
    assertEquals(
        failedEvaluation.failureMessage().orElseThrow(),
        "Evaluation API returned HTTP 422: Evaluation unavailable");
  }

  @Test
  public void forecastIsOptInAndHasDefaults() throws Exception {
    var args = new ArgsParser();
    args.parse(new String[] {"-url", "https://github.com/example/project", "-e", "-tb", "Days"});
    assertTrue(StraitExecution.createNeuralPhases(args).isEmpty());

    args.parse(
        new String[] {
          "-url", "https://github.com/example/project", "--neuralApiUrl", "http://localhost:8000"
        });
    var phases = StraitExecution.createNeuralPhases(args).orElseThrow();
    assertNotNull(phases.extraction());
    assertNotNull(phases.prediction());
    var options = args.getNeuralPredictionOptions().orElseThrow();
    assertEquals(options.apiUrl().toString(), "http://localhost:8000");
    assertEquals(options.horizon(), 30);
    assertEquals(options.timeout(), Duration.ofSeconds(120));
    assertNull(options.modelId());
  }

  @Test
  public void rejectsInvalidForecastOptionsBeforeRunningAnalysis() {
    for (String url : List.of("file:/tmp/server", "http://bad host")) {
      assertCliError(
          "--neuralApiUrl must be an HTTP(S) base URL without credentials, query or fragment.",
          "-url", "https://github.com/example/project", "--neuralApiUrl", url);
    }
    assertCliError(
        "--neuralHorizon must be an integer between 1 and 90 days.",
        "-url", "https://github.com/example/project",
        "--neuralApiUrl", "http://localhost:8000", "--neuralHorizon", "91");
    assertCliError(
        "--neuralTimeout must be a positive integer in seconds.",
        "-url", "https://github.com/example/project",
        "--neuralApiUrl", "http://localhost:8000", "--neuralTimeout", "0");
    assertCliError(
        "--neuralModel requires --neuralApiUrl.",
        "-url", "https://github.com/example/project", "--neuralModel", TRANSFORMER);
    assertCliError(
        "--neuralModel must specify a non-blank model ID.",
        "-url", "https://github.com/example/project",
        "--neuralApiUrl", "http://localhost:8000", "--neuralModel", " ");
    assertCliError(
        "--neuralTimeout and --neuralHorizon require --neuralApiUrl.",
        "-url", "https://github.com/example/project", "--neuralHorizon", "1");
  }

  private static void assertProjectFeatureRows(List<JsonNode> requests) {
    assertEquals(
        requests.stream().map(request -> request.required("project_id").asText()).toList(),
        List.of("first", "second"));
    assertFeatureRows(requests.getFirst(), List.of(0L, 3L), List.of(0, 72));
    assertFeatureRows(requests.getLast(), List.of(0L, 1L, 3L), List.of(0, 24, 48));
  }

  private static void assertFeatureRows(
      JsonNode request, List<Long> expectedProjectDays, List<Integer> expectedTbfHours) {
    assertEquals(request.required("tbf_unit").asText(), "Hours");
    var projectDays = new ArrayList<Long>();
    var tbfHours = new ArrayList<Integer>();
    for (JsonNode row : request.required("rows")) {
      projectDays.add(row.required("DaysSinceStart").asLong());
      tbfHours.add(row.required("TBF").asInt());
    }
    assertEquals(projectDays, expectedProjectDays);
    assertEquals(tbfHours, expectedTbfHours);
  }

  private static void assertCliError(String expectedCause, String... arguments) {
    var error = expectThrows(InvalidInputException.class, () -> new ArgsParser().parse(arguments));
    assertEquals(error.causes(), List.of(expectedCause));
  }

  private static ReliabilityAnalysis analysis(
      String name, List<GeneralIssue> issues, StraitExecution.NeuralPhases phases,
      List<NeuralSnapshotResult> reportedSnapshots) {
    return new ReliabilityAnalysis(
        List.of(
            dto -> {
              var snapshot = new GeneralIssuesCollection();
              snapshot.setSnapshotName(name);
              snapshot.setListOfGeneralIssues(issues);
              dto.setIssueReportSets(List.of(snapshot));
              return dto;
            },
            phases.extraction(),
            dto -> {
              dto.setModelResults(CLASSICAL_RESULTS);
              return dto;
            },
            phases.prediction(),
            dto -> {
              reportedSnapshots.add(dto.getNeuralSnapshotResults().getFirst());
              dto.clearIssueReportsAndDataPoints();
              return dto;
            }));
  }

  private static GeneralIssue issue(String timestamp) {
    var issue = new GeneralIssue();
    issue.setCreatedAt(Date.from(Instant.parse(timestamp)));
    return issue;
  }
}
