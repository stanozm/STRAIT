package fi.muni.cz.core.neural;

import static fi.muni.cz.dataprocessing.issuesprocessing.modeldata.IssuesCounter.HOURS;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import fi.muni.cz.dataprocessing.features.IssueFeatureCollection;
import fi.muni.cz.dataprocessing.features.IssueFeatureRow;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Maps the neural API's JSON contracts to and from STRAIT types. */
final class NeuralPredictionJsonMapper {
  // Bound the observed project day index to approximately 100 years of history.
  private static final int MAX_PROJECT_DAY = 36_525;
  private final ObjectMapper json =
      new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  String forecastRequest(
      String projectId, IssueFeatureCollection features, int horizon, String modelId)
      throws JsonProcessingException {
    if (horizon < NeuralPredictionOptions.MIN_HORIZON
        || horizon > NeuralPredictionOptions.MAX_HORIZON) {
      throw new IllegalArgumentException("Forecast horizon must be between 1 and 90 days");
    }
    return json.writeValueAsString(projectRequest(projectId, features, modelId).put("horizon", horizon));
  }

  String evaluationRequest(String projectId, IssueFeatureCollection features, String modelId)
      throws JsonProcessingException {
    return json.writeValueAsString(projectRequest(projectId, features, modelId));
  }

  private ObjectNode projectRequest(
      String projectId, IssueFeatureCollection features, String modelId) {
    if (projectId == null || projectId.isBlank()) {
      throw new IllegalArgumentException("Project identifier is required");
    }
    if (features == null || features.rows().isEmpty()) {
      throw new IllegalArgumentException("At least one issue row is required");
    }
    if (!HOURS.equals(features.settings().tbfUnit())) {
      throw new IllegalArgumentException("The neural API requires TBF in hours");
    }

    ObjectNode request = json.createObjectNode();
    request.put("schema_version", features.schemaVersion());
    request.put("project_id", projectId);
    request.put("tbf_unit", features.settings().tbfUnit());
    if (modelId != null) {
      request.put("model_id", modelId);
    }
    var rows = request.putArray("rows");
    for (IssueFeatureRow row : features.rows()) {
      writeIssue(rows.addObject(), row);
    }
    return request;
  }

  private void writeIssue(ObjectNode jsonRow, IssueFeatureRow row) {
    if (row.daysSinceStart() < 0 || row.daysSinceStart() > MAX_PROJECT_DAY || row.tbf() < 0) {
      throw new IllegalArgumentException("Issue day index or TBF is outside the API range");
    }
    jsonRow.put("DaysSinceStart", row.daysSinceStart());
    jsonRow.put("TBF", row.tbf());
    jsonRow.put("DaysSinceLastFailure", row.daysSinceLastFailure());
    jsonRow.put("TitleLength", row.titleLength());
    jsonRow.put("DescriptionLength", row.descriptionLength());
    jsonRow.put("ActiveIssues", row.activeIssues());
    jsonRow.put("DayOfWeek", row.dayOfWeek());
    jsonRow.put("IsWeekend", row.isWeekend());
    jsonRow.put("LagTBF1", row.lagTbf1());
    jsonRow.put("LagTBF2", row.lagTbf2());
    jsonRow.put("LagTBF3", row.lagTbf3());
    putFinite(jsonRow, "RollingStdTBF", row.rollingStdTbf());
  }

  private void putFinite(ObjectNode node, String field, double value) {
    if (!Double.isFinite(value)) {
      throw new IllegalArgumentException(field + " must be finite");
    }
    node.put(field, value);
  }

  NeuralForecast forecastResponse(String body, String projectId, int horizon) throws IOException {
    JsonNode root = responseForProject(body, projectId);
    JsonNode project = root.path("project");
    int lastDay = requiredInt(project, "last_day");
    int observedReportCount = requiredInt(project, "n_events_used");
    if (observedReportCount < 1) {
      throw new IOException("Forecast response has no observed reports");
    }
    JsonNode days = root.path("days");
    if (lastDay < 0
        || lastDay > MAX_PROJECT_DAY
        || !days.isArray()
        || days.size() != horizon
        || requiredInt(root.path("summary"), "horizon") != horizon) {
      throw new IOException("Unexpected forecast origin or horizon");
    }
    List<NeuralForecast.DailyPrediction> predictions = new ArrayList<>(horizon);
    for (int i = 0; i < horizon; i++) {
      JsonNode row = days.get(i);
      int day = requiredInt(row, "day");
      if (requiredInt(row, "step") != i + 1 || day != lastDay + i + 1) {
        throw new IOException("Forecast days are not consecutive after the origin");
      }
      double count = requiredNonNegative(row, "prediction");
      predictions.add(new NeuralForecast.DailyPrediction(day, count));
    }
    JsonNode model = root.path("model");
    return new NeuralForecast(
        requiredText(model, "model_id"),
        requiredText(model, "feature_set"),
        requiredText(root, "protocol"),
        lastDay,
        observedReportCount,
        predictions);
  }

