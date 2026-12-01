package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.FinancesApplication;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

class StartupFailureTest {

    @TempDir
    Path temp;

    /**
     * The data folder is passed as a command-line argument, which outranks an environment variable
     * FINANCES_DATA_DIR: a test must never open the folder of a real installation.
     */
    private ConfigurableApplicationContext run(String dataDir) {
        return new SpringApplicationBuilder(FinancesApplication.class)
                .web(WebApplicationType.NONE)
                .run("--finances.data-dir=" + dataDir);
    }

    @Test
    void startingWithoutADataFolderFailsWithTheDataFolderMessage() {
        assertThatThrownBy(() -> run(""))
                .hasRootCauseInstanceOf(DataFolderException.class)
                .rootCause()
                .hasMessageContaining("finances.data-dir");
    }

    @Test
    void startingTwiceOnTheSameDataFolderFailsTheSecondTime() {
        String dir = temp.toString();
        try (ConfigurableApplicationContext first = run(dir)) {
            assertThat(first.isActive()).isTrue();
            assertThatThrownBy(() -> run(dir))
                    .hasRootCauseInstanceOf(DataFolderException.class)
                    .rootCause()
                    .hasMessageContaining("already in use");
        }
    }

    @Test
    void anAfterTaxLimitBelowOneStopsTheStartWithoutStartingTheApplication() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(FinancesApplication.class).web(WebApplicationType.NONE)
                .run("--finances.data-dir=" + temp, "--finances.freshness.after-tax-hours=0"))
                .rootCause().hasMessageContaining("finances.freshness");
    }

    @Test
    void aNearPercentOutsideOneToOneHundredStopsTheStartNamingTheProperty() {
        for (String bad : new String[] {"0", "101", "-3"}) {
            assertThatThrownBy(() -> new SpringApplicationBuilder(FinancesApplication.class).web(WebApplicationType.NONE)
                    .run("--finances.data-dir=" + temp, "--finances.budgets.near-percent=" + bad))
                    .rootCause().hasMessageContaining("finances.budgets.near-percent").hasMessageContaining("1 to 100");
        }
    }

    @Test
    void aForecastThresholdOutsideZeroToOneMillionEurosStopsTheStartNamingTheProperty() {
        for (String bad : new String[] {"-1", "1000001", "abc"}) {
            assertThatThrownBy(() -> new SpringApplicationBuilder(FinancesApplication.class).web(WebApplicationType.NONE)
                    .run("--finances.data-dir=" + temp, "--finances.forecast.warn-below-euros=" + bad))
                    .rootCause().hasMessageContaining("finances.forecast.warn-below-euros").hasMessageContaining("0 to 1000000");
        }
    }

    @Test
    void anAfterTaxAddressWithAQueryStopsTheStartNamingThePropertyAndNotTheAddress() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(FinancesApplication.class).web(WebApplicationType.NONE)
                .run("--finances.data-dir=" + temp, "--finances.outbound.after-tax.url=https://example.com/x?key=secret-value"))
                .rootCause().hasMessageContaining("finances.outbound.after-tax.url").hasMessageNotContaining("secret-value");
    }
}
