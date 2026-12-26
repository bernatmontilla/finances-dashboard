package finances.settings;

import finances.money.Freshness;
import finances.money.FreshnessConfig;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/** The limits that apply now: what the owner set in Settings, else the configuration. Asked each time, so a change or a restore counts at once. */
@Component
public class FreshnessLimits implements Supplier<Freshness.Limits> {

    private final AutomationSettings settings;
    private final Freshness.Limits configured;

    FreshnessLimits(AutomationSettings settings, FreshnessConfig.Configured configured) {
        this.settings = settings;
        this.configured = configured.limits();
    }

    @Override
    public Freshness.Limits get() {
        return settings.limits(configured);
    }

    public Freshness.Limits configured() {
        return configured;
    }
}
