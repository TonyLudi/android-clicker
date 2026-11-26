package dev.piclicker.pocotap;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Locale;

final class TapTime {
    static final ZoneId ZONE = ZoneId.of("Asia/Hong_Kong");
    static final DateTimeFormatter INPUT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter DISPLAY =
            DateTimeFormatter.ofPattern("MMM d, HH:mm:ss.SSS", Locale.ENGLISH).withZone(ZONE);

    static long next(String text, long nowMillis) {
        LocalTime time = LocalTime.parse(text, INPUT);
        ZonedDateTime now = Instant.ofEpochMilli(nowMillis).atZone(ZONE);
        ZonedDateTime target = now.toLocalDate().atTime(time).atZone(ZONE);
        return (target.isAfter(now) ? target : target.plusDays(1)).toInstant().toEpochMilli();
    }

    static String display(long millis) {
        return DISPLAY.format(Instant.ofEpochMilli(millis)) + " HKT";
    }
}
