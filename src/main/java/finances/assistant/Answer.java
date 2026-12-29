package finances.assistant;

import finances.accounts.IbanText;
import finances.money.Money;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.stream.Collectors;

/** Puts an answer together: fields in the order they are named, an amount as plain decimal text, and account numbers masked. */
final class Answer {

    private Answer() {
    }

    /** Names and values in turn. A value that is null is left out: the assistant reads a missing field as "not there". */
    static Map<String, Object> of(Object... namesAndValues) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            if (namesAndValues[i + 1] != null) {
                fields.put((String) namesAndValues[i], namesAndValues[i + 1]);
            }
        }
        return fields;
    }

    static String amount(Money money) {
        return money == null ? null : money.plain();
    }

    static String amount(long cents) {
        return Money.ofCents(cents).plain();
    }

    static String amount(OptionalLong cents) {
        return cents.isPresent() ? amount(cents.getAsLong()) : null;
    }

    /** The same answer with every account number in any text of it masked. */
    static Object masked(Object value) {
        return switch (value) {
            case String text -> IbanText.mask(text);
            case List<?> list -> list.stream().map(Answer::masked).collect(Collectors.toList());
            case Map<?, ?> map -> {
                Map<Object, Object> copy = new LinkedHashMap<>();
                map.forEach((name, each) -> copy.put(name, masked(each)));
                yield copy;
            }
            case null, default -> value;
        };
    }
}
