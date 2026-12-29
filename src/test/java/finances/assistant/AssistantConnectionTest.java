package finances.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.categories.Assignment;
import finances.categories.BudgetService;
import finances.categories.CategoryService;
import finances.testing.TemporaryDataFolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The connection of an AI assistant (docs/decisions/ai-assistant.md) through the real application: who gets in, both ways of the protocol, what can be read,
 * what can be changed and put back. Fictional data only.
 */
@ExtendWith({TemporaryDataFolder.RemovedAfterTheContext.class, OutputCaptureExtension.class})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class AssistantConnectionTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-assistant");
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SHOP_IBAN = "NL10SHOP0000000101";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    @LocalServerPort
    int port;
    @Autowired
    AssistantAccess access;
    @Autowired
    AssistantChanges changes;
    @Autowired
    AssistantEdits edits;
    @Autowired
    AccountService accounts;
    @Autowired
    TransactionService transactions;
    @Autowired
    CategoryService categories;
    @Autowired
    BudgetService budgets;
    @Autowired
    JdbcClient jdbc;

    private static int references;
    private String key;
    private Account everyday;
    private long groceries;
    private long shopping;

    @BeforeEach
    void open() {
        key = access.makeKey(AssistantAccess.Level.EDIT);
        everyday = accounts.everyAccount().stream().filter(account -> account.name().equals("Everyday")).findFirst()
                .orElseGet(() -> accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"));
        groceries = id("Groceries");
        shopping = id("Shopping");
    }

    @AfterEach
    void clean() {
        access.switchOff();
    }

    private long id(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    /** A new payment at a shop with its own name, so that tests do not file each other's payments. */
    private long pay(String shop, long cents, String iban) {
        String reference = "ref-" + ++references;
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(accounts.today(), null, cents, "EUR", shop, iban, "Card payment " + reference,
                TransactionStatus.BOOKED, reference, "raw " + reference)));
        categories.categoriseNew(); // as after a sync
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    // ----- sending

    private HttpResponse<String> send(String bearer, String body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp")).header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream").POST(HttpRequest.BodyPublishers.ofString(body));
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String message(String method, String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"" + method + "\",\"params\":" + params + "}";
    }

    private static String meta(String version) {
        return "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"" + version + "\",\"io.modelcontextprotocol/clientCapabilities\":{}}";
    }

    /** One tool call as an earlier client makes it: the whole result. */
    private JsonNode result(String tool, String arguments) throws Exception {
        HttpResponse<String> response = send(key, message("tools/call", "{\"name\":\"" + tool + "\",\"arguments\":" + arguments + "}"), "MCP-Protocol-Version", "2025-11-25");
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body()).get("result");
    }

    private JsonNode call(String tool, String arguments) throws Exception {
        JsonNode result = result(tool, arguments);
        assertThat(result.get("isError").booleanValue()).as(result.toString()).isFalse();
        return JSON.readTree(result.get("content").get(0).get("text").stringValue());
    }

    private String refused(String tool, String arguments) throws Exception {
        JsonNode result = result(tool, arguments);
        assertThat(result.get("isError").booleanValue()).as(result.toString()).isTrue();
        return result.get("content").get(0).get("text").stringValue();
    }

    private static List<String> names(JsonNode tools) {
        List<String> names = new ArrayList<>();
        tools.forEach(tool -> names.add(tool.get("name").stringValue()));
        return names;
    }

    private int errorCode(HttpResponse<String> response) {
        return JSON.readTree(response.body()).get("error").get("code").intValue();
    }

    // ----- who gets in

    @Test
    void withoutTheAccessThereIsNothingAndWithoutTheKeyNothingIsRead() throws Exception {
        String list = message("tools/list", "{}");
        assertThat(send(null, list).statusCode()).isEqualTo(401);
        HttpResponse<String> wrong = send(key + "x", list);
        assertThat(wrong.statusCode()).isEqualTo(401);
        assertThat(wrong.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        assertThat(wrong.body()).isEmpty();

        access.switchOff();
        assertThat(send(key, list).statusCode()).isEqualTo(404);
    }

    @Test
    void anotherWebsiteIsRefusedEvenWithTheKey() throws Exception {
        assertThat(send(key, message("tools/list", "{}"), "Origin", "https://other.example.com").statusCode()).isEqualTo(403);
    }

    @Test
    void readOnlyOffersAndRunsNoToolThatChangesSomething() throws Exception {
        access.change(AssistantAccess.Level.READ);
        List<String> offered = names(JSON.readTree(send(key, message("tools/list", "{}")).body()).get("result").get("tools"));
        assertThat(offered).contains("get_overview", "list_transactions").doesNotContain("set_category", "set_note", "undo_change");

        long payment = pay("Shop of the reader", -1234, null);
        HttpResponse<String> tried = send(key, message("tools/call", "{\"name\":\"set_category\",\"arguments\":{\"transaction_ids\":[" + payment + "],\"category\":" + groceries + "}}"));
        assertThat(errorCode(tried)).isEqualTo(-32602);
        assertThat(categories.assignment(payment).has()).isFalse();
    }

    // ----- the protocol

    @Test
    void anEarlierClientBeginsWithAHandshake() throws Exception {
        JsonNode result = JSON.readTree(send(key, message("initialize", "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}"))
                .body()).get("result");
        assertThat(result.get("protocolVersion").stringValue()).isEqualTo("2025-06-18");
        assertThat(result.get("capabilities").has("tools")).isTrue();
        assertThat(result.get("serverInfo").get("name").stringValue()).isEqualTo("finances-dashboard");
        assertThat(result.get("instructions").stringValue()).contains("get_overview");
        assertThat(JSON.readTree(send(key, message("initialize", "{\"protocolVersion\":\"1999-01-01\"}")).body()).get("result").get("protocolVersion").stringValue())
                .as("an unknown one gets the newest with a handshake").isEqualTo("2025-11-25");

        HttpResponse<String> initialized = send(key, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", "MCP-Protocol-Version", "2025-06-18");
        assertThat(initialized.statusCode()).isEqualTo(202);
        assertThat(initialized.body()).isEmpty();
        assertThat(JSON.readTree(send(key, message("ping", "{}")).body()).get("result").isEmpty()).isTrue();
        assertThat(errorCode(send(key, message("resources/list", "{}")))).isEqualTo(-32601);
    }

    @Test
    void aCurrentClientNamesItsVersionInEveryRequest() throws Exception {
        String[] headers = {"MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "server/discover"};
        JsonNode found = JSON.readTree(send(key, message("server/discover", "{" + meta("2026-07-28") + "}"), headers).body()).get("result");
        assertThat(found.get("resultType").stringValue()).isEqualTo("complete");
        assertThat(found.get("supportedVersions").get(0).stringValue()).isEqualTo("2026-07-28");
        assertThat(found.get("cacheScope").stringValue()).isEqualTo("private");

        headers[3] = "tools/list";
        HttpResponse<String> list = send(key, message("tools/list", "{" + meta("2026-07-28") + "}"), headers);
        assertThat(names(JSON.readTree(list.body()).get("result").get("tools"))).contains("get_overview", "set_category");
        assertThat(list.headers().firstValue("Cache-Control")).contains("no-store");

        HttpResponse<String> called = send(key, message("tools/call", "{\"name\":\"get_overview\"," + meta("2026-07-28") + "}"), "MCP-Protocol-Version", "2026-07-28", "Mcp-Method",
                "tools/call", "Mcp-Name", "get_overview");
        assertThat(called.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(called.body()).get("result").get("resultType").stringValue()).isEqualTo("complete");

        headers[3] = "ping";
        HttpResponse<String> gone = send(key, message("ping", "{" + meta("2026-07-28") + "}"), headers);
        assertThat(gone.statusCode()).isEqualTo(404);
        assertThat(errorCode(gone)).isEqualTo(-32601);
    }

    @Test
    void aRequestWhoseHeadersSaySomethingElseOrWithAnUnknownVersionIsRefused() throws Exception {
        String call = message("tools/call", "{\"name\":\"get_overview\"," + meta("2026-07-28") + "}");
        for (String[] headers : new String[][] {{"MCP-Protocol-Version", "2026-07-28"}, {"MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "tools/call"},
                {"MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "tools/call", "Mcp-Name", "get_plans"}, {"Mcp-Method", "tools/call", "Mcp-Name", "get_overview"}}) {
            HttpResponse<String> response = send(key, call, headers);
            assertThat(response.statusCode()).isEqualTo(400);
            assertThat(errorCode(response)).as(String.join(" ", headers)).isEqualTo(-32020);
        }
        HttpResponse<String> unknown = send(key, message("tools/list", "{" + meta("2030-01-01") + "}"), "MCP-Protocol-Version", "2030-01-01", "Mcp-Method", "tools/list");
        assertThat(unknown.statusCode()).isEqualTo(400);
        assertThat(errorCode(unknown)).isEqualTo(-32022);
        assertThat(errorCode(send(key, message("tools/list", "{}"), "MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "tools/list"))).as("no _meta").isEqualTo(-32602);
    }

    @Test
    void whatIsNotOneRequestIsRefused() throws Exception {
        assertThat(errorCode(send(key, "{"))).isEqualTo(-32700);
        for (String body : new String[] {"[]", "{}", "\"text\"", "{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"ping\"}"}) {
            assertThat(errorCode(send(key, body))).as(body).isEqualTo(-32600);
        }
        assertThat(send(key, "\"" + "x".repeat(AssistantController.MAX_BODY) + "\"").statusCode()).isEqualTo(413);
    }

    // ----- reading

    @Test
    void everyToolThatReadsAnswersAndNoAnswerHoldsAnAccountNumber() throws Exception {
        long payment = pay("Corner Grocery", -1234, SHOP_IBAN);
        transactions.setNote(payment, "Refund to " + SHOP_IBAN);
        for (JsonNode tool : AssistantTools.list(AssistantAccess.Level.READ)) {
            String name = tool.get("name").stringValue();
            String arguments = name.equals("get_category") ? "{\"category\":\"none\"}" : "{}";
            assertThat(call(name, arguments).toString()).as(name).startsWith("{").doesNotContain("0000000001").doesNotContain("0000000101");
        }
        JsonNode found = call("list_transactions", "{\"text\":\"Corner Grocery\"}").get("transactions").get(0);
        assertThat(found.get("transaction_id").longValue()).isEqualTo(payment);
        assertThat(found.get("amount").stringValue()).isEqualTo("-12.34");
        assertThat(found.get("note").stringValue()).isEqualTo("Refund to [account number]");
    }

    @Test
    void theSpendingIsWhatWasSpentPerMonthAndCategoryWithTheAgeOfTheData() throws Exception {
        String month = accounts.today().toString().substring(0, 7);
        long before = cents(call("get_month", "{}").get("spent").stringValue());
        long payment = pay("Shop of the month", -10050, null);
        categories.setHand(payment, shopping);

        assertThat(cents(call("get_month", "{}").get("spent").stringValue()) - before).isEqualTo(10050);
        JsonNode spent = call("get_spending_per_month", "{\"from\":\"" + month + "\"}");
        assertThat(spent.get("categories").toString()).contains("\"category\":\"Shopping\"");
        assertThat(spent.get("running_month").stringValue()).isEqualTo(month);
        assertThat(spent.get("data").has("last_delivered")).isTrue();
        assertThat(spent.get("covers").stringValue()).startsWith("private spending");
        assertThat(spent.get("accounts_start").toString()).contains("\"account\":\"Everyday\"");
        assertThat(call("get_category", "{\"category\":" + shopping + "}").get("payees").toString()).contains("Shop of the month").contains("100.50");
    }

    @Test
    void theAgeOfTheTransactionsIsOfTheAccountsThatWereSearched() throws Exception {
        pay("Shop delivered today", -1000, null);
        Account business = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        try {
            transactions.deliver(business.id(), Source.CSV, List.of(new DeliveredTransaction(accounts.today(), null, -700, "EUR", "Example Telecom", null, "Bill",
                    TransactionStatus.BOOKED, "ref-company", "raw")));
            jdbc.sql("update account set transactions_delivered_at = '2020-01-02T03:04:05Z' where id = ?").param(business.id()).update();
            assertThat(call("list_transactions", "{}").get("data").get("last_delivered").stringValue()).startsWith("2020-01-02");
            assertThat(call("list_transactions", "{\"scope\":\"private\"}").get("data").get("last_delivered").stringValue()).doesNotStartWith("2020");
        } finally {
            accounts.archive(business.id());
        }
    }

    private static long cents(String amount) {
        return finances.money.Money.parse(amount).cents();
    }

    @Test
    void anArgumentThatIsWrongOrUnknownIsRefusedByItsName() throws Exception {
        assertThat(refused("list_transactions", "{\"minimum\":\"5\"}")).contains("minimum");
        assertThat(refused("list_transactions", "{\"from\":\"yesterday\"}")).contains("from");
        assertThat(refused("list_transactions", "{\"min_amount\":\"a lot\"}")).contains("min_amount");
        assertThat(refused("list_transactions", "{\"direction\":\"up\"}")).contains("direction");
        assertThat(refused("get_month", "{\"month\":\"" + LocalDate.now().plusYears(2).toString().substring(0, 7) + "\"}")).contains("not begun");
        assertThat(refused("get_spending_per_month", "{\"from\":\"2000-01\"}")).contains("36");
        assertThat(refused("get_category", "{\"category\":999999}")).contains("no category");
        assertThat(refused("get_category", "{}")).contains("category is missing");
        assertThat(refused("set_note", "{\"transaction_id\":1}")).contains("note");
        assertThat(errorCode(send(key, message("tools/call", "{\"name\":\"delete_everything\"}")))).isEqualTo(-32602);
    }

    // ----- changing and putting back

    @Test
    void aCategoryIsSetAsTheOwnerWouldAndPutBackToWhatItWas() throws Exception {
        long untouched = pay("Shop one", -1000, null);
        long chosen = pay("Shop two", -2000, null);
        long later = pay("Shop three", -3000, null);
        categories.setHand(chosen, shopping);

        JsonNode done = call("set_category", "{\"transaction_ids\":[" + untouched + "," + chosen + "," + later + "],\"category\":" + groceries + "}");
        assertThat(done.get("count").intValue()).isEqualTo(3);
        for (long id : new long[] {untouched, chosen, later}) {
            assertThat(categories.assignment(id).categoryName()).isEqualTo("Groceries");
            assertThat(categories.assignment(id).how()).isEqualTo(Assignment.How.HAND);
        }

        categories.setHand(later, shopping); // the owner thinks otherwise
        JsonNode back = call("undo_change", "{\"change_id\":" + done.get("change_id").longValue() + "}");
        assertThat(back.get("put_back").intValue()).isEqualTo(2);
        assertThat(back.get("kept_because_changed_since").intValue()).isEqualTo(1);
        assertThat(categories.assignment(untouched).has()).isFalse();
        assertThat(categories.assignment(chosen).categoryName()).isEqualTo("Shopping");
        assertThat(categories.assignment(later).categoryName()).as("the owner's own choice stays").isEqualTo("Shopping");
        assertThat(refused("undo_change", "{\"change_id\":" + done.get("change_id").longValue() + "}")).contains("Nothing was put back");
    }

    /** Many payments of one shop: put back one by one, the app would file each again from the choices that still stand. */
    @Test
    void manyPaymentsOfOnePayeeGoBackWithWhatTheAppFiledBecauseOfThem() throws Exception {
        long own = pay("Shop of many", -500, null);
        categories.setHand(own, groceries);
        List<Long> set = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            set.add(pay("Shop of many", -1000 - i, null));
        }
        long skipped = set.getFirst();
        categories.skip(skipped);
        long filed = pay("Shop of many", -9900, null);
        assertThat(categories.assignment(filed).has()).isFalse();

        JsonNode done = call("set_category", "{\"transaction_ids\":" + set + ",\"category\":" + groceries + "}");
        assertThat(done.get("also_filed").intValue()).isEqualTo(1);
        assertThat(done.has("rows")).as("only what an assistant can use").isFalse();
        assertThat(done.get("transaction_ids").size()).isEqualTo(6);
        assertThat(categories.assignment(filed).how()).isEqualTo(Assignment.How.FILED);

        assertThat(call("undo_change", "{\"change_id\":" + done.get("change_id").longValue() + "}").get("put_back").intValue()).isEqualTo(6);
        for (long id : set) {
            assertThat(categories.assignment(id).has()).isFalse();
        }
        assertThat(categories.assignment(filed).has()).isFalse();
        assertThat(categories.skipped(skipped)).as("left uncategorised by the owner, as before").isTrue();
        assertThat(categories.assignment(own).how()).isEqualTo(Assignment.How.HAND);
    }

    /** An edit and an undo at the same moment wait for each other in turn, never both at once. */
    @Test
    @org.junit.jupiter.api.Timeout(value = 60, threadMode = org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD)
    void editsAndUndosAtTheSameTimeAllFinish() throws Exception {
        long payment = pay("Shop at the same time", -1000, null);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(6)) {
            List<java.util.concurrent.Future<?>> running = new ArrayList<>();
            for (int i = 0; i < 60; i++) {
                int each = i;
                running.add(pool.submit(() -> each % 2 == 0 ? result("set_category", "{\"transaction_ids\":[" + payment + "],\"category\":" + (each % 4 == 0 ? groceries : shopping) + "}")
                        : edits.undo(changes.newest(1).stream().mapToLong(AssistantChanges.Change::id).findFirst().orElse(0))));
            }
            for (var one : running) {
                one.get(20, java.util.concurrent.TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void whatTheOwnerDidAfterwardsStaysAlsoWhenItLooksTheSame() throws Exception {
        long again = pay("Shop chosen again", -1000, null);
        JsonNode set = call("set_category", "{\"transaction_ids\":[" + again + "],\"category\":" + groceries + "}");
        categories.setHand(again, groceries); // the owner agrees, in so many words
        assertThat(refused("undo_change", "{\"change_id\":" + set.get("change_id").longValue() + "}")).contains("Nothing was put back");
        assertThat(categories.assignment(again).categoryName()).isEqualTo("Groceries");

        long left = pay("Shop left alone", -1000, null);
        categories.setHand(left, shopping);
        JsonNode automatic = call("set_category", "{\"transaction_ids\":[" + left + "],\"category\":\"automatic\"}");
        categories.skip(left);
        assertThat(refused("undo_change", "{\"change_id\":" + automatic.get("change_id").longValue() + "}")).contains("Nothing was put back");
        assertThat(categories.skipped(left)).isTrue();

        JsonNode added = call("add_category", "{\"name\":\"Games\"}");
        categories.rename(added.get("category_id").longValue(), "Sport");
        assertThat(refused("undo_change", "{\"change_id\":" + added.get("change_id").longValue() + "}")).contains("Nothing was put back");
        assertThat(id("Sport")).isEqualTo(added.get("category_id").longValue());

        long example = pay("Shop with an own rule", -1000, null);
        JsonNode rule = call("add_rule", "{\"transaction_id\":" + example + ",\"category_id\":" + groceries + "}");
        long ruleId = rule.get("rule_id").longValue();
        categories.updateRule(ruleId, new CategoryService.RuleInput("Shop with an own", null, null, null, Scope.PRIVATE, null, shopping));
        assertThat(refused("undo_change", "{\"change_id\":" + rule.get("change_id").longValue() + "}")).contains("Nothing was put back");
        assertThat(categories.rules()).anyMatch(one -> one.id() == ruleId);
        categories.deleteRule(ruleId);
    }

    @Test
    void noneAndAutomaticArePutBackToTheChoiceOfBefore() throws Exception {
        long payment = pay("Shop of two choices", -1000, null);
        categories.setHand(payment, shopping);
        JsonNode none = call("set_category", "{\"transaction_ids\":[" + payment + "],\"category\":\"none\"}");
        assertThat(categories.assignment(payment).how()).isEqualTo(Assignment.How.NONE_BY_HAND);
        JsonNode automatic = call("set_category", "{\"transaction_ids\":[" + payment + "],\"category\":\"automatic\"}");
        assertThat(categories.assignment(payment).has()).isFalse();

        call("undo_change", "{\"change_id\":" + automatic.get("change_id").longValue() + "}");
        assertThat(categories.assignment(payment).how()).isEqualTo(Assignment.How.NONE_BY_HAND);
        call("undo_change", "{\"change_id\":" + none.get("change_id").longValue() + "}");
        assertThat(categories.assignment(payment).categoryName()).isEqualTo("Shopping");
    }

    @Test
    void noneOfThemChangesWhenOneCannotAndNothingIsNoted() throws Exception {
        long payment = pay("Shop four", -1000, null);
        int noted = changes.newest(1000).size();
        assertThat(refused("set_category", "{\"transaction_ids\":[" + payment + ",999999],\"category\":" + groceries + "}")).contains("Nothing was changed");
        assertThat(refused("set_category", "{\"transaction_ids\":[" + payment + "],\"category\":999999}")).contains("Nothing was changed");
        assertThat(refused("set_category", "{\"transaction_ids\":[],\"category\":" + groceries + "}")).contains("1 to 50");
        assertThat(categories.assignment(payment).has()).isFalse();
        assertThat(changes.newest(1000)).hasSize(noted);
    }

    @Test
    void aRuleFilesPaymentsLikeItsExampleAndGoesAgain() throws Exception {
        long example = pay("Shop with a rule", -1000, "NL80SHOP0000000102");
        long another = pay("Shop with a rule", -1500, "NL80SHOP0000000102");
        JsonNode done = call("add_rule", "{\"transaction_id\":" + example + ",\"category_id\":" + groceries + "}");
        assertThat(done.get("by_account_number").booleanValue()).isTrue();
        assertThat(done.toString()).doesNotContain("0000000102");
        assertThat(categories.assignment(another).how()).isEqualTo(Assignment.How.RULE);

        call("undo_change", "{\"change_id\":" + done.get("change_id").longValue() + "}");
        assertThat(categories.rules()).noneMatch(rule -> rule.id() == done.get("rule_id").longValue());
        assertThat(categories.assignment(another).has()).isFalse();
    }

    @Test
    void aCategoryIsAddedAndRenamedAndBothArePutBack() throws Exception {
        JsonNode added = call("add_category", "{\"name\":\"Hobbies\"}");
        long id = added.get("category_id").longValue();
        JsonNode renamed = call("rename_category", "{\"category_id\":" + id + ",\"name\":\"Hobby\"}");
        assertThat(categories.category(id).name()).isEqualTo("Hobby");
        assertThat(refused("add_category", "{\"name\":\"Hobby\"}")).contains("Nothing was changed");

        call("undo_change", "{\"change_id\":" + renamed.get("change_id").longValue() + "}");
        assertThat(categories.category(id).name()).isEqualTo("Hobbies");

        long payment = pay("Shop of a hobby", -1000, null);
        categories.setHand(payment, id);
        assertThat(refused("undo_change", "{\"change_id\":" + added.get("change_id").longValue() + "}")).as("something has it").contains("refused");
        categories.removeHand(payment);
        call("undo_change", "{\"change_id\":" + added.get("change_id").longValue() + "}");
        assertThat(categories.categories()).noneMatch(category -> category.id() == id);
    }

    @Test
    void aNoteAndABudgetArePutBackUnlessTheOwnerChangedThemSince() throws Exception {
        long payment = pay("Shop with a note", -1000, null);
        transactions.setNote(payment, "Present");
        JsonNode noted = call("set_note", "{\"transaction_id\":" + payment + ",\"note\":\"Present for Robin Example\"}");
        assertThat(noted.get("before").stringValue()).isEqualTo("Present");
        call("undo_change", "{\"change_id\":" + noted.get("change_id").longValue() + "}");
        assertThat(transactions.get(payment).note()).isEqualTo("Present");

        JsonNode first = call("set_budget", "{\"category_id\":" + groceries + ",\"monthly_limit\":\"250.00\"}");
        assertThat(budgets.limitIn(groceries, budgets.thisMonth())).hasValue(25000);
        JsonNode second = call("set_budget", "{\"category_id\":" + groceries + ",\"monthly_limit\":\"300.00\"}");
        assertThat(refused("undo_change", "{\"change_id\":" + first.get("change_id").longValue() + "}")).contains("Nothing was put back");
        call("undo_change", "{\"change_id\":" + second.get("change_id").longValue() + "}");
        assertThat(budgets.limitIn(groceries, budgets.thisMonth())).hasValue(25000);
        call("undo_change", "{\"change_id\":" + first.get("change_id").longValue() + "}");
        assertThat(budgets.limitIn(groceries, budgets.thisMonth())).isEmpty();
    }

    @Test
    void aNoteWithAnAccountNumberIsLeftToTheOwner() throws Exception {
        long payment = pay("Shop with a number", -1000, null);
        transactions.setNote(payment, "Refund from " + SHOP_IBAN);
        assertThat(refused("set_note", "{\"transaction_id\":" + payment + ",\"note\":\"Refund\"}")).contains("account number").doesNotContain("0000000101");
        assertThat(transactions.get(payment).note()).contains(SHOP_IBAN);
    }

    @Test
    void theOlderPaymentsOfAPayeeAreCategorisedTogetherAndPutBack() throws Exception {
        jdbc.sql("update review_inbox_start set start_date = ? where id = 1").param(accounts.today().plusDays(1).toString()).update();
        try {
            long one = pay("Shop of long ago", -1000, null);
            long two = pay("Shop of long ago", -2000, null);
            JsonNode older = call("list_to_categorise", "{\"which\":\"older\"}");
            JsonNode groups = older.get("payees");
            assertThat(older.get("more").booleanValue()).isFalse();
            long waiting = older.get("of_them_without_payee").longValue();
            for (JsonNode each : groups) {
                waiting += each.get("transactions").longValue();
            }
            assertThat(older.get("transactions_left").longValue()).as("the groups add up to what is left").isEqualTo(waiting);
            JsonNode group = null;
            for (JsonNode each : groups) {
                if (each.get("payee").stringValue().equals("Shop of long ago")) {
                    group = each;
                }
            }
            assertThat(group).isNotNull();
            assertThat(group.get("transactions").intValue()).isEqualTo(2);
            JsonNode done = call("categorise_older_payee", "{\"transaction_id\":" + group.get("transaction_id").longValue() + ",\"category_id\":" + shopping + "}");
            assertThat(done.get("count").intValue()).isEqualTo(2);
            assertThat(categories.assignment(one).categoryName()).isEqualTo("Shopping");

            call("undo_change", "{\"change_id\":" + done.get("change_id").longValue() + "}");
            assertThat(categories.assignment(one).has()).isFalse();
            assertThat(categories.assignment(two).has()).isFalse();
        } finally {
            jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update();
        }
    }

    // ----- what stays inside

    @Test
    void nothingOfARequestOrAnAnswerIsLogged(CapturedOutput output) throws Exception {
        long payment = pay("Shop nobody may read", -98765, null);
        call("list_transactions", "{\"text\":\"Shop nobody may read\"}");
        call("set_note", "{\"transaction_id\":" + payment + ",\"note\":\"Words nobody may read\"}");
        refused("list_transactions", "{\"nobody\":1}");
        send("fdk_wrong", message("tools/list", "{}"));
        assertThat(output.getAll()).doesNotContain("nobody may read").doesNotContain("987.65").doesNotContain(key).doesNotContain("fdk_");
    }

    @Test
    void theToolsAreDescribedCompletely() {
        for (JsonNode tool : AssistantTools.list(AssistantAccess.Level.EDIT)) {
            assertThat(tool.get("name").stringValue()).matches("[a-z_]+");
            assertThat(tool.get("description").stringValue()).isNotBlank();
            assertThat(tool.has("level")).isFalse();
            assertThat(tool.get("inputSchema").get("type").stringValue()).isEqualTo("object");
        }
    }
}
