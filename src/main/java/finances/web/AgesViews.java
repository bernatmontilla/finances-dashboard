package finances.web;

import finances.money.Freshness;
import finances.settings.AutomationSettings;
import finances.settings.AutomationSettings.Ages;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/** The form for how old a figure may get before it is out of date (docs/decisions/more-settings.md): it reads what was typed and fills the fields. */
final class AgesViews {

    private AgesViews() {
    }

    /** One number of the form: its field, the unit it is in, its bounds, and where its value and the one of the configuration are. */
    private record Age(String name, boolean hours, int least, int most, Function<Ages, Integer> set, ToIntFunction<Freshness.Limits> configured) {
    }

    private static final List<Age> AGES = List.of(
            new Age("bank", true, AutomationSettings.MIN_BANK_HOURS, AutomationSettings.MAX_BANK_HOURS, Ages::bankSyncHours, Freshness.Limits::bankSyncHours),
            new Age("current", false, 1, AutomationSettings.MAX_DAYS, Ages::currentDays, Freshness.Limits::currentDays),
            new Age("savings", false, 1, AutomationSettings.MAX_DAYS, Ages::savingsDays, Freshness.Limits::savingsDays),
            new Age("investment", false, 1, AutomationSettings.MAX_DAYS, Ages::investmentDays, Freshness.Limits::investmentDays),
            new Age("debt", false, 1, AutomationSettings.MAX_DAYS, Ages::debtDays, Freshness.Limits::debtDays));

    /** A field as the page shows it; {@code configured} applies while it is empty, and the first refused one takes the focus. */
    record Field(String name, String labelKey, String hintKey, int configured, int least, int most, String value, boolean refused, boolean focus) {

        public String id() {
            return "age-" + name;
        }
    }

    /** {@code failed} opens the form, so a refused field is in view. */
    record View(List<Field> fields, boolean failed) {
    }

    /** What was typed: the limits, or the names of the fields that hold no whole number within their bounds. */
    record Read(Ages ages, Set<String> refused) {
    }

    static View stored(Freshness.Limits configured, Ages ages) {
        return new View(AGES.stream().map(age -> field(age, configured, age.set().apply(ages) == null ? "" : age.set().apply(ages).toString(), false, false)).toList(), false);
    }

    static View typed(Freshness.Limits configured, Map<String, String> typed, Set<String> refused) {
        String first = AGES.stream().map(Age::name).filter(refused::contains).findFirst().orElse(null);
        return new View(AGES.stream().map(age -> field(age, configured, typed.getOrDefault(age.name(), ""), refused.contains(age.name()), age.name().equals(first)))
                .toList(), true);
    }

    private static Field field(Age age, Freshness.Limits configured, String value, boolean refused, boolean focus) {
        return new Field(age.name(), "ages.label." + age.name(), age.hours() ? "ages.hint.hours" : "ages.hint.days", age.configured().applyAsInt(configured),
                age.least(), age.most(), value, refused, focus);
    }

    static Read read(Map<String, String> typed) {
        Map<String, Integer> numbers = new HashMap<>();
        Set<String> refused = new HashSet<>();
        for (Age age : AGES) {
            String text = typed.getOrDefault(age.name(), "").strip();
            if (text.isEmpty()) {
                continue;
            }
            int number = text.matches("[0-9]{1,4}") ? Integer.parseInt(text) : 0;
            if (number < age.least() || number > age.most()) {
                refused.add(age.name());
            } else {
                numbers.put(age.name(), number);
            }
        }
        return new Read(!refused.isEmpty() ? Ages.NONE
                : new Ages(numbers.get("current"), numbers.get("savings"), numbers.get("investment"), numbers.get("debt"), numbers.get("bank")), refused);
    }
}
