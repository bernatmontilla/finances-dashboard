package finances.web;

import org.springframework.boot.info.BuildProperties;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** What every page's shared layout needs: the version for the footer (issue #78). The error page gets it too. */
@ControllerAdvice
class LayoutAdvice {

    private final BuildProperties build;

    LayoutAdvice(BuildProperties build) {
        this.build = build;
    }

    @ModelAttribute("version")
    String version() {
        return build.getVersion();
    }
}
