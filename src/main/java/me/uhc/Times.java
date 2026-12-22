package me.uhc;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Times {

    private static final Pattern FORMAT = Pattern.compile("(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s)?");

    private Times() {
    }

    /** Devuelve segundos, o -1 si el texto no es valido. "90" = 90 minutos. */
    static long parse(String text) {
        if (text == null || text.isBlank()) {
            return -1;
        }
        String value = text.trim().toLowerCase();
        try {
            if (value.matches("\\d+")) {
                return check(Long.parseLong(value) * 60);
            }
            Matcher m = FORMAT.matcher(value);
            if (!m.matches()) {
                return -1;
            }
            return check(number(m.group(1)) * 3600 + number(m.group(2)) * 60 + number(m.group(3)));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static long check(long seconds) {
        // Maximo 7 dias, para evitar desbordamientos
        return seconds >= 0 && seconds <= 604800 ? seconds : -1;
    }

    private static long number(String group) {
        return group == null ? 0 : Math.min(Long.parseLong(group), 1_000_000L);
    }

    static String format(long seconds) {
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, s) : String.format("%02d:%02d", m, s);
    }
}
