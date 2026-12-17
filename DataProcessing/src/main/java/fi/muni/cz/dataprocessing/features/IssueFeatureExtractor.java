package fi.muni.cz.dataprocessing.features;

import fi.muni.cz.dataprocessing.issuesprocessing.modeldata.TimeBetweenIssuesCounter;
import fi.muni.cz.dataprovider.GeneralIssue;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.commons.math3.stat.descriptive.moment.StandardDeviation;
import org.apache.commons.math3.util.Pair;
import org.apache.commons.math3.util.Precision;

/** Calculates neural model features in creation-time order, preserving input order for ties. */
public final class IssueFeatureExtractor {
  private static final int ROLLING_TBF_WINDOW = 10;
  private static final List<String> DEFECT_KEYWORDS =
      List.of("bug", "error", "fail", "fault", "defect");

  /**
   * Extract feature rows without modifying the input issues.
   *
   * @param issues issues with the same filtering as training exports, in source order
   * @param settings time and locale settings of the export environment
   * @return immutable extracted values and provenance
   */
  public IssueFeatureCollection extract(
      List<GeneralIssue> issues, FeatureExtractionSettings settings) {
    Objects.requireNonNull(settings);
    if (issues == null) {
      throw new IllegalArgumentException("Snapshot issue list is required");
    }
    List<GeneralIssue> sortedIssues = new ArrayList<>(issues);
    for (GeneralIssue issue : sortedIssues) {
      if (issue == null || issue.getCreatedAt() == null) {
        throw new IllegalArgumentException("Each issue must have a creation time");
      }
    }
    if (sortedIssues.isEmpty()) return new IssueFeatureCollection(settings, List.of());
    // Stable sorting preserves the source order for issues with the same creation time.
    sortedIssues.sort(Comparator.comparing(GeneralIssue::getCreatedAt));
    List<Pair<Integer, Integer>> tbfPoints =
        new ArrayList<>(
            new TimeBetweenIssuesCounter(settings.tbfUnit())
                .countIssues(sortedIssues, new Date(0), new Date(0)));
    double[] tbfValues = tbfPoints.stream().mapToDouble(point -> point.getSecond()).toArray();
    var sampleStandardDeviation = new StandardDeviation();
    List<IssueFeatureRow> rows = new ArrayList<>(sortedIssues.size());
    long projectStartTime = sortedIssues.get(0).getCreatedAt().getTime();

    var closingTimes = new PriorityQueue<Long>();
    long issuesWithoutClose = 0;
    long lastFailureTimestamp = -1;
    Calendar calendar =
        Calendar.getInstance(TimeZone.getTimeZone(settings.zoneId()), settings.labelLocale());

    for (int j = 0; j < tbfPoints.size(); j++) {
      Pair<Integer, Integer> tbfPoint = tbfPoints.get(j);
      GeneralIssue issue = sortedIssues.get(j);
      long createdAt = issue.getCreatedAt().getTime();
      long daysSinceStart = TimeUnit.MILLISECONDS.toDays(createdAt - projectStartTime);

      List<String> labels = issue.getLabels() != null ? issue.getLabels() : List.of();
      String labelsLower =
          labels.stream()
              .map(
                  label -> {
                    if (label == null) {
                      throw new IllegalArgumentException(
                          "Issue labels must not contain null entries");
                    }
                    return label.toLowerCase(settings.labelLocale());
                  })
              .collect(Collectors.joining(" "));

      long daysSinceLastFailure = 0;
      if (lastFailureTimestamp != -1) {
        daysSinceLastFailure =
            TimeUnit.DAYS.convert(createdAt - lastFailureTimestamp, TimeUnit.MILLISECONDS);
      } else {
        daysSinceLastFailure = daysSinceStart;
      }

      if (DEFECT_KEYWORDS.stream().anyMatch(labelsLower::contains)) {
        lastFailureTimestamp = createdAt;
      }

      while (!closingTimes.isEmpty() && closingTimes.peek() <= createdAt) {
        closingTimes.remove();
      }
      long activeIssues = issuesWithoutClose + closingTimes.size();
      Date closedAt = issue.getClosedAt();
      if (closedAt == null) {
        issuesWithoutClose++;
      } else {
        closingTimes.add(closedAt.getTime());
      }

      calendar.setTime(issue.getCreatedAt());
      // Keep Java Calendar numbering for compatibility with the training data.
      int dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK);
      int isWeekend = (dayOfWeek == Calendar.SATURDAY || dayOfWeek == Calendar.SUNDAY) ? 1 : 0;

      int lagTbf1 = (j >= 1) ? tbfPoints.get(j - 1).getSecond() : 0;
      int lagTbf2 = (j >= 2) ? tbfPoints.get(j - 2).getSecond() : 0;
      int lagTbf3 = (j >= 3) ? tbfPoints.get(j - 3).getSecond() : 0;

      int windowStart = Math.max(0, j - ROLLING_TBF_WINDOW + 1);
      double rollingStdTbf =
          sampleStandardDeviation.evaluate(tbfValues, windowStart, j - windowStart + 1);

      rows.add(
          new IssueFeatureRow(
              daysSinceStart,
              tbfPoint.getSecond(),
              daysSinceLastFailure,
              issue.getTitle() == null ? 0 : issue.getTitle().length(),
              issue.getBody() == null ? 0 : issue.getBody().length(),
              activeIssues,
              dayOfWeek,
              isWeekend,
              lagTbf1,
              lagTbf2,
              lagTbf3,
              Precision.round(rollingStdTbf, 4)));
    }
    return new IssueFeatureCollection(settings, rows);
  }
}
