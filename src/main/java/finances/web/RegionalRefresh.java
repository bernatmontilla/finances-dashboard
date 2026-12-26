package finances.web;

import finances.money.Regional;
import finances.settings.RegionalService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.i18n.AbstractLocaleResolver;

/**
 * Reads the currency and the language again before every page, like the theme, because a restore swaps the database file under a running application. A page that cannot
 * read it is made with the last one known instead of failing (the error page included); the log line holds only the class of the failure.
 */
@Configuration
class RegionalRefresh implements WebMvcConfigurer, HandlerInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(RegionalRefresh.class);

    private final RegionalService regional;

    RegionalRefresh(RegionalService regional) {
        this.regional = regional;
    }

    /** Every page is written in the language of the installation, whatever the browser asks for: one person uses it, and chose it (docs/decisions/languages.md). */
    @Bean
    static LocaleResolver localeResolver() {
        return new AbstractLocaleResolver() {

            @Override
            public Locale resolveLocale(HttpServletRequest request) {
                return Regional.locale();
            }

            @Override
            public void setLocale(HttpServletRequest request, HttpServletResponse response, Locale locale) {
                throw new UnsupportedOperationException("The language is chosen in Settings.");
            }
        };
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod) {
            try {
                regional.refresh();
            } catch (DataAccessException e) {
                LOG.warn("The page could not read the currency and the language ({}).", e.getClass().getSimpleName());
            }
        }
        return true;
    }
}
