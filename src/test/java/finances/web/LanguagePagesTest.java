package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.money.Language;
import finances.money.Regional;
import finances.testing.TemporaryDataFolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Choosing the language (docs/decisions/languages.md) through the real application. Fictional data only. */
@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class LanguagePagesTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-language");
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    @AfterAll
    static void backToTheDefault() {
        Regional.useLanguage(Language.ENGLISH);
    }

    @LocalServerPort
    int port;

    @Autowired
    AccountService accounts;

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Accept", "text/html").header("Accept-Language", "de").build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void theOwnerChoosesTheLanguageAndEveryPageIsInIt() throws Exception {
        assertThat(get("/").body()).contains("<html lang=\"en\"").contains(">Nederlands</button>").contains(">Español</button>").doesNotContain(">English</button>");

        for (String wrong : new String[] {"language=de", "language=", ""}) {
            HttpResponse<String> refused = post("/settings/language", wrong);
            assertThat(refused.statusCode()).as(wrong).isEqualTo(400);
            assertThat(refused.body()).contains("Choose a language from the list.");
        }

        HttpResponse<String> fromToday = post("/settings/language", "from=today&language=nl");
        assertThat(fromToday.statusCode()).isIn(302, 303);
        assertThat(URI.create(fromToday.headers().firstValue("Location").orElseThrow()).getPath()).isEqualTo("/");
        assertThat(get("/").body()).contains("<html lang=\"nl\"").contains("Vandaag").contains(">English</button>").doesNotContain(">Nederlands</button>");
        assertThat(get("/no-such-page").body()).as("the error page too").contains("<html lang=\"nl\"");
        assertThat(get("/categories").body()).contains("Boodschappen").doesNotContain("Groceries");

        assertThat(post("/accounts", "name=Everyday&scope=private&kind=current").statusCode()).isIn(302, 303);
        long account = accounts.list(false).getFirst().account().id();
        assertThat(post("/accounts/" + account + "/balances", "amount=1.234,56&date=2026-03-05").statusCode()).isIn(302, 303);
        assertThat(get("/accounts/" + account).body()).contains("€\u00A01.234,56");

        HttpResponse<String> saved = post("/settings/language", "language=es");
        assertThat(saved.headers().firstValue("Location").orElseThrow()).endsWith("/settings/appearance?language=saved");
        assertThat(get("/settings/appearance?language=saved").body()).contains("<html lang=\"es\"").contains("Idioma guardado.")
                .containsPattern("name=\"language\" value=\"es\" checked=\"checked\"");
        assertThat(get("/accounts/" + account).body()).contains("1.234,56\u00A0€");
        assertThat(get("/categories").body()).contains("Supermercado");
    }
}
