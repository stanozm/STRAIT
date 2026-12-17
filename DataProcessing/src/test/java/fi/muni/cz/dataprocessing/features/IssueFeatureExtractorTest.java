package fi.muni.cz.dataprocessing.features;

import static java.time.temporal.ChronoUnit.DAYS;
import static java.time.temporal.ChronoUnit.HOURS;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.expectThrows;

import fi.muni.cz.dataprovider.GeneralIssue;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.testng.annotations.Test;

public class IssueFeatureExtractorTest {
  private List<GeneralIssue> fixture() {
    return issuesAtHourOffsets(Instant.parse("2024-03-30T23:30:00Z"), 0, 0, 49, 53);
  }

  private List<GeneralIssue> issuesAtHourOffsets(Instant base, long... offsets) {
    List<GeneralIssue> result = new ArrayList<>();
    for (long hours : offsets) {
      var issue = new GeneralIssue();
      issue.setCreatedAt(Date.from(base.plus(hours, HOURS)));
      result.add(issue);
    }
    return result;
  }

  @Test
  public void extractsFeaturesInCreationOrder() {
    var issues = fixture();
    var first = issues.get(0);
    var second = issues.get(1);
    var third = issues.get(2);
    var fourth = issues.get(3);
    first.setClosedAt(second.getCreatedAt());
    second.setTitle("Second issue");
    second.setBody("A description");
    third.setClosedAt(fourth.getCreatedAt());
    var originalOrder = List.of(fourth, first, second, third);
    var input = new ArrayList<>(originalOrder);

    var rows =
        new IssueFeatureExtractor()
            .extract(
                input,
                new FeatureExtractionSettings("Hours", ZoneOffset.UTC, Locale.US))
            .rows();
    assertEquals(
        rows.stream().map(IssueFeatureRow::activeIssues).toList(), List.of(0L, 0L, 1L, 1L));
    assertEquals(rows.stream().map(IssueFeatureRow::tbf).toList(), List.of(0, 0, 49, 4));
    assertEquals(rows.get(0).titleLength(), 0);
    assertEquals(rows.get(1).titleLength(), second.getTitle().length());
    assertEquals(rows.get(0).descriptionLength(), 0);
    assertEquals(rows.get(1).descriptionLength(), second.getBody().length());
    assertEquals(input, originalOrder);
  }

  @Test
  public void measuresDaysSincePreviousDefectReport() {
    var issues = fixture();
    issues.get(0).setLabels(List.of("BUG"));
    var laterDefect = issues.get(3);
    laterDefect.setLabels(List.of("Defect"));

    var followingIssue = new GeneralIssue();
    followingIssue.setCreatedAt(Date.from(laterDefect.getCreatedAt().toInstant().plus(2, DAYS)));
    issues.add(followingIssue);

    var settings = new FeatureExtractionSettings("Hours", ZoneOffset.UTC, Locale.US);
    var rows = new IssueFeatureExtractor().extract(issues, settings).rows();
    assertEquals(
        rows.stream().map(IssueFeatureRow::daysSinceLastFailure).toList(),
        List.of(0L, 0L, 2L, 2L, 2L));
  }

  @Test
  public void usesElapsedProjectDaysAndLocalCalendarDays() {
    var issues = issuesAtHourOffsets(Instant.parse("2024-01-05T22:30:00Z"), 0, 1, 25, 49);
    var settings = new FeatureExtractionSettings("Hours", ZoneOffset.ofHours(1), Locale.US);
    var rows = new IssueFeatureExtractor().extract(issues, settings).rows();

    assertEquals(
        rows.stream().map(IssueFeatureRow::daysSinceStart).toList(), List.of(0L, 0L, 1L, 2L));
    assertEquals(
        rows.stream().map(IssueFeatureRow::dayOfWeek).toList(),
        List.of(Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY, Calendar.MONDAY));
    assertEquals(rows.stream().map(IssueFeatureRow::isWeekend).toList(), List.of(0, 1, 1, 0));
  }

  @Test
  public void calculatesTbfLagsAndRollingSampleStandardDeviation() {
    var issues =
        issuesAtHourOffsets(
            Instant.parse("2024-01-01T00:00:00Z"), 0, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30);
    var settings = new FeatureExtractionSettings("Hours", ZoneOffset.UTC, Locale.US);
    var rows = new IssueFeatureExtractor().extract(issues, settings).rows();

    var firstFive = rows.subList(0, 5);
    assertEquals(firstFive.stream().map(IssueFeatureRow::lagTbf1).toList(), List.of(0, 0, 20, 1, 1));
    assertEquals(firstFive.stream().map(IssueFeatureRow::lagTbf2).toList(), List.of(0, 0, 0, 20, 1));
    assertEquals(firstFive.stream().map(IssueFeatureRow::lagTbf3).toList(), List.of(0, 0, 0, 0, 20));

    assertEquals(rows.get(0).rollingStdTbf(), 0.0, 0.00001);
    // The 20-hour gap leaves the ten-gap window when the final issue arrives.
    assertEquals(rows.get(10).rollingStdTbf(), 6.0083, 0.00001);
    assertEquals(rows.get(11).rollingStdTbf(), 0.0, 0.00001);
  }

  @Test
  public void rejectsInvalidUnits() {
    expectThrows(
        IllegalArgumentException.class,
        () -> new FeatureExtractionSettings("Months", ZoneOffset.UTC, Locale.US));
  }

  @Test
  public void rejectsMissingCreationTime() {
    var extractor = new IssueFeatureExtractor();
    var issues = List.of(new GeneralIssue());
    var settings = new FeatureExtractionSettings("Days", ZoneOffset.UTC, Locale.US);

    expectThrows(IllegalArgumentException.class, () -> extractor.extract(issues, settings));
  }

  @Test
  public void rejectsNullIssueList() {
    var extractor = new IssueFeatureExtractor();
    var settings = new FeatureExtractionSettings("Hours", ZoneOffset.UTC, Locale.US);

    expectThrows(IllegalArgumentException.class, () -> extractor.extract(null, settings));
  }

  @Test
  public void rejectsNullIssueEntry() {
    var extractor = new IssueFeatureExtractor();
    List<GeneralIssue> issues = Collections.singletonList(null);
    var settings = new FeatureExtractionSettings("Hours", ZoneOffset.UTC, Locale.US);

    expectThrows(IllegalArgumentException.class, () -> extractor.extract(issues, settings));
  }

  @Test
  public void resultRowsAreImmutable() {
    var settings = new FeatureExtractionSettings("Days", ZoneOffset.UTC, Locale.US);
    var rows = new IssueFeatureExtractor().extract(fixture(), settings).rows();

    expectThrows(UnsupportedOperationException.class, rows::clear);
  }
}
