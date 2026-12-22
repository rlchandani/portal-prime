import java.time.Instant;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.time.zone.ZoneRulesProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Prints every zone's UTC offsets from 2024 through 2030 as a JDK computes them: the independent answer the app's own
 * time zone rules are tested against (the JDK has its own compiler for the IANA sources; the asset uses IANA's zic).
 * Refuses a JDK whose tz data is not the release asked for:
 *
 *   java tools/tz/ZoneOffsetsFixture.java 2026f > app/src/test/resources/tz/zone-offsets.txt
 *
 * Each line is one schedule, then the ids that follow it: "offset epoch=offset epoch=offset | Zone/One Zone/Two".
 */
public class ZoneOffsetsFixture {
  public static void main(String[] args) {
    String wanted = args[0];
    String have = ZoneRulesProvider.getVersions("UTC").lastKey();
    if (!have.equals(wanted)) {
      System.err.println("This JDK has tz " + have + ", not " + wanted);
      System.exit(1);
    }
    Instant from = Instant.parse("2024-01-01T00:00:00Z");
    Instant until = Instant.parse("2031-01-01T00:00:00Z");
    Map<String, List<String>> idsBySchedule = new TreeMap<>();
    for (String id : new TreeSet<>(ZoneRulesProvider.getAvailableZoneIds())) {
      if (id.startsWith("SystemV/")) continue; // The JDK's own; not in the IANA data.
      ZoneRules rules = ZoneRulesProvider.getRules(id, false);
      StringBuilder line = new StringBuilder().append(rules.getOffset(from).getTotalSeconds());
      ZoneOffsetTransition next = rules.nextTransition(from);
      while (next != null && next.getInstant().isBefore(until)) {
        line.append(' ').append(next.toEpochSecond()).append('=').append(next.getOffsetAfter().getTotalSeconds());
        next = rules.nextTransition(next.getInstant());
      }
      idsBySchedule.computeIfAbsent(line.toString(), k -> new ArrayList<>()).add(id);
    }
    System.out.println("# tz " + have + ", 2024-01-01 to 2030-12-31, from Java " + System.getProperty("java.version")
        + ". Made by tools/tz/ZoneOffsetsFixture.java.");
    idsBySchedule.forEach((schedule, ids) -> System.out.println(schedule + " | " + String.join(" ", ids)));
  }
}
