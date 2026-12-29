package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.testing.TemporaryDataFolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Settings, AI assistant (docs/decisions/ai-assistant.md): the key is shown once, and what the assistant changed can be put back. Fictional data only. */
@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class AssistantPagesTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-assistant-pages");
    private static final Path FILE = DATA.resolve("secrets").resolve("assistant-access");
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final Pattern KEY = Pattern.compile("fdk_[A-Za-z0-9_-]{43}");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    @LocalServerPort
    int port;
    @Autowired
    AccountService accounts;
    @Autowired
    TransactionService transactions;
    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void off() throws Exception {
        Files.deleteIfExists(FILE);
        jdbc.sql("delete from assistant_change").update();
    }

    private HttpResponse<String> send(String path, String form, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return CLIENT.send(form == null ? request.build() : request.header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String page() throws Exception {
        HttpResponse<String> response = send("/settings/assistant", null);
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }

    private static String key(String page) {
        Matcher found = KEY.matcher(page);
        assertThat(found.find()).as("a key on the page").isTrue();
        return found.group();
    }

    private String ask(String key, String tool, String arguments) throws Exception {
        return mcp(key, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool + "\",\"arguments\":" + arguments + "}}").body();
    }

    private HttpResponse<String> mcp(String key, String json) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp")).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + key).POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void theAccessIsOffAndThePageSaysWhatLeavesTheMachineBeforeItIsSwitchedOn() throws Exception {
        assertThat(page()).contains("The access is off.").contains("goes to the company behind the assistant").contains("It can never move money")
                .contains("Switch on and make a key").containsPattern("value=\"read\"[^>]*checked=\"checked\"").doesNotContain("id=\"changes\"")
                .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void theKeyIsOnThePageThatMadeItOnlyWithTheCommandToConnect() throws Exception {
        String own = "http://127.0.0.1:" + port;
        HttpResponse<String> made = send("/settings/assistant/key", "level=edit", "Origin", own);
        assertThat(made.statusCode()).isEqualTo(200);
        assertThat(made.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        String key = key(made.body());
        assertThat(made.body()).contains("claude mcp add --transport http --scope user finances " + own + "/mcp --header &quot;Authorization: Bearer " + key + "&quot;")
                .contains("The access is on: read and edit").contains("shown only now");
        assertThat(ask(key, "get_overview", "{}")).contains("\"isError\":false");

        assertThat(page()).contains("The access is on: read and edit").doesNotContain("fdk_");
        assertThat(Files.readString(FILE)).doesNotContain(key);
    }

    @Test
    void theLevelChangesUnderTheSameKeyANewKeyReplacesItAndOffEndsIt() throws Exception {
        String first = key(send("/settings/assistant/key", "level=edit").body());
        assertThat(send("/settings/assistant/level", "level=read").headers().firstValue("Location").orElse("")).endsWith("/settings/assistant?done=level");
        assertThat(page()).contains("The access is on: read only");
        assertThat(mcp(first, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").body()).contains("get_overview").doesNotContain("set_category");

        String second = key(send("/settings/assistant/key", "level=read").body());
        assertThat(mcp(first, "{}").statusCode()).isEqualTo(401);
        assertThat(send("/settings/assistant/off", "").headers().firstValue("Location").orElse("")).endsWith("/settings/assistant?done=off");
        assertThat(mcp(second, "{}").statusCode()).isEqualTo(404);
        assertThat(send("/settings/assistant?done=off", null).body()).contains("The key does not work any more.");
    }

    @Test
    void aLevelThatDoesNotExistIsRefusedAndMakesNoKey() throws Exception {
        for (String form : new String[] {"", "level=all"}) {
            HttpResponse<String> refused = send("/settings/assistant/key", form);
            assertThat(refused.statusCode()).isEqualTo(400);
            assertThat(refused.body()).contains("Choose what the assistant may do.").doesNotContain("fdk_");
        }
        assertThat(FILE).doesNotExist();
    }

    @Test
    void eachChangeIsListedInWordsAndPutBackFromThePage() throws Exception {
        String key = key(send("/settings/assistant/key", "level=edit").body());
        assertThat(page()).contains("Nothing yet.");
        Account everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(accounts.today(), null, -1234, "EUR", "Corner Grocery", null, "Card payment",
                TransactionStatus.BOOKED, "ref-1", "raw")));
        long payment = jdbc.sql("select id from transactions where reference = 'ref-1'").query(Long.class).single();
        long groceries = jdbc.sql("select id from category where name = 'Groceries'").query(Long.class).single();
        ask(key, "set_category", "{\"transaction_ids\":[" + payment + "],\"category\":" + groceries + "}");
        ask(key, "set_category", "{\"transaction_ids\":[" + payment + "],\"category\":\"none\"}");
        ask(key, "set_category", "{\"transaction_ids\":[" + payment + "],\"category\":\"automatic\"}");
        ask(key, "add_rule", "{\"transaction_id\":" + payment + ",\"category_id\":" + groceries + "}");
        ask(key, "add_category", "{\"name\":\"<b>Hobby</b>\"}");
        ask(key, "rename_category", "{\"category_id\":" + groceries + ",\"name\":\"Food\"}");
        ask(key, "set_note", "{\"transaction_id\":" + payment + ",\"note\":\"Present\"}");
        ask(key, "set_budget", "{\"category_id\":" + groceries + ",\"monthly_limit\":\"250.00\"}");
        ask(key, "set_budget", "{\"category_id\":" + groceries + ",\"monthly_limit\":null}");

        String page = page();
        assertThat(page).contains("Category Groceries: Corner Grocery, ").contains("No category: Corner Grocery, ").contains("The rules decide the category again: Corner Grocery, ")
                .contains("New rule for category Groceries").contains("New category &lt;b&gt;Hobby&lt;/b&gt;").contains("Category Groceries is called Food now")
                .contains("Note: Corner Grocery, ").contains("Budget for Food: €250.00 a month").contains("No budget for Food any more, was €250.00 a month").doesNotContain("change.");

        long rename = jdbc.sql("select id from assistant_change where tool = 'rename_category'").query(Long.class).single();
        HttpResponse<String> back = send("/settings/assistant/changes/" + rename + "/undo", "");
        assertThat(back.headers().firstValue("Location").orElse("")).endsWith("/settings/assistant?done=undone");
        assertThat(jdbc.sql("select name from category where id = ?").param(groceries).query(String.class).single()).isEqualTo("Groceries");
        assertThat(page()).doesNotContain("/changes/" + rename + "/undo");

        HttpResponse<String> again = send("/settings/assistant/changes/" + rename + "/undo", "");
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(again.body()).contains("Not put back: “Category Groceries is called Food now”.");
    }
}
