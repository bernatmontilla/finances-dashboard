package finances.web;

import finances.settings.RegionalService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Reads the currency again before every page, like the theme, because a restore swaps the database file under a running application. A page that cannot
 * read it is made with the last one known instead of failing (the error page included); the log line holds only the class of the failure.
 */
@Configuration
class RegionalRefresh implements WebMvcConfigurer, HandlerInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(RegionalRefresh.class);

    private final RegionalService regional;

    RegionalRefresh(RegionalService regional) {
        this.regional = regional;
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
                LOG.warn("The page could not read the currency ({}).", e.getClass().getSimpleName());
            }
        }
        return true;
    }
}