  NeuralEvaluation evaluationResponse(String body, String projectId) throws IOException {
    JsonNode root = responseForProject(body, projectId);
    JsonNode project = root.path("project");
    JsonNode metrics = root.path("metrics");
    JsonNode days = root.path("days");
    int lastDay = requiredInt(project, "last_day");
    int warmupEnd = requiredInt(root.path("warmup"), "last_day");
    if (!days.isArray()
        || days.isEmpty()
        || days.size() != requiredInt(metrics, "n_days")
        || lastDay > MAX_PROJECT_DAY
        || warmupEnd < 0
        || warmupEnd >= lastDay
        || days.size() != lastDay - warmupEnd) {
      throw new IOException("Unexpected held-out evaluation interval");
    }

    var evaluatedDays = new ArrayList<NeuralEvaluation.EvaluatedDay>(days.size());
    for (int i = 0; i < days.size(); i++) {
      JsonNode row = days.get(i);
      int day = requiredInt(row, "day");
      if (day != warmupEnd + i + 1) {
        throw new IOException("Evaluation days are not consecutive after warm-up");
      }
      evaluatedDays.add(
          new NeuralEvaluation.EvaluatedDay(
              day, requiredNonNegative(row, "target"), requiredNonNegative(row, "prediction")));
    }
    JsonNode model = root.path("model");
    return new NeuralEvaluation(
        requiredText(model, "model_id"),
        requiredText(model, "feature_set"),
        requiredText(root, "protocol"),
        requiredNonNegative(metrics, "mae"),
        requiredNonNegative(metrics, "rmse"),
        evaluatedDays);
  }

  private JsonNode responseForProject(String body, String projectId) throws IOException {
    JsonNode root = json.readTree(body);
    if (root == null || !root.isObject()) {
      throw new IOException("Expected a neural API JSON object");
    }
    if (!projectId.equals(requiredText(root.path("project"), "project_id"))) {
      throw new IOException("Response project identifier differs from the request");
    }
    return root;
  }

  private double requiredNonNegative(JsonNode node, String field) throws IOException {
    double value = requiredNumber(node, field);
    if (value < 0) {
      throw new IOException("Neural API field must be non-negative: " + field);
    }
    return value;
  }

  private String requiredText(JsonNode node, String field) throws IOException {
    JsonNode value = node.path(field);
    if (!value.isTextual() || value.textValue().isBlank()) {
      throw new IOException("Missing or invalid neural API field: " + field);
    }
    return value.textValue();
  }

  private int requiredInt(JsonNode node, String field) throws IOException {
    JsonNode value = node.path(field);
    if (!value.isIntegralNumber() || !value.canConvertToInt()) {
      throw new IOException("Missing or invalid neural API field: " + field);
    }
    return value.intValue();
  }

  private double requiredNumber(JsonNode node, String field) throws IOException {
    JsonNode value = node.path(field);
    if (!value.isNumber() || !Double.isFinite(value.doubleValue())) {
      throw new IOException("Missing or invalid neural API field: " + field);
    }
    return value.doubleValue();
  }

  String rejectionDetail(String body) {
    try {
      JsonNode root = json.readTree(body);
      if (root == null) {
        return "";
      }
      JsonNode detail = root.path("detail");
      if (detail.isTextual()) {
        return detail.textValue();
      }
      if (detail.isArray() && !detail.isEmpty()) {
        JsonNode first = detail.get(0);
        // FastAPI validation failures may echo input rows. Report only field and message.
        return first.path("loc").toString() + ": " + first.path("msg").asText("Invalid request");
      }
    } catch (JsonProcessingException ignored) {
      // The status still explains a rejection when no JSON detail is present.
    }
    return "";
  }
}
