package finances.web;

/**
 * The age of a figure as the badge next to it shows it: "today", "yesterday", "3 days ago" or "2 weeks ago". {@code key} is a message
 * key and {@code arg} its number (the templates hold no text). The long phrase ("3 days ago", "today 07:10") stays in
 * the part that opens, so nothing the page said before is lost.
 */
record ShortAge(String key, long arg) {

    /** Fourteen days is where days turn into weeks: "13 days ago" reads better than "1 week ago", "14 days ago" worse than "2 weeks ago". */
    private static final long WEEKS_FROM = 14;

    static ShortAge of(long days) {
        long age = Math.max(0, days);
        if (age == 0) {
            return new ShortAge("age.short.today", 0);
        }
        if (age == 1) {
            return new ShortAge("age.short.yesterday", 1);
        }
        if (age < WEEKS_FROM) {
            return new ShortAge("age.short.days", age);
        }
        return new ShortAge("age.short.weeks", age / 7);
    }
}
