package finances.dev;

import finances.FinancesApplication;
import finances.sync.AfterTaxService;
import finances.sync.BusinessFixedCostsService;
import finances.sync.PrivateExpensesService;
import finances.sync.FakeAfterTaxSource;
import finances.sync.FakeBusinessFixedCostsSource;
import finances.sync.FakeEnableBanking;
import finances.sync.FakeNtfy;
import finances.sync.FakePrivateExpensesSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Starts the application on a new, empty data folder filled with the fictional set (issue #111), so that a page can be looked at and
 * photographed without anyone's real data. Test scope: it is not in the jar. Started by {@code scripts/dev/demo.sh}.
 *
 * <p>Arguments: the data folder (it must exist and be empty: this refuses any folder that holds anything, so it can never fill or open
 * an installation), the port and, optionally, the scenario (issue #189, {@link DemoScenario}; {@code full} when it is left out). Everything the application is told is a command-line argument, which beats the environment, so a
 * {@code FINANCES_DATA_DIR} of the caller never reaches it. Nothing is reached outside this machine (AGENTS.md hard rule 7): the sync
 * is off, the bank is a fake on this machine with fictional secrets (issue #187), and the after-tax, business-fixed-costs and private-expenses sources are fakes on this machine, and so is the notification server.
 */
public final class DemoApplication {

    /** A fictional token for the fake source; it lives only in the new folder. */
    static final String TOKEN = "fictional-demo-token-0123456789";
    static final int REFUSED = 1;

    private DemoApplication() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3) {
            System.err.println("Usage: DemoApplication <new empty data folder> <port> [full|empty|negative|stale]");
            System.exit(REFUSED);
        }
        DemoScenario scenario;
        try {
            scenario = args.length == 3 ? DemoScenario.parse(args[2]) : DemoScenario.FULL;
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(REFUSED);
            return;
        }
        Path folder = Path.of(args[0]).toAbsolutePath().normalize();
        try {
            requireEmpty(folder);
        } catch (IllegalStateException e) {
            System.err.println(e.getMessage());
            System.exit(REFUSED);
        }
        Files.createDirectories(folder.resolve("secrets"));
        Files.writeString(folder.resolve("secrets").resolve("after-tax-token"), TOKEN + "\n");
        FakeEnableBanking bank = new FakeEnableBanking();
        bank.install(folder, false);
        // Issue #619: the bank's own page, on this machine, where "Link a bank" and "Renew" send the browser.
        DemoBankPage bankPage;
        try {
            bankPage = DemoBankPage.start(bank);
        } catch (Exception e) {
            // The fake's server thread would keep the process alive after the message.
            bank.close();
            System.err.println("The demo's bank page could not be started: " + e);
            System.exit(REFUSED);
            return;
        }
        FakeAfterTaxSource source = new FakeAfterTaxSource();
        FakeNtfy ntfy = new FakeNtfy();
        FakeBusinessFixedCostsSource costs = new FakeBusinessFixedCostsSource();
        FakePrivateExpensesSource expenses = new FakePrivateExpensesSource();
        source.answer(FakeAfterTaxSource.valid(java.time.Instant.now()));
        ConfigurableApplicationContext context;
        try {
            context = SpringApplication.run(FinancesApplication.class,
                    arguments(folder, args[1], bank.baseUrl(), source.url(), ntfy.url(), costs.url(), expenses.url()).toArray(String[]::new));
        } catch (RuntimeException e) {
            source.close();
            ntfy.close();
            costs.close();
            expenses.close();
            bank.close();
            bankPage.close();
            throw e;
        }
        try {
            if (scenario != DemoScenario.EMPTY) {
                fillEverything(context, source, costs, expenses, bank, bankPage);
                scenario.arrange(context, source, costs, expenses, bank);
            } else {
                // A fresh installation can still walk the link flow: the bank answers, and its page is the one on this machine.
                DemoBank.prepare(context, bank, bankPage.url());
            }
        } catch (RuntimeException e) {
            // A demo that is only half filled is worse than none: stop it (the web server's threads would keep it alive).
            System.err.println("The demo data could not be filled: " + e);
            context.close();
            source.close();
            ntfy.close();
            costs.close();
            expenses.close();
            bank.close();
            bankPage.close();
            System.exit(REFUSED);
        }
        String port = context.getEnvironment().getProperty("local.server.port", args[1]);
        System.out.println("Demo ready: http://127.0.0.1:" + port + " (data folder " + folder + ", scenario " + scenario.label() + ")");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            source.close();
            ntfy.close();
            costs.close();
            expenses.close();
            bank.close();
            bankPage.close();
        }));
    }

    /** The full set (issue #111 and what followed): the fill, then every source fetched once, then the bank. */
    private static void fillEverything(ConfigurableApplicationContext context, FakeAfterTaxSource source, FakeBusinessFixedCostsSource costs,
            FakePrivateExpensesSource expenses, FakeEnableBanking bank, DemoBankPage bankPage) {
        DemoData.fill(context);
        AfterTaxService afterTax = context.getBean(AfterTaxService.class);
        // About 60 days of history, one answer per day, oldest first, with a stretch of five days without a value (a visible break).
        java.time.Instant now = java.time.Instant.now();
        for (int ago = 60; ago >= 1; ago--) {
            if (ago <= 30 && ago > 25) {
                continue;
            }
            source.answer(FakeAfterTaxSource.available(now.minus(java.time.Duration.ofDays(ago)), 1_000_000L + (60 - ago) * 12_345L));
            afterTax.test();
        }
        source.answer(FakeAfterTaxSource.valid(java.time.Instant.now()));
        afterTax.test();
        fillAvailableHistory(context);
        costs.answerCosts(java.time.Instant.now(), demoCosts());
        context.getBean(BusinessFixedCostsService.class).test();
        // Issue #188: the same expenses the fill stored, now fetched from the fake bookkeeping tool, so the source status has a fetch and an age.
        expenses.answerExpenses(java.time.Instant.now(), demoExpenses());
        context.getBean(PrivateExpensesService.class).test();
        // Issue #187: last, because a bank account takes no balance typed in by hand and the fill adds its history that way.
        DemoBank.link(context, bank, bankPage.url());
    }

    /**
     * About 30 past days of Business available (issue #276), with one day missing and one stale, so the chart shows a break and a gap. The app
     * itself never writes a past day; the demo does, directly, because every page needs content to look at. Today's row is recorded as the app does.
     */
    private static void fillAvailableHistory(ConfigurableApplicationContext context) {
        org.springframework.jdbc.core.simple.JdbcClient jdbc = context.getBean(org.springframework.jdbc.core.simple.JdbcClient.class);
        java.time.LocalDate today = java.time.LocalDate.now();
        for (int ago = 30; ago >= 1; ago--) {
            if (ago == 15) {
                continue; // a day without a record: a break
            }
            long reserved = 20_000L + (ago % 7) * 5_000L;
            jdbc.sql("insert into business_available_day (day, available_cents, reserved_cents, stale, recorded_at) values (?, ?, ?, ?, ?)")
                    .params(today.minusDays(ago).toString(), 1_000_000L + (30 - ago) * 15_000L - reserved, reserved, ago == 8 ? 1 : 0,
                            java.time.Instant.now().minus(java.time.Duration.ofDays(ago)).toString())
                    .update();
        }
        context.getBean(finances.sync.BusinessAvailableHistory.class).record();
        // The same for Private free to spend (issue #601): a break at the same missing day and one stale day.
        for (int ago = 30; ago >= 1; ago--) {
            if (ago == 15) {
                continue;
            }
            long reserved = 10_000L + (ago % 5) * 2_500L;
            jdbc.sql("insert into private_free_day (day, free_cents, reserved_cents, stale, recorded_at) values (?, ?, ?, ?, ?)")
                    .params(today.minusDays(ago).toString(), 250_000L + (ago % 9) * 12_000L - reserved, reserved, ago == 8 ? 1 : 0,
                            java.time.Instant.now().minus(java.time.Duration.ofDays(ago)).toString())
                    .update();
        }
        context.getBean(finances.sync.PrivateFreeToSpendHistory.class).record();
    }

    /**
     * The fictional business fixed costs of the bookkeeping tool (issue #175): one due at the end of this month, one whose date has passed and
     * one next month, so the overview and the fixed costs page show every state.
     */
    public static String[] demoCosts() {
        java.time.LocalDate today = java.time.LocalDate.now();
        return new String[] {
                FakeBusinessFixedCostsSource.cost("fc-0007", "Office rent", 100000, "monthly", today.withDayOfMonth(today.lengthOfMonth()).toString(),
                        "Example Landlord"),
                FakeBusinessFixedCostsSource.cost("fc-0008", "Business phone", 2500, "quarterly", today.minusDays(3).toString(), "Example Telecom"),
                FakeBusinessFixedCostsSource.cost("fc-0009", "Liability insurance", 123456, "yearly", today.plusMonths(1).withDayOfMonth(1).toString(),
                        "Example Insurance")};
    }

    /**
     * The fictional private expenses of the bookkeeping tool (issue #188): the list the fill already stored (issue #299), in the contract's shape, so the
     * fetch changes nothing but the status of the source.
     */
    public static String[] demoExpenses() {
        return DemoData.bookkeepingExpenses(java.time.LocalDate.now()).stream()
                .map(e -> e.iban() == null
                        ? FakePrivateExpensesSource.expense(e.id(), e.date().toString(), e.cents(), e.counterparty(), e.description())
                        : FakePrivateExpensesSource.expense(e.id(), e.date().toString(), e.cents(), e.counterparty(), e.iban(), e.description()))
                .toArray(String[]::new);
    }

    /** The folder must exist and hold nothing at all. */
    static void requireEmpty(Path folder) {
        if (!Files.isDirectory(folder)) {
            throw new IllegalStateException("The demo data folder " + folder + " does not exist; give it a new empty folder.");
        }
        try (Stream<Path> entries = Files.list(folder)) {
            if (entries.findAny().isPresent()) {
                throw new IllegalStateException("The demo data folder " + folder
                        + " is not empty. The demo only runs on a new empty folder, never on an installation.");
            }
        } catch (IOException e) {
            throw new IllegalStateException("The demo data folder " + folder + " cannot be read.", e);
        }
    }

    /** What the application is told: only this machine, no sync, the new folder. */
    static List<String> arguments(Path folder, String port, String enableBankingUrl, String afterTaxUrl, String ntfyUrl, String businessFixedCostsUrl,
            String privateExpensesUrl) {
        return List.of(
                "--finances.data-dir=" + folder,
                // Only the bundled settings: a ./application.properties or ./config/ of the checkout is not read.
                "--spring.config.location=classpath:/application.properties",
                "--server.port=" + port,
                "--server.address=127.0.0.1",
                "--finances.sync.enabled=false",
                // The parts page of the new look (issue #722): only the demo turns it on.
                "--finances.demo.parts=true",
                // The folder is new and empty, so there is nothing to catch up; the thread would race DemoData.fill (issue #573).
                "--finances.start-up-catch-up.enabled=false",
                "--finances.outbound.enable-banking.base-url=" + enableBankingUrl,
                // The address the bank sends the browser back to; without it the link page says the bank is not set up.
                "--finances.sync.redirect-url=http://127.0.0.1:" + port + "/settings/bank/callback",
                "--finances.outbound.after-tax.url=" + afterTaxUrl,
                "--finances.outbound.ntfy.url=" + ntfyUrl,
                "--finances.outbound.ntfy.public-server=" + ntfyUrl.replaceFirst("/[^/]*$", ""), // the button for a phone stays on this machine too
                "--finances.outbound.business-fixed-costs.url=" + businessFixedCostsUrl,
                "--finances.outbound.private-expenses.url=" + privateExpensesUrl);
    }
}
