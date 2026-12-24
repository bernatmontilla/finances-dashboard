package finances.web;

import org.springframework.boot.info.BuildProperties;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * What every page's shared layout needs: the version for the footer (issue #78) and the mark of the stylesheet and the script in their
 * addresses ({@link StaticFiles}). The error page gets them too.
 */
@ControllerAdvice
class LayoutAdvice {

    private final BuildProperties build;
    private final StaticFiles files;

    LayoutAdvice(BuildProperties build, StaticFiles files) {
        this.build = build;
        this.files = files;
    }

    @ModelAttribute("version")
    String version() {
        return build.getVersion();
    }

    @ModelAttribute("filesMark")
    String filesMark() {
        return files.mark();
    }
}
