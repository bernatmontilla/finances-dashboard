package finances.web;

import org.springframework.boot.info.BuildProperties;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * What every page's shared layout needs: the version for the footer (issue #78) and the mark of the stylesheet in its address
 * ({@link StylesheetCaching}). The error page gets them too.
 */
@ControllerAdvice
class LayoutAdvice {

    private final BuildProperties build;
    private final StylesheetCaching stylesheet;

    LayoutAdvice(BuildProperties build, StylesheetCaching stylesheet) {
        this.build = build;
        this.stylesheet = stylesheet;
    }

    @ModelAttribute("version")
    String version() {
        return build.getVersion();
    }

    @ModelAttribute("stylesheetMark")
    String stylesheetMark() {
        return stylesheet.mark();
    }
}
