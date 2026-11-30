package tv.miptv.max.core.playlist;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal M3U parser/serializer used both for importing channels and for
 * exporting our matches into a TiviMate-compatible playlist.
 */
public final class M3UParser {

    private static final Pattern ATTR = Pattern.compile(
            "([a-zA-Z0-9-]+)=\"([^\"]*)\"");

    private M3UParser() {
    }

    public static final class Channel {
        public String id;
        public String name;
        public String logo;
        public String group;
        public String url;

        public Channel(String id, String name, String logo, String group, String url) {
            this.id = id;
            this.name = name;
            this.logo = logo;
            this.group = group;
            this.url = url;
        }

        public Channel() {
            this("", "", "", "", "");
        }
    }

    /** Parse an extended M3U playlist from a Reader. */
    public static List<Channel> parse(Reader reader) throws IOException {
        List<Channel> channels = new ArrayList<>();
        BufferedReader br = reader instanceof BufferedReader
                ? (BufferedReader) reader : new BufferedReader(reader);

        String line;
        String id = "";
        String name = "";
        String logo = "";
        String group = "";

        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (line.startsWith("#EXTINF")) {
                id = "";
                name = "";
                logo = "";
                group = "";
                Matcher m = ATTR.matcher(line);
                while (m.find()) {
                    String key = m.group(1);
                    String value = m.group(2);
                    if ("tvg-id".equals(key)) id = value;
                    else if ("tvg-name".equals(key)) name = value;
                    else if ("tvg-logo".equals(key)) logo = value;
                    else if ("group-title".equals(key)) group = value;
                }
                int comma = line.lastIndexOf(',');
                if (comma >= 0 && comma < line.length() - 1) {
                    String display = line.substring(comma + 1).trim();
                    if (name.isEmpty()) name = display;
                }
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                channels.add(new Channel(id, name, logo, group, line));
                id = "";
                name = "";
                logo = "";
                group = "";
            }
        }
        return channels;
    }

    /** Serialize channels to an extended M3U playlist. */
    public static void toM3U(List<Channel> channels, Writer writer) throws IOException {
        writer.write("#EXTM3U\n");
        for (Channel c : channels) {
            String groupTitle = (c.group == null || c.group.isEmpty())
                    ? "SPORTS ★" : c.group;
            String tvgId = c.id == null ? "" : c.id;
            String tvgName = c.name == null ? "" : c.name;
            String tvgLogo = c.logo == null ? "" : c.logo;
            writer.write("#EXTINF:-1 tvg-id=\"" + escape(tvgId)
                    + "\" tvg-name=\"" + escape(tvgName)
                    + "\" tvg-logo=\"" + escape(tvgLogo)
                    + "\" group-title=\"" + escape(groupTitle)
                    + "\"," + tvgName + "\n");
            writer.write((c.url == null ? "" : c.url) + "\n");
        }
        writer.flush();
    }

    /** Convenience: build a playlist string in memory. */
    public static String toM3UString(List<Channel> channels) throws IOException {
        java.io.StringWriter sw = new java.io.StringWriter();
        toM3U(channels, sw);
        return sw.toString();
    }

    private static String escape(String value) {
        return value.replace("\"", "&quot;").replace("\n", " ");
    }
}
