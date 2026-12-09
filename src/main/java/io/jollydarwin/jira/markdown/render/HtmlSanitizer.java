package io.jollydarwin.jira.markdown.render;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Thread-safe HTML sanitizer built on JSoup {@link Safelist} with strict DOM post-processing
 * for task list checkboxes and inline image sizing styles.
 */
final class HtmlSanitizer {

    private static final Pattern DIGITS_ONLY = Pattern.compile("^\\d{1,5}$");
    private static final Pattern SAFE_IMG_STYLE_DECL = Pattern.compile(
            "^\\s*(max-width|max-height|height)\\s*:\\s*(\\d{1,5}px|auto)\\s*$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Safelist SAFELIST = createSafelist();
    private static final Cleaner CLEANER = new Cleaner(SAFELIST);

    private HtmlSanitizer() {
    }

    private static Safelist createSafelist() {
        Safelist safelist = Safelist.relaxed()
                .preserveRelativeLinks(true)
                .addTags("del", "s", "ins", "hr", "kbd", "mark", "input", "details", "summary")
                .addAttributes("details", "open", "class")
                .addAttributes("summary", "class")
                .addAttributes("input", "type", "checked", "disabled")
                .addAttributes("img", "src", "alt", "title", "width", "height", "style", "class", "data-attachment-name")
                .addAttributes("code", "class", "align")
                .addAttributes("pre", "class", "align")
                .addAttributes("span", "class", "align")
                .addAttributes("div", "class", "align")
                .addAttributes("table", "class", "align")
                .addAttributes("th", "class", "align")
                .addAttributes("td", "class", "align")
                .addAttributes("a", "href", "title", "class", "rel", "data-issue-key");
        return safelist;
    }

    static String sanitize(String rawHtml) {
        if (rawHtml == null || rawHtml.isEmpty()) {
            return "";
        }
        Document dirty = Jsoup.parseBodyFragment(rawHtml, "https://jira.local/");
        Document clean = CLEANER.clean(dirty);
        clean.outputSettings().prettyPrint(false);

        sanitizeInputs(clean.body());
        sanitizeImages(clean.body());

        return clean.body().html();
    }

    private static void sanitizeInputs(Element body) {
        for (Element input : body.select("input")) {
            String type = input.attr("type");
            if (!"checkbox".equalsIgnoreCase(type)) {
                input.remove();
                continue;
            }
            boolean checked = input.hasAttr("checked");
            for (Attribute attr : new ArrayList<>(input.attributes().asList())) {
                input.removeAttr(attr.getKey());
            }
            input.attr("type", "checkbox");
            if (checked) {
                input.attr("checked", "");
            }
            input.attr("disabled", "disabled");
        }
    }

    private static void sanitizeImages(Element body) {
        for (Element img : body.select("img")) {
            String src = img.attr("src");
            if (src == null || src.isBlank()) {
                img.remove();
                continue;
            }
            sanitizeNumericDimensionAttr(img, "width");
            sanitizeNumericDimensionAttr(img, "height");
            sanitizeImageStyle(img);
        }
    }

    private static void sanitizeNumericDimensionAttr(Element img, String attrName) {
        if (img.hasAttr(attrName)) {
            String val = img.attr(attrName).trim();
            if (!DIGITS_ONLY.matcher(val).matches()) {
                img.removeAttr(attrName);
            } else {
                img.attr(attrName, val);
            }
        }
    }

    private static void sanitizeImageStyle(Element img) {
        if (!img.hasAttr("style")) {
            return;
        }
        String rawStyle = img.attr("style");
        String[] declarations = rawStyle.split(";");
        List<String> safeDecls = new ArrayList<>();
        for (String decl : declarations) {
            if (decl == null || decl.isBlank()) {
                continue;
            }
            Matcher matcher = SAFE_IMG_STYLE_DECL.matcher(decl);
            if (matcher.matches()) {
                String prop = matcher.group(1).toLowerCase(Locale.ROOT);
                String value = matcher.group(2).toLowerCase(Locale.ROOT);
                if ("height".equals(prop) || !"auto".equals(value)) {
                    safeDecls.add(prop + ": " + value + ";");
                }
            }
        }
        if (safeDecls.isEmpty()) {
            img.removeAttr("style");
        } else {
            img.attr("style", String.join(" ", safeDecls));
        }
    }
}
