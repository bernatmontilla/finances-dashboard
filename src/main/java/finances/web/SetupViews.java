package finances.web;

import finances.sync.FirstSetup;
import finances.sync.FirstSetup.Item;
import finances.sync.FirstSetup.State;
import java.util.List;
import java.util.Locale;

/** The first setup list as the pages show it: message keys and where each step leads. It decides nothing about a step; {@link FirstSetup} does. */
final class SetupViews {

    private SetupViews() {
    }

    /**
     * One step. {@code first} marks the first one that asks for something: its button is filled.
     *
     * @param href where the step is done, null while there is nothing to do it with
     */
    record Row(String code, String stateCode, long count, String textKey, String href, String buttonKey, boolean first) {

        public boolean open() {
            return "open".equals(stateCode);
        }

        public boolean hasLink() {
            return href != null;
        }
    }

    /**
     * The list.
     *
     * @param rows the steps shown: on Today only the ones that ask for something, once there is an account
     * @param start whether nothing is in the dashboard yet
     * @param whole whether every step is in {@code rows}
     * @param hidden whether the owner hid the list on Today
     */
    record SetupList(List<Row> rows, long done, int total, boolean whole, boolean start, boolean hidden) {
    }

    /** The list on Today, or null when it is hidden or nothing is left to do. */
    static SetupList today(FirstSetup.Steps steps, boolean hidden, boolean bankReady) {
        if (hidden || !steps.unfinished()) {
            return null;
        }
        SetupList all = all(steps, false, bankReady);
        return all.start() ? all : new SetupList(all.rows().stream().filter(Row::open).toList(), all.done(), all.total(), false, false, false);
    }

    static SetupList all(FirstSetup.Steps steps, boolean hidden, boolean bankReady) {
        Item firstOpen = steps.items().stream().filter(item -> item.state() == State.OPEN).findFirst().orElse(null);
        return new SetupList(steps.items().stream().map(item -> row(item, item == firstOpen, bankReady)).toList(),
                steps.items().stream().filter(item -> item.state() == State.DONE).count(), steps.items().size(), true, steps.noAccounts(), hidden);
    }

    private static Row row(Item item, boolean first, boolean bankReady) {
        String state = item.state().name().toLowerCase(Locale.ROOT);
        return switch (item.step()) {
            case BANKS -> {
                boolean waiting = item.waitingConsent() != null;
                String href = waiting ? "/settings/bank/consents/" + item.waitingConsent() : bankReady ? "/settings/bank/link" : "/settings/sources#bank";
                String button = waiting ? "setup.banks.add" : !bankReady ? "setup.banks.how" : item.state() == State.DONE ? "setup.banks.another" : "bank.link";
                yield new Row("banks", state, item.count(), waiting ? "setup.banks.waiting" : "setup.banks." + state, href, button, first);
            }
            case BUSINESS_CARD -> new Row("business-card", state, item.count(), "setup.businessCard." + state, "/settings/sources#private-expenses",
                    "setup.businessCard.button", first);
            case OWN_IBANS -> new Row("own-ibans", state, item.count(), item.state() == State.OPTIONAL ? "setup.ownIbans.text" : "setup.ownIbans." + state,
                    item.state() == State.LATER ? null : "/transfers/own-ibans", "setup.ownIbans.button", first);
            case CATEGORIES -> new Row("categories", state, item.count(), "setup.categories." + state,
                    item.state() == State.LATER ? null : "/history-cleanup?sort=amount", "setup.categories.button", first);
            case FIXED_COSTS -> new Row("fixed-costs", state, item.count(), "setup.fixedCosts." + state,
                    item.state() == State.LATER ? null : "/fixed-costs", "today.button.fixedCosts", first);
        };
    }
}
