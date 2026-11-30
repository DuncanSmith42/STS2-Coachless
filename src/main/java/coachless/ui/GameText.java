package coachless.ui;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns the game's text markup ([gold]Block[/gold], [energy:2], ...) into Swing HTML for tooltips. */
final class GameText {
    private static final Map<String, String> TAG_COLORS = new LinkedHashMap<>();
    static {
        TAG_COLORS.put("gold", "#E8C15A");
        TAG_COLORS.put("blue", "#7FB3FF");
        TAG_COLORS.put("red", "#FF7A7A");
        TAG_COLORS.put("green", "#7EE08A");
        TAG_COLORS.put("purple", "#C79BFF");
        TAG_COLORS.put("orange", "#FFB067");
        TAG_COLORS.put("aqua", "#6FE3E3");
        TAG_COLORS.put("pink", "#FF9AD5");
    }

    private GameText() { }

    static String toHtml(String markup) {
        if (markup == null) return "";
        String s = esc(markup);
        s = counts(s, "energy", "Energy", "Energy");
        s = counts(s, "star", "Star", "Stars");
        for (Map.Entry<String, String> e : TAG_COLORS.entrySet()) {
            s = s.replace("[" + e.getKey() + "]", "<span style='color:" + e.getValue() + "'>")
                    .replace("[/" + e.getKey() + "]", "</span>");
        }
        s = s.replaceAll("\\[/?[a-zA-Z_]+(:[^\\]]*)?\\]", "");    // tags we don't know: drop them
        return s.replace("\n", "<br>");
    }

    /** A tooltip box: bold title, optional grey subtitle, then the description. */
    static String tooltip(String title, String subtitle, String description) {
        StringBuilder sb = new StringBuilder("<html><div style='width:240px'><b>").append(esc(title)).append("</b>");
        if (subtitle != null && !subtitle.isEmpty()) {
            sb.append("<br><span style='color:#9AA4B2'>").append(esc(subtitle)).append("</span>");
        }
        if (description != null && !description.isEmpty()) sb.append("<br>").append(toHtml(description));
        return sb.append("</div></html>").toString();
    }

    static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String counts(String s, String tag, String one, String many) {
        Matcher m = Pattern.compile("\\[" + tag + ":(\\d+)\\]").matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            int n = Integer.parseInt(m.group(1));
            m.appendReplacement(out, n + " " + (n == 1 ? one : many));
        }
        m.appendTail(out);
        return out.toString();
    }
}
